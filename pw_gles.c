/*
 * The game's drawing on the graphics chip: win32hle's d3d_gpu.h renderer in
 * OpenGL ES 3, drawing the 640x480 game three times larger with antialiasing
 * and filtered textures.
 *
 * The game draws on one thread and flips from either, while the GL context
 * belongs to the thread that runs SDL. So nothing here calls GL when the game
 * draws: triangles, clears, 2D blits and text are recorded, and the first
 * thread replays them (pw_gl_take, pw_gl_show). Guest threads run one at a
 * time, so the recording needs no lock of its own.
 *
 * The screen is one canvas that keeps its contents from frame to frame; the
 * game's flip chain is not reproduced. Nothing here reads pixels back: the
 * game only ever writes to its screen surfaces.
 */
#include <math.h>
#include <pthread.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <GLES3/gl3.h>
#ifdef __ANDROID__
#include <EGL/egl.h>
#include <EGL/eglext.h>
#endif
#include <SDL2/SDL.h>
#include "win32hle.h"
#include "d3d_gpu.h"
#include "ddraw_int.h"
#include "pw_core.h"
#include "pw_gles.h"

#define GAME_W 640
#define GAME_H 480
#define TEXT_KEY 0x0821u              /* what GDI's overlay holds where nothing was drawn */
#define CAPS_ZBUFFER 0x00020000u
#ifndef GL_TEXTURE_MAX_ANISOTROPY_EXT
#define GL_TEXTURE_MAX_ANISOTROPY_EXT 0x84FE
#define GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT 0x84FF
#endif

extern volatile int hle_screen_top;

/* ---- the recording ---- */
typedef struct { float p[4], dif[4], spec[4], uv[2]; } vert_t;

typedef struct {                       /* everything one draw call depends on */
    uint32_t tex;
    int32_t clip[4];
    int32_t zon, zwrite, zfunc;
    int32_t blend, src, dst;
    int32_t colorkey, opaque_tex, linear, mips, wrap_u, wrap_v;
    int32_t colorop, colorarg1, colorarg2, alphaop, alphaarg1, alphaarg2;
    int32_t alphatest, alphafunc, specular, fog;
    float alpharef, fogc[3], tfactor[4];
} draw_t;

enum { C_DRAW = 1, C_CLEAR, C_TEXTURE, C_DELETE, C_FLIP };
typedef struct { uint32_t kind, size; } head_t;
typedef struct { draw_t st; uint32_t first, count; } cmd_draw_t;
typedef struct { int32_t rect[4]; uint32_t flags; float rgba[4], z; } cmd_clear_t;
typedef struct { uint32_t id; int32_t w, h, mips; } cmd_tex_t;   /* w*h RGBA bytes follow */

typedef struct {
    uint8_t *cmd; size_t len, cap;
    vert_t *v; size_t nv, capv;
    size_t flip_len, flip_nv;          /* up to the last flip */
    int flips;
} list_t;

static list_t g_rec, g_play;           /* being recorded; being replayed */
static size_t g_last_draw = (size_t)-1;

static void *add(uint32_t kind, size_t size) {
    size_t n = sizeof(head_t) + ((size + 7) & ~(size_t)7);
    if (g_rec.len + n > g_rec.cap) {
        while (g_rec.len + n > g_rec.cap) g_rec.cap = g_rec.cap ? g_rec.cap * 2 : 1 << 20;
        g_rec.cmd = (uint8_t *)realloc(g_rec.cmd, g_rec.cap);
        if (!g_rec.cmd) hle_fatal("no memory for the drawing list");
    }
    head_t *h = (head_t *)(g_rec.cmd + g_rec.len);
    h->kind = kind, h->size = (uint32_t)n;
    g_rec.len += n;
    g_last_draw = (size_t)-1;
    return h + 1;
}
static vert_t *verts(size_t n) {
    if (g_rec.nv + n > g_rec.capv) {
        while (g_rec.nv + n > g_rec.capv) g_rec.capv = g_rec.capv ? g_rec.capv * 2 : 16384;
        g_rec.v = (vert_t *)realloc(g_rec.v, g_rec.capv * sizeof *g_rec.v);
        if (!g_rec.v) hle_fatal("no memory for the vertices");
    }
    vert_t *p = g_rec.v + g_rec.nv;
    g_rec.nv += n;
    return p;
}
/* n vertices drawn with st: joined to the draw before when nothing differs. */
static vert_t *draw(const draw_t *st, size_t n) {
    if (g_last_draw != (size_t)-1) {
        cmd_draw_t *c = (cmd_draw_t *)(g_rec.cmd + g_last_draw);
        if (c->first + c->count == g_rec.nv && !memcmp(&c->st, st, sizeof *st)) {
            c->count += (uint32_t)n;
            return verts(n);
        }
    }
    cmd_draw_t *c = (cmd_draw_t *)add(C_DRAW, sizeof *c);
    c->st = *st, c->first = (uint32_t)g_rec.nv, c->count = (uint32_t)n;
    g_last_draw = (size_t)((uint8_t *)c - g_rec.cmd);
    return verts(n);
}

/* ---- surfaces as textures ---- */
typedef struct {
    uint32_t tex3d[2], gen3d[2];       /* for Direct3D: [colour key off], [on] */
    uint32_t tex2d, gen2d, lo, hi;     /* for blits */
    int keyed2d, w, h;
} rec_t;

static uint32_t g_next_id = 1;
static uint32_t *g_free_ids;
static int g_nfree, g_capfree;
static uint32_t new_id(void) { return g_nfree ? g_free_ids[--g_nfree] : g_next_id++; }
static void drop_id(uint32_t id) {
    if (!id) return;
    *(uint32_t *)add(C_DELETE, 4) = id;
    if (g_nfree == g_capfree) {
        g_capfree = g_capfree ? g_capfree * 2 : 64;
        g_free_ids = (uint32_t *)realloc(g_free_ids, sizeof *g_free_ids * (size_t)g_capfree);
    }
    g_free_ids[g_nfree++] = id;
}
static rec_t *rec_of(surf_t *s) {
    rec_t *r = (rec_t *)s->gpu;
    if (!r) s->gpu = r = (rec_t *)calloc(1, sizeof *r);
    if (r->w != s->w || r->h != s->h) {
        r->w = s->w, r->h = s->h;
        r->gen3d[0] = r->gen3d[1] = r->gen2d = 0;
    }
    return r;
}
static uint8_t *texture_cmd(uint32_t id, int w, int h, int mips) {
    cmd_tex_t *c = (cmd_tex_t *)add(C_TEXTURE, sizeof *c + (size_t)w * h * 4);
    c->id = id, c->w = w, c->h = h, c->mips = mips;
    return (uint8_t *)(c + 1);
}

/* A Direct3D texture from the rasteriser's ARGB cache. With the colour key on,
 * keyed texels become clear black, which filtering fades into: the shader
 * cuts at half and divides the colour back out. */
static uint32_t texture_3d(surf_t *s, int colorkey, int mips) {
    if (!s->argb) return 0;
    rec_t *r = rec_of(s);
    int k = colorkey != 0;
    if (!r->tex3d[k]) r->tex3d[k] = new_id(), r->gen3d[k] = 0;
    if (r->gen3d[k] != s->argb_gen) {
        uint8_t *o = texture_cmd(r->tex3d[k], s->w, s->h, mips);
        for (size_t i = 0, n = (size_t)s->w * s->h; i < n; i++, o += 4) {
            uint32_t v = s->argb[i];
            if (k && s->keyed[i]) { o[0] = o[1] = o[2] = o[3] = 0; continue; }
            o[0] = (uint8_t)(v >> 16), o[1] = (uint8_t)(v >> 8), o[2] = (uint8_t)v, o[3] = (uint8_t)(v >> 24);
        }
        r->gen3d[k] = s->argb_gen;
    }
    return r->tex3d[k];
}

static void split(uint32_t m, int *sh, uint32_t *max) {
    *sh = 0, *max = 0;
    if (!m) return;
    while (!(m & 1)) m >>= 1, (*sh)++;
    *max = m;
}
/* Pixels in a surface's own format to RGBA; [lo,hi] transparent when keyed. */
static void convert(const surf_t *s, const uint8_t *px, int x0, int y0, int w, int h,
                    int keyed, uint32_t lo, uint32_t hi, uint8_t *o) {
    uint32_t m[4] = { s->rmask, s->gmask, s->bmask, s->amask };
    if (!s->pf_flags && !s->rmask) {
        if (s->bpp == 16) m[0] = 0xF800, m[1] = 0x07E0, m[2] = 0x001F, m[3] = 0;
        else m[0] = 0xFF0000, m[1] = 0xFF00, m[2] = 0xFF, m[3] = 0;
    }
    int sh[4];
    uint32_t max[4];
    for (int i = 0; i < 4; i++) split(m[i], &sh[i], &max[i]);
    for (int y = 0; y < h; y++) {
        const uint8_t *row = px + (size_t)(y0 + y) * s->pitch;
        for (int x = 0; x < w; x++, o += 4) {
            uint32_t v = s->bpp == 16 ? ((const uint16_t *)row)[x0 + x] : ((const uint32_t *)row)[x0 + x];
            if (keyed && v >= lo && v <= hi) { o[0] = o[1] = o[2] = o[3] = 0; continue; }
            for (int i = 0; i < 3; i++) o[i] = max[i] ? (uint8_t)((((v >> sh[i]) & max[i]) * 255 + max[i] / 2) / max[i]) : 0;
            o[3] = 255;
        }
    }
}
static uint32_t texture_2d(surf_t *s, int keyed, uint32_t lo, uint32_t hi) {
    if (s->bpp != 16 && s->bpp != 32) return 0;
    rec_t *r = rec_of(s);
    if (!r->tex2d) r->tex2d = new_id(), r->gen2d = 0;
    if (r->gen2d != s->gen || r->keyed2d != keyed || (keyed && (r->lo != lo || r->hi != hi))) {
        uint8_t *o = texture_cmd(r->tex2d, s->w, s->h, 0);
        convert(s, s->px, 0, 0, s->w, s->h, keyed, lo, hi, o);
        r->gen2d = s->gen, r->keyed2d = keyed, r->lo = lo, r->hi = hi;
    }
    return r->tex2d;
}

/* ---- what Direct3D draws ---- */
static int is_screen(const surf_t *s) { return s->primary || (s->zbuf && s->w == GAME_W && s->h == GAME_H); }

static void state(const rstate_t *st, draw_t *d) {
    memset(d, 0, sizeof *d);
    d->clip[0] = st->clip_l, d->clip[1] = st->clip_t, d->clip[2] = st->clip_r, d->clip[3] = st->clip_b;
    d->zon = st->zenable && st->target->zbuf, d->zwrite = st->zwrite != 0;
    d->zfunc = st->zfunc >= 1 && st->zfunc <= 8 ? st->zfunc : 8;
    d->blend = st->blend != 0;
    if (d->blend) d->src = st->srcblend, d->dst = st->dstblend;
    d->colorkey = st->colorkey != 0;
    d->colorop = st->colorop, d->colorarg1 = st->colorarg1, d->colorarg2 = st->colorarg2;
    d->alphaop = st->alphaop, d->alphaarg1 = st->alphaarg1, d->alphaarg2 = st->alphaarg2;
    if (st->tex) {
        /* Keyed textures get no mipmaps: a distant plane must not thin out. */
        d->mips = !st->colorkey;
        d->tex = texture_3d(st->tex, st->colorkey, d->mips);
        d->opaque_tex = !(st->tex->pf_flags & 1) && !st->tex->amask;
        d->linear = 1;
        d->wrap_u = st->wrap_u, d->wrap_v = st->wrap_v;
    }
    d->alphatest = st->alphatest != 0;
    if (d->alphatest) d->alphafunc = st->alphafunc, d->alpharef = st->alpharef;
    d->specular = st->specular != 0;
    d->fog = st->fog != 0;
    if (d->fog) d->fogc[0] = st->fog_r, d->fogc[1] = st->fog_g, d->fogc[2] = st->fog_b;
    memcpy(d->tfactor, st->tfactor, sizeof d->tfactor);
}
static void put(vert_t *o, const rvert_t *v, const rvert_t *col) {
    o->p[0] = v->x, o->p[1] = v->y, o->p[2] = v->z, o->p[3] = v->rhw;
    o->dif[0] = col->r, o->dif[1] = col->g, o->dif[2] = col->b, o->dif[3] = col->a;
    o->spec[0] = col->sr, o->spec[1] = col->sg, o->spec[2] = col->sb, o->spec[3] = v->fog;
    o->uv[0] = v->u, o->uv[1] = v->v;
}
static void g_triangle(const rstate_t *st, const rvert_t *a, const rvert_t *b, const rvert_t *c) {
    if (!st->target || !is_screen(st->target)) return;
    float area = (b->x - a->x) * (c->y - a->y) - (b->y - a->y) * (c->x - a->x);
    if (area == 0 || !isfinite(area)) return;
    if (st->cull == 2 && area > 0) return;     /* screen y runs down: clockwise is positive */
    if (st->cull == 3 && area < 0) return;
    draw_t d;
    state(st, &d);
    vert_t *o = draw(&d, 3);
    put(&o[0], a, a), put(&o[1], b, st->flat ? a : b), put(&o[2], c, st->flat ? a : c);
}
/* A line or point as a strip a game pixel wide, so it keeps its weight. */
static void g_line(const rstate_t *st, const rvert_t *a, const rvert_t *b) {
    if (!st->target || !is_screen(st->target)) return;
    draw_t d;
    state(st, &d);
    float dx = b->x - a->x, dy = b->y - a->y, len = sqrtf(dx * dx + dy * dy);
    rvert_t q[4] = { *a, *b, *a, *b };
    if (len > 0 && isfinite(len)) {
        float nx = -dy / len * 0.5f, ny = dx / len * 0.5f;
        q[0].x += nx, q[0].y += ny, q[1].x += nx, q[1].y += ny;
        q[2].x -= nx, q[2].y -= ny, q[3].x -= nx, q[3].y -= ny;
    } else {
        q[1].x += 1, q[2].y += 1, q[3].x += 1, q[3].y += 1;
    }
    vert_t *o = draw(&d, 6);
    put(&o[0], &q[0], &q[0]), put(&o[1], &q[1], &q[1]), put(&o[2], &q[2], &q[2]);
    put(&o[3], &q[1], &q[1]), put(&o[4], &q[3], &q[3]), put(&o[5], &q[2], &q[2]);
}
static void record_clear(int l, int t, int r, int b, uint32_t flags, uint32_t argb, float z) {
    if (l < 0) l = 0;
    if (t < 0) t = 0;
    if (r > GAME_W) r = GAME_W;
    if (b > GAME_H) b = GAME_H;
    if (!flags || l >= r || t >= b) return;
    cmd_clear_t *c = (cmd_clear_t *)add(C_CLEAR, sizeof *c);
    c->rect[0] = l, c->rect[1] = t, c->rect[2] = r, c->rect[3] = b;
    c->flags = flags;
    c->rgba[0] = ((argb >> 16) & 255) / 255.f, c->rgba[1] = ((argb >> 8) & 255) / 255.f;
    c->rgba[2] = (argb & 255) / 255.f, c->rgba[3] = 1;
    c->z = z < 0 ? 0 : z > 1 ? 1 : z;
}
static void g_clear(surf_t *t, int l, int tp, int r, int b, uint32_t flags, uint32_t argb, float z) {
    if (is_screen(t)) record_clear(l, tp, r, b, flags, argb, z);
}
static void g_end_scene(surf_t *t) { (void)t; }
static void g_sync(void) { }

static const d3d_gpu_t g_gles = { "gles", g_triangle, g_line, g_clear, g_end_scene, g_sync };

/* ---- DirectDraw's drawing on the screen ---- */
static void quad(uint32_t tex, int dl, int dt, int dr, int db, float u0, float v0, float u1, float v1, int keyed) {
    draw_t d;
    memset(&d, 0, sizeof d);
    d.clip[2] = GAME_W, d.clip[3] = GAME_H;
    d.zfunc = 8;
    d.tex = tex;
    d.colorkey = keyed, d.opaque_tex = 1;
    d.colorop = 2, d.colorarg1 = 2;           /* the texture, as it is */
    d.alphaop = 2, d.alphaarg1 = 2;
    float x[4] = { (float)dl, (float)dr, (float)dl, (float)dr }, y[4] = { (float)dt, (float)dt, (float)db, (float)db };
    float u[4] = { u0, u1, u0, u1 }, v[4] = { v0, v0, v1, v1 };
    static const int order[6] = { 0, 1, 2, 1, 3, 2 };
    vert_t *o = draw(&d, 6);
    for (int i = 0; i < 6; i++) {
        int k = order[i];
        memset(&o[i], 0, sizeof o[i]);
        o[i].p[0] = x[k], o[i].p[1] = y[k], o[i].p[3] = 1;
        o[i].dif[0] = o[i].dif[1] = o[i].dif[2] = o[i].dif[3] = 1;
        o[i].uv[0] = u[k], o[i].uv[1] = v[k];
    }
}
static int g_blit(surf_t *d, int dl, int dt, int dr, int db, surf_t *s, int sl, int st, int sr, int sb,
                  int keyed, uint32_t klo, uint32_t khi) {
    if (!is_screen(d)) return 0;
    if (is_screen(s) || dr <= dl || db <= dt || sr <= sl || sb <= st || s->w <= 0 || s->h <= 0) return 1;
    uint32_t tex = texture_2d(s, keyed, klo, khi);
    if (tex) quad(tex, dl, dt, dr, db, (float)sl / s->w, (float)st / s->h, (float)sr / s->w, (float)sb / s->h, keyed);
    return 1;
}
static int g_fill(surf_t *d, int l, int t, int r, int b, uint32_t value) {
    if (d->caps & CAPS_ZBUFFER) {
        if (d->w == GAME_W && d->h == GAME_H) record_clear(l, t, r, b, 2, 0, (float)(value & 0xFFFF) / 65535.f);
        return 0;                             /* memory too: harmless */
    }
    if (!is_screen(d)) return 0;
    uint32_t argb = d->bpp == 16 ? (value & 0xF800) << 8 | (value & 0x07E0) << 5 | (value & 0x001F) << 3 : value;
    record_clear(l, t, r, b, 1, argb, 1);
    return 1;
}

/* Text: GDI draws into an overlay, and what it touched goes over the canvas. */
static uint8_t *g_text;
static size_t g_text_size;
static uint32_t g_text_tex;
static uint8_t *g_getdc(surf_t *s) {
    if (!is_screen(s) || s->bpp != 16) return NULL;
    size_t n = (size_t)s->pitch * s->h;
    if (n != g_text_size) {
        g_text = (uint8_t *)realloc(g_text, n);
        g_text_size = n;
        for (size_t i = 0; i < n / 2; i++) ((uint16_t *)g_text)[i] = TEXT_KEY;
    }
    return g_text;
}
static void g_releasedc(surf_t *s) {
    if (!is_screen(s) || s->bpp != 16 || !g_text) return;
    int l = s->w, t = s->h, r = 0, b = 0;
    for (int y = 0; y < s->h; y++) {
        const uint16_t *row = (const uint16_t *)(g_text + (size_t)y * s->pitch);
        int x0 = 0, x1 = s->w;
        while (x0 < s->w && row[x0] == TEXT_KEY) x0++;
        if (x0 == s->w) continue;
        while (row[x1 - 1] == TEXT_KEY) x1--;
        if (x0 < l) l = x0;
        if (x1 > r) r = x1;
        if (y < t) t = y;
        b = y + 1;
    }
    if (r <= l) return;
    if (!g_text_tex) g_text_tex = new_id();
    uint8_t *o = texture_cmd(g_text_tex, r - l, b - t, 0);
    convert(s, g_text, l, t, r - l, b - t, 1, TEXT_KEY, TEXT_KEY, o);
    quad(g_text_tex, l, t, r, b, 0, 0, 1, 1, 1);
    for (int y = t; y < b; y++) {
        uint16_t *row = (uint16_t *)(g_text + (size_t)y * s->pitch);
        for (int x = l; x < r; x++) row[x] = TEXT_KEY;
    }
}
static void g_free(surf_t *s) {
    rec_t *r = (rec_t *)s->gpu;
    if (!r) return;
    drop_id(r->tex3d[0]), drop_id(r->tex3d[1]), drop_id(r->tex2d);
    free(r);
    s->gpu = NULL;
}

/* ---- replaying: the SDL thread, which holds the context ---- */
static SDL_Window *g_win;
static SDL_GLContext g_ctx;
static GLuint g_prog, g_present_prog, g_vbo, g_vao, g_empty_vao;
static GLuint g_ms_fbo, g_ms_color, g_ms_depth, g_fbo, g_canvas, g_samplers[12];
static int g_scale = 3, g_have_frame;      /* g_scale: the most it draws at */
static int g_cw = GAME_W * 3, g_ch = GAME_H * 3, g_samples;
#define CX(x) ((x) * g_cw / GAME_W)      /* game pixels to canvas pixels */
#define CY(y) ((y) * g_ch / GAME_H)
static GLuint *g_names;
static uint32_t g_nnames;
static float g_aniso;
static struct { GLint size, tex, flags, colorop, alphaop, test, tf, fogc; } u;

static const char *k_vs =
    "#version 300 es\n"
    "layout(location=0) in vec4 p; layout(location=1) in vec4 dif; layout(location=2) in vec4 spec; layout(location=3) in vec2 uv;\n"
    "uniform vec2 size;\n"
    "out vec4 v_dif; out vec4 v_spec; out vec2 v_uv;\n"
    "void main() {\n"
    "    float w = p.w > 0.0 && p.w < 1e30 ? 1.0 / p.w : 1.0;\n"
    "    vec2 n = p.xy / size * 2.0 - 1.0;\n"          /* row 0 of the canvas is the game's top */
    "    gl_Position = vec4(n * w, (clamp(p.z, 0.0, 1.0) * 2.0 - 1.0) * w, w);\n"
    "    v_dif = dif; v_spec = spec; v_uv = uv;\n"
    "}\n";
/* Direct3D 6's stage 0, colour key, alpha test, specular and fog. */
static const char *k_fs =
    "#version 300 es\n"
    "precision highp float; precision highp int;\n"
    "in vec4 v_dif; in vec4 v_spec; in vec2 v_uv;\n"
    "uniform sampler2D tex;\n"
    "uniform ivec4 flags;\n"      /* has texture, colour key, opaque format, unused */
    "uniform ivec3 colorop;\n"    /* op, arg1, arg2 */
    "uniform ivec3 alphaop;\n"
    "uniform ivec4 test;\n"       /* alpha test, func, specular, fog */
    "uniform vec4 tf; uniform vec4 fogc;\n"
    "out vec4 o;\n"
    "vec4 arg(int a, vec4 t) {\n"
    "    int k = a & 15;\n"
    "    vec4 r = k == 2 ? t : k == 3 ? tf : v_dif;\n"
    "    if ((a & 32) != 0) r = vec4(r.w);\n"
    "    if ((a & 16) != 0) r = 1.0 - r;\n"
    "    return r;\n"
    "}\n"
    "vec4 op(int n, vec4 a, vec4 b) {\n"
    "    if (n == 2) return a; if (n == 3) return b; if (n == 4) return a * b;\n"
    "    if (n == 5) return min(a * b * 2.0, vec4(1.0)); if (n == 6) return min(a * b * 4.0, vec4(1.0));\n"
    "    if (n == 7) return min(a + b, vec4(1.0)); if (n == 8) return clamp(a + b - 0.5, vec4(0.0), vec4(1.0));\n"
    "    if (n == 10) return max(a - b, vec4(0.0)); if (n == 11) return min(a + b - a * b, vec4(1.0));\n"
    "    return b;\n"
    "}\n"
    "void main() {\n"
    "    vec4 t = vec4(1.0);\n"
    "    bool has = flags.x != 0;\n"
    "    if (has) {\n"
    "        t = texture(tex, v_uv);\n"
    "        if (flags.y != 0) {\n"
    "            if (flags.z != 0) { if (t.a < 0.5) discard; t = vec4(t.rgb / t.a, 1.0); }\n"
    "            else if (t.a <= 0.0) discard;\n"
    "        }\n"
    "    }\n"
    "    vec4 c;\n"
    "    c.rgb = has && colorop.x != 1 ? op(colorop.x, arg(colorop.y, t), arg(colorop.z, t)).rgb : v_dif.rgb;\n"
    "    c.a = has && alphaop.x != 1 ? op(alphaop.x, arg(alphaop.y, t), arg(alphaop.z, t)).a : v_dif.a;\n"
    "    if (test.x != 0) {\n"
    "        float a = floor(c.a * 255.0 + 0.5), r = fogc.w;\n"
    "        int f = test.y;\n"
    "        bool pass = f == 1 ? false : f == 2 ? a < r : f == 3 ? a == r : f == 4 ? a <= r\n"
    "                  : f == 5 ? a > r : f == 6 ? a != r : f == 7 ? a >= r : true;\n"
    "        if (!pass) discard;\n"
    "    }\n"
    "    if (test.z != 0) c.rgb = min(c.rgb + v_spec.rgb, vec3(1.0));\n"
    "    if (test.w != 0) c.rgb = mix(fogc.rgb, c.rgb, clamp(v_spec.a, 0.0, 1.0));\n"
    "    o = c;\n"
    "}\n";
/* The canvas to the window: row 0 at the top. */
static const char *k_present_vs =
    "#version 300 es\n"
    "out vec2 v_uv; uniform float flip;\n"
    "void main() {\n"
    "    vec2 c = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));\n"
    "    v_uv = vec2(c.x, mix(c.y, 1.0 - c.y, flip));\n"
    "    gl_Position = vec4(c * 2.0 - 1.0, 0.0, 1.0);\n"
    "}\n";
static const char *k_present_fs =
    "#version 300 es\n"
    "precision highp float;\n"
    "in vec2 v_uv; uniform sampler2D tex; out vec4 o;\n"
    "void main() { o = vec4(texture(tex, v_uv).rgb, 1.0); }\n";

static GLuint shader(GLenum kind, const char *src) {
    GLuint s = glCreateShader(kind);
    glShaderSource(s, 1, &src, NULL);
    glCompileShader(s);
    GLint ok = 0;
    glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char log[1024];
        glGetShaderInfoLog(s, sizeof log, NULL, log);
        fprintf(stderr, "[gles] shader: %s\n", log);
        return 0;
    }
    return s;
}
static GLuint program(const char *vs, const char *fs) {
    GLuint v = shader(GL_VERTEX_SHADER, vs), f = shader(GL_FRAGMENT_SHADER, fs);
    if (!v || !f) return 0;
    GLuint p = glCreateProgram();
    glAttachShader(p, v), glAttachShader(p, f);
    glLinkProgram(p);
    GLint ok = 0;
    glGetProgramiv(p, GL_LINK_STATUS, &ok);
    return ok ? p : 0;
}

static GLuint name_of(uint32_t id) { return id < g_nnames ? g_names[id] : 0; }
static void play_texture(const cmd_tex_t *c) {
    if (c->id >= g_nnames) {
        uint32_t n = c->id * 2 + 64;
        g_names = (GLuint *)realloc(g_names, n * sizeof *g_names);
        memset(g_names + g_nnames, 0, (n - g_nnames) * sizeof *g_names);
        g_nnames = n;
    }
    if (!g_names[c->id]) glGenTextures(1, &g_names[c->id]);
    glBindTexture(GL_TEXTURE_2D, g_names[c->id]);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, c->w, c->h, 0, GL_RGBA, GL_UNSIGNED_BYTE, c + 1);
    if (c->mips) {
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 1000);
        glGenerateMipmap(GL_TEXTURE_2D);
    } else {
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 0);
    }
}

static GLenum blend_factor(int f) {
    static const GLenum k[] = { GL_ONE, GL_ZERO, GL_ONE, GL_SRC_COLOR, GL_ONE_MINUS_SRC_COLOR, GL_SRC_ALPHA,
        GL_ONE_MINUS_SRC_ALPHA, GL_DST_ALPHA, GL_ONE_MINUS_DST_ALPHA, GL_DST_COLOR, GL_ONE_MINUS_DST_COLOR,
        GL_SRC_ALPHA_SATURATE };
    return f >= 0 && f < 12 ? k[f] : GL_ONE;
}
static void play_draw(const cmd_draw_t *c) {
    const draw_t *d = &c->st;
    static const GLenum zf[9] = { GL_ALWAYS, GL_NEVER, GL_LESS, GL_EQUAL, GL_LEQUAL, GL_GREATER, GL_NOTEQUAL, GL_GEQUAL, GL_ALWAYS };
    glScissor(CX(d->clip[0]), CY(d->clip[1]), CX(d->clip[2]) - CX(d->clip[0]), CY(d->clip[3]) - CY(d->clip[1]));
    if (d->zon) glEnable(GL_DEPTH_TEST), glDepthFunc(zf[d->zfunc]), glDepthMask(d->zwrite ? GL_TRUE : GL_FALSE);
    else glDisable(GL_DEPTH_TEST);
    if (d->blend) {
        GLenum s = blend_factor(d->src), t = blend_factor(d->dst);
        if (d->src == 12) s = GL_SRC_ALPHA, t = GL_ONE_MINUS_SRC_ALPHA;
        if (d->src == 13) s = GL_ONE_MINUS_SRC_ALPHA, t = GL_SRC_ALPHA;
        glEnable(GL_BLEND), glBlendFunc(s, t);
    } else glDisable(GL_BLEND);
    GLuint tex = d->tex ? name_of(d->tex) : 0;
    glBindTexture(GL_TEXTURE_2D, tex);
    /* samplers: 0 nearest, 1 linear, 2 mipmapped; times wrap u, wrap v */
    int filter = !d->linear ? 0 : d->mips ? 2 : 1;
    glBindSampler(0, g_samplers[filter * 4 + (d->wrap_u ? 1 : 0) + (d->wrap_v ? 2 : 0)]);
    glUniform4i(u.flags, tex != 0, d->colorkey, d->opaque_tex, 0);
    glUniform3i(u.colorop, d->colorop, d->colorarg1, d->colorarg2);
    glUniform3i(u.alphaop, d->alphaop, d->alphaarg1, d->alphaarg2);
    glUniform4i(u.test, d->alphatest, d->alphafunc, d->specular, d->fog);
    glUniform4fv(u.tf, 1, d->tfactor);
    glUniform4f(u.fogc, d->fogc[0], d->fogc[1], d->fogc[2], d->alpharef);
    glDrawArrays(GL_TRIANGLES, (GLint)c->first, (GLsizei)c->count);
}

static void replay(const list_t *l) {
    glBindFramebuffer(GL_FRAMEBUFFER, g_ms_fbo);
    glViewport(0, 0, g_cw, g_ch);
    glUseProgram(g_prog);
    glUniform2f(u.size, GAME_W, GAME_H);
    glUniform1i(u.tex, 0);
    glActiveTexture(GL_TEXTURE0);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
    glBindVertexArray(g_vao);
    glBindBuffer(GL_ARRAY_BUFFER, g_vbo);
    if (l->nv) glBufferData(GL_ARRAY_BUFFER, (GLsizeiptr)(l->nv * sizeof *l->v), l->v, GL_STREAM_DRAW);
    glEnable(GL_SCISSOR_TEST);
    glDisable(GL_CULL_FACE);
    glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_FALSE);   /* the screen has no alpha */
    for (size_t at = 0; at < l->len;) {
        const head_t *h = (const head_t *)(l->cmd + at);
        const void *c = h + 1;
        switch (h->kind) {
        case C_DRAW: play_draw((const cmd_draw_t *)c); break;
        case C_CLEAR: {
            const cmd_clear_t *k = (const cmd_clear_t *)c;
            glScissor(CX(k->rect[0]), CY(k->rect[1]), CX(k->rect[2]) - CX(k->rect[0]), CY(k->rect[3]) - CY(k->rect[1]));
            GLbitfield bits = 0;
            if (k->flags & 1) glClearColor(k->rgba[0], k->rgba[1], k->rgba[2], 1), bits |= GL_COLOR_BUFFER_BIT;
            if (k->flags & 2) glDepthMask(GL_TRUE), glClearDepthf(k->z), bits |= GL_DEPTH_BUFFER_BIT;
            glClear(bits);
            break;
        }
        case C_TEXTURE: play_texture((const cmd_tex_t *)c); break;
        case C_DELETE: {
            uint32_t id = *(const uint32_t *)c;
            if (id < g_nnames && g_names[id]) glDeleteTextures(1, &g_names[id]), g_names[id] = 0;
            break;
        }
        default: break;
        }
        at += h->size;
    }
    glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
    glDisable(GL_SCISSOR_TEST);
}

/* The canvas: what is drawn into (four samples a pixel) and what it resolves
 * to. An old picture is carried over to a new size. */
static int make_canvas(int w, int h) {
    GLuint ms, color, depth, tex, fbo;
    glGenFramebuffers(1, &ms);
    glBindFramebuffer(GL_FRAMEBUFFER, ms);
    glGenRenderbuffers(1, &color);
    glBindRenderbuffer(GL_RENDERBUFFER, color);
    glRenderbufferStorageMultisample(GL_RENDERBUFFER, g_samples, GL_RGBA8, w, h);
    glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, color);
    glGenRenderbuffers(1, &depth);
    glBindRenderbuffer(GL_RENDERBUFFER, depth);
    glRenderbufferStorageMultisample(GL_RENDERBUFFER, g_samples, GL_DEPTH_COMPONENT24, w, h);
    glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, depth);
    int ok = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
    glDisable(GL_SCISSOR_TEST), glDisable(GL_DEPTH_TEST), glDisable(GL_BLEND);
    glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE), glDepthMask(GL_TRUE);
    glClearColor(0, 0, 0, 1), glClearDepthf(1);
    glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
    if (g_canvas) {                          /* the old picture, row for row */
        glViewport(0, 0, w, h);
        glUseProgram(g_present_prog);
        glUniform1f(glGetUniformLocation(g_present_prog, "flip"), 0);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, g_canvas);
        glBindSampler(0, g_samplers[4 * 1]);
        glBindVertexArray(g_empty_vao);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    }
    glGenTextures(1, &tex);
    glBindTexture(GL_TEXTURE_2D, tex);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 0);
    glGenFramebuffers(1, &fbo);
    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0);
    ok = ok && glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
    glBindFramebuffer(GL_READ_FRAMEBUFFER, ms);
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, fbo);
    glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL_COLOR_BUFFER_BIT, GL_NEAREST);
    if (g_canvas) {
        glDeleteFramebuffers(1, &g_ms_fbo), glDeleteFramebuffers(1, &g_fbo);
        glDeleteRenderbuffers(1, &g_ms_color), glDeleteRenderbuffers(1, &g_ms_depth);
        glDeleteTextures(1, &g_canvas);
    }
    g_ms_fbo = ms, g_ms_color = color, g_ms_depth = depth, g_canvas = tex, g_fbo = fbo;
    g_cw = w, g_ch = h;
    return ok;
}

/* Where the picture goes in a window of this size. */
static void picture_size(int ww, int wh, int *w, int *h) {
    if ((long long)ww * GAME_H > (long long)wh * GAME_W) *h = wh, *w = (int)((long long)wh * GAME_W / GAME_H);
    else *w = ww, *h = (int)((long long)ww * GAME_H / GAME_W);
}

/* Draw as many pixels as the screen shows of the picture, and no more. */
static void fit_canvas(void) {
    int ww = 0, wh = 0, w, h;
    SDL_GL_GetDrawableSize(g_win, &ww, &wh);
    if (ww <= 0 || wh <= 0) return;
    picture_size(ww, wh, &w, &h);
    if (w > GAME_W * g_scale) w = GAME_W * g_scale, h = GAME_H * g_scale;
    if (w < GAME_W) w = GAME_W, h = GAME_H;
    if (w == g_cw && h == g_ch) return;
    make_canvas(w, h);
    fprintf(stderr, "[gles] drawing at %dx%d\n", w, h);
}

/* The context to this thread; rebound when the window changes size, since a
 * folding phone can give the window a new surface that SDL's cache hides. */
static void current(void) {
    static int was_w, was_h;
    int ww = 0, wh = 0;
    SDL_GL_GetDrawableSize(g_win, &ww, &wh);
    if (ww != was_w || wh != was_h) {
        SDL_GL_MakeCurrent(g_win, NULL);
        was_w = ww, was_h = wh;
    }
    SDL_GL_MakeCurrent(g_win, g_ctx);
}

static void to_window(void) {
    int ww = 0, wh = 0;
    SDL_GL_GetDrawableSize(g_win, &ww, &wh);
    if (ww <= 0 || wh <= 0) return;
    int w, h;
    picture_size(ww, wh, &w, &h);
    int x = (ww - w) / 2, y = (wh - h) / 2;
    if (hle_screen_top >= 0 && h < wh) y = hle_screen_top < wh - h ? hle_screen_top : wh - h;
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glDisable(GL_SCISSOR_TEST), glDisable(GL_DEPTH_TEST), glDisable(GL_BLEND);
    glViewport(0, 0, ww, wh);
    glClearColor(0, 0, 0, 1);
    glClear(GL_COLOR_BUFFER_BIT);
    glViewport(x, wh - y - h, w, h);
    glUseProgram(g_present_prog);
    glUniform1f(glGetUniformLocation(g_present_prog, "flip"), 1);
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, g_canvas);
    glBindSampler(0, g_samplers[4 * 1]);                 /* linear, clamped */
    glBindVertexArray(g_empty_vao);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    hle_screen_gl_picture(GAME_W, GAME_H, x, y, w, h);
}

void pw_gl_redraw(void) {
    if (!g_ctx || !g_have_frame) return;
    current();
    to_window();
    SDL_GL_SwapWindow(g_win);
}


/* When did earlier pictures really reach the screen? Asked a few frames later. */
static void watch_screen(void) {
#ifdef __ANDROID__
    static PFNEGLGETNEXTFRAMEIDANDROIDPROC next_id;
    static PFNEGLGETFRAMETIMESTAMPSANDROIDPROC stamps;
    static EGLSurface of;
    static EGLuint64KHR ids[8];
    static int64_t due[8];
    static unsigned n;
    static int64_t last;
    static int looked;
    if (!looked) {
        looked = 1;
        next_id = (PFNEGLGETNEXTFRAMEIDANDROIDPROC)eglGetProcAddress("eglGetNextFrameIdANDROID");
        stamps = (PFNEGLGETFRAMETIMESTAMPSANDROIDPROC)eglGetProcAddress("eglGetFrameTimestampsANDROID");
    }
    if (!next_id || !stamps) return;
    EGLDisplay d = eglGetCurrentDisplay();
    EGLSurface s = eglGetCurrentSurface(EGL_DRAW);
    if (s != of) {
        of = s, n = 0, last = 0;
        eglSurfaceAttrib(d, s, EGL_TIMESTAMPS_ANDROID, EGL_TRUE);
    }
    if (n >= 4) {
        static const EGLint what[2] = { EGL_DISPLAY_PRESENT_TIME_ANDROID, EGL_RENDERING_COMPLETE_TIME_ANDROID };
        EGLnsecsANDROID at[2] = { 0, 0 };
        if (stamps(d, s, ids[(n - 4) & 7], 2, what, at) && at[0] > 0) {
            if (last) pw_perf_shown(at[0] - last);
            last = at[0];
            pw_displayed(at[0], due[(n - 4) & 7], at[1] > 0 ? at[1] : 0);
        } else last = 0;
    }
    if (next_id(d, s, &ids[n & 7])) due[n & 7] = pw_stats.due, n++;
#endif
}

/* Move what was recorded up to the last flip into g_play; keep the rest. */
int pw_gl_take(void) {
    if (!g_rec.flips) return 0;
    list_t t = g_play;
    g_play = g_rec;
    g_rec = t;
    g_rec.len = g_rec.nv = g_rec.flip_len = g_rec.flip_nv = 0;
    g_rec.flips = 0;
    g_last_draw = (size_t)-1;
    /* Anything after the flip belongs to the next frame. */
    for (size_t at = g_play.flip_len; at < g_play.len;) {
        const head_t *h = (const head_t *)(g_play.cmd + at);
        size_t body = h->size - sizeof *h;
        void *o = add(h->kind, body);
        memcpy(o, h + 1, body);
        if (h->kind == C_DRAW) ((cmd_draw_t *)o)->first -= (uint32_t)g_play.flip_nv;
        at += h->size;
    }
    if (g_play.nv > g_play.flip_nv) {
        size_t n = g_play.nv - g_play.flip_nv;
        memcpy(verts(n), g_play.v + g_play.flip_nv, n * sizeof *g_play.v);
    }
    g_last_draw = (size_t)-1;
    g_play.len = g_play.flip_len, g_play.nv = g_play.flip_nv;
    return 1;
}

/* Ask for the picture at a particular refresh of the display. */
static void present_at(int64_t ns) {
#ifdef __ANDROID__
    static PFNEGLPRESENTATIONTIMEANDROIDPROC when;
    static int looked;
    if (!looked) looked = 1, when = (PFNEGLPRESENTATIONTIMEANDROIDPROC)eglGetProcAddress("eglPresentationTimeANDROID");
    if (when && ns) when(eglGetCurrentDisplay(), eglGetCurrentSurface(EGL_DRAW), (EGLnsecsANDROID)ns);
#else
    (void)ns;
#endif
}

void pw_gl_show(void) {
    hle_block_begin();
    struct timespec a, b;
    clock_gettime(CLOCK_MONOTONIC, &a);
    current();
    fit_canvas();
    replay(&g_play);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, g_ms_fbo);
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, g_fbo);
    glBlitFramebuffer(0, 0, g_cw, g_ch, 0, 0, g_cw, g_ch, GL_COLOR_BUFFER_BIT, GL_NEAREST);
    g_have_frame = 1;
    to_window();
    present_at(pw_stats.present);
    watch_screen();
    SDL_GL_SwapWindow(g_win);
    clock_gettime(CLOCK_MONOTONIC, &b);
    pw_perf_gl((int64_t)(b.tv_sec - a.tv_sec) * 1000000000 + (b.tv_nsec - a.tv_nsec));
    hle_block_end();
}

static void g_flip(surf_t *front, surf_t *back) {
    (void)front, (void)back;
    add(C_FLIP, 0);
    g_rec.flip_len = g_rec.len, g_rec.flip_nv = g_rec.nv;
    g_rec.flips++;
    if (pw_on_main_thread()) {              /* a loading screen: nobody else will show it */
        if (pw_gl_take()) pw_gl_show();
    } else {
        pw_flip_gate();                     /* one picture for each step of the game */
    }
}

void pw_gl_shot(const char *path) {
    if (!g_ctx) return;
    int w = 0, h = 0;
    current();
    SDL_GL_GetDrawableSize(g_win, &w, &h);
    uint8_t *px = (uint8_t *)malloc((size_t)w * h * 4);
    to_window();                            /* read before the swap */
    glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, px);
    FILE *f = fopen(path, "wb");
    if (f) {
        fprintf(f, "P6\n%d %d\n255\n", w, h);
        for (int y = h - 1; y >= 0; y--)
            for (int x = 0; x < w; x++) fwrite(px + ((size_t)y * w + x) * 4, 1, 3, f);
        fclose(f);
    }
    free(px);
    fprintf(stderr, "[gles] shot %s, error 0x%x\n", path, glGetError());
}

void pw_gl_prepare(void) {
    SDL_SetHint(SDL_HINT_OPENGL_ES_DRIVER, "1");
    if (SDL_InitSubSystem(SDL_INIT_VIDEO)) return;
    SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_ES);
    SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 3);
    SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 0);
    SDL_GL_SetAttribute(SDL_GL_RED_SIZE, 8);
    SDL_GL_SetAttribute(SDL_GL_GREEN_SIZE, 8);
    SDL_GL_SetAttribute(SDL_GL_BLUE_SIZE, 8);
    SDL_GL_SetAttribute(SDL_GL_DEPTH_SIZE, 0);
    hle_screen_gl = 1;
}

int pw_gl_init(int scale) {
    g_win = SDL_GetWindowFromID(1);
    if (!g_win) return -1;
    g_ctx = SDL_GL_CreateContext(g_win);
    if (!g_ctx) { fprintf(stderr, "[gles] no context: %s\n", SDL_GetError()); return -1; }
    SDL_GL_SetSwapInterval(1);
    g_scale = scale < 1 ? 1 : scale > 4 ? 4 : scale;
    g_prog = program(k_vs, k_fs);
    g_present_prog = program(k_present_vs, k_present_fs);
    if (!g_prog || !g_present_prog) goto fail;
    u.size = glGetUniformLocation(g_prog, "size"), u.tex = glGetUniformLocation(g_prog, "tex");
    u.flags = glGetUniformLocation(g_prog, "flags"), u.colorop = glGetUniformLocation(g_prog, "colorop");
    u.alphaop = glGetUniformLocation(g_prog, "alphaop"), u.test = glGetUniformLocation(g_prog, "test");
    u.tf = glGetUniformLocation(g_prog, "tf"), u.fogc = glGetUniformLocation(g_prog, "fogc");

    glGenVertexArrays(1, &g_empty_vao);
    glGenVertexArrays(1, &g_vao);
    glBindVertexArray(g_vao);
    glGenBuffers(1, &g_vbo);
    glBindBuffer(GL_ARRAY_BUFFER, g_vbo);
    for (int i = 0; i < 4; i++) glEnableVertexAttribArray((GLuint)i);
    glVertexAttribPointer(0, 4, GL_FLOAT, GL_FALSE, sizeof(vert_t), (void *)offsetof(vert_t, p));
    glVertexAttribPointer(1, 4, GL_FLOAT, GL_FALSE, sizeof(vert_t), (void *)offsetof(vert_t, dif));
    glVertexAttribPointer(2, 4, GL_FLOAT, GL_FALSE, sizeof(vert_t), (void *)offsetof(vert_t, spec));
    glVertexAttribPointer(3, 2, GL_FLOAT, GL_FALSE, sizeof(vert_t), (void *)offsetof(vert_t, uv));

    const char *ext = (const char *)glGetString(GL_EXTENSIONS);
    if (ext && strstr(ext, "GL_EXT_texture_filter_anisotropic")) {
        glGetFloatv(GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT, &g_aniso);
        if (g_aniso > 8) g_aniso = 8;
    }
    glGenSamplers(12, g_samplers);
    for (int i = 0; i < 12; i++) {
        int filter = i / 4;
        GLuint s = g_samplers[i];
        glSamplerParameteri(s, GL_TEXTURE_MIN_FILTER, filter == 0 ? GL_NEAREST : filter == 1 ? GL_LINEAR : GL_LINEAR_MIPMAP_LINEAR);
        glSamplerParameteri(s, GL_TEXTURE_MAG_FILTER, filter == 0 ? GL_NEAREST : GL_LINEAR);
        glSamplerParameteri(s, GL_TEXTURE_WRAP_S, i & 1 ? GL_REPEAT : GL_CLAMP_TO_EDGE);
        glSamplerParameteri(s, GL_TEXTURE_WRAP_T, i & 2 ? GL_REPEAT : GL_CLAMP_TO_EDGE);
        if (filter == 2 && g_aniso > 1) glSamplerParameterf(s, GL_TEXTURE_MAX_ANISOTROPY_EXT, g_aniso);
    }

    GLint samples = 0;
    glGetIntegerv(GL_MAX_SAMPLES, &samples);
    g_samples = samples > 4 ? 4 : samples;
    int w = GAME_W * g_scale, h = GAME_H * g_scale;
    if (!make_canvas(w, h)) goto fail;
    GLenum err = glGetError();
    if (err) { fprintf(stderr, "[gles] setting up: 0x%x\n", err); goto fail; }

    hle_d3d_gpu = &g_gles;
    hle_dd_blit_hook = g_blit;
    hle_dd_fill_hook = g_fill;
    hle_dd_getdc_hook = g_getdc;
    hle_dd_releasedc_hook = g_releasedc;
    hle_dd_free_hook = g_free;
    hle_dd_flip_hook = g_flip;
    fprintf(stderr, "[gles] drawing on %s, %dx%d, %d samples, anisotropy %.0f\n",
            (const char *)glGetString(GL_RENDERER), w, h, g_samples, g_aniso);
    return 0;
fail:
    SDL_GL_DeleteContext(g_ctx);
    g_ctx = NULL;
    return -1;
}
