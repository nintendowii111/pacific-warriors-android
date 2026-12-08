/* What Pacific Warriors needs beyond win32hle, shared by the Linux test host
 * and the Android app: a few missing imports, a virtual joystick, the intro
 * movie skip and the exception-frame stubs. */
#include <pthread.h>
#include <stdio.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <sys/syscall.h>
#include <SDL2/SDL.h>
#include "win32hle.h"
#include "host.h"
#include "recomp_types.h"
#include "pw_core.h"
#include "pw_gles.h"
#include "ddraw_int.h"

/* ---- the virtual joystick (tilt steering feeds it) ---- */
static volatile float g_stick_x, g_stick_y;

void pw_set_stick(float x, float y) {
    g_stick_x = x < -1 ? -1 : x > 1 ? 1 : x;
    g_stick_y = y < -1 ? -1 : y > 1 ? 1 : y;
}

/* -1..1 to a joyGetPosEx axis. The game ignores 5000 counts either side of the
 * centre and reaches full deflection at 30000, so both are undone here: the
 * dead zone is whatever the caller applied and nothing more. */
static uint32_t axis(float v) {
    if (v > -0.001f && v < 0.001f) return 32768;
    float counts = 5000.0f + 25000.0f * (v < 0 ? -v : v);
    return (uint32_t)(32768.0f + (v < 0 ? -counts : counts));
}

static void pw_joySetCapture(void)     { RET(A32(1) == 0 ? 0 : 167, 4); }   /* one stick; 167 = unplugged */
static void pw_joyReleaseCapture(void) { RET(0, 1); }

static void pw_joyGetDevCaps(void) {                       /* (id, JOYCAPSA *, size) */
    uint8_t *c = APTR(1);
    uint32_t n = A32(2);
    if (A32(0) != 0 || !c || n < 0x64) RET(167, 3);
    memset(c, 0, n);
    memcpy(c + 4, "Tilt", 5);
    uint32_t max = 65535, buttons = 4;
    memcpy(c + 0x28, &max, 4), memcpy(c + 0x30, &max, 4);  /* wXmax, wYmax */
    memcpy(c + 0x3C, &buttons, 4);                         /* wNumButtons; wCaps 0 = X and Y only */
    RET(0, 3);
}

static void pw_joyGetPosEx(void) {                         /* (id, JOYINFOEX *) */
    uint32_t *j = APTR(1);
    if (A32(0) != 0 || !j) RET(167, 2);
    j[2] = axis(g_stick_x), j[3] = axis(g_stick_y);        /* X, Y */
    j[4] = j[5] = j[6] = j[7] = 32768;                     /* Z, R, U, V */
    j[8] = 0, j[9] = 0, j[10] = 0xFFFF;                    /* buttons, button number, POV centred */
    RET(0, 2);
}

/* ---- the frame clock ----
 * The game steps and draws at most 30 times a second, by a limiter on
 * GetTickCount that over-corrects: 41, 26, 35, 28 ms. And it draws on its
 * second thread, which a presenter on the first only sees when that thread
 * next looks for input, so the screen got the same unevenness. Here the
 * limiter is switched off and each step of the game waits for the display:
 * show the frame it finished, then step by exactly the time between frames.
 * It stays at 30: the game moves things by a fixed amount each step, so more
 * steps would run it faster. */
#define PW_STATE       0x4F6AACu     /* 3 = the loop is running frames */
#define PW_PERIOD      0x4975B8u     /* the limiter's frame time in ms, a double */
#define PW_PERIOD_30   (1000.0 / 30 - 1.5)

static pthread_t g_main;
int pw_gpu;
int pw_on_main_thread(void) { return pthread_equal(pthread_self(), g_main); }
static pthread_mutex_t g_vm = PTHREAD_MUTEX_INITIALIZER;
#define PW_VSYNCS 128
static int64_t g_vsync_ns, g_vsync_diffs[PW_VSYNCS];
static unsigned g_vsync_n;

/* The display's refresh, as it happens (Android's Choreographer). */
void pw_vsync(int64_t ns) {
    pthread_mutex_lock(&g_vm);
    if (g_vsync_ns && ns > g_vsync_ns) g_vsync_diffs[g_vsync_n++ % PW_VSYNCS] = ns - g_vsync_ns;
    g_vsync_ns = ns;
    pthread_mutex_unlock(&g_vm);
}

/* From the times between recent refresh reports (newest last): *now is the middle
 * one of the last eight, and the return value the display's fastest pace lately.
 * Reports get missed and the screen can slow down for a moment; the game's beat
 * goes by the second, so that neither moves it. 0 when there are too few. */
static int64_t periods(const int64_t *d, int n, int64_t *now) {
    int64_t s[PW_VSYNCS], sum = 0;
    int k = 0;
    *now = 0;
    if (n < 8) return 0;
    for (int i = 0; i < 8; i++) {
        int64_t v = d[n - 8 + i];
        int j = i;
        for (; j && s[j - 1] > v; j--) s[j] = s[j - 1];
        s[j] = v;
    }
    if (s[3] > 4000000 && s[3] < 50000000) *now = s[3];
    int m = 0;
    for (int i = 0; i < n; i++) {
        int64_t v = d[i];
        if (v <= 4000000 || v >= 50000000) continue;
        int j = m++;
        for (; j && s[j - 1] > v; j--) s[j] = s[j - 1];
        s[j] = v;
    }
    if (!m) return 0;
    for (int i = m / 8; i < m && s[i] < s[m / 8] + s[m / 8] / 8; i++) sum += s[i], k++;
    return sum / k;
}

/* The pace of the display and its latest refresh; 0 when nothing reports them. */
static int64_t refresh(int64_t now, int64_t *at, int64_t *seen) {
    int64_t d[PW_VSYNCS];
    pthread_mutex_lock(&g_vm);
    int n = g_vsync_n < PW_VSYNCS ? (int)g_vsync_n : PW_VSYNCS;
    for (int i = 0; i < n; i++) d[i] = g_vsync_diffs[(g_vsync_n - n + i) % PW_VSYNCS];
    *at = g_vsync_ns;
    pthread_mutex_unlock(&g_vm);
    *seen = 0;
    return now - *at > 500000000 ? 0 : periods(d, n, seen);
}

static int64_t now_ns(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000000000 + ts.tv_nsec;
}

pw_stats_t pw_stats;
double pw_test_dt;

/* ---- how the frames are going: five-second stretches, the last minute kept ---- */
typedef struct { unsigned frames, skipped, seen, hitches, late, rates, missed; int64_t step, draw, gl, spare; } perf_t;
/* spare: the least time a finished picture had left before its refresh, +1 s so that 0 is "none" */
#define SPARE_BASE 1000000000LL
#define PERF_KEPT 12
static perf_t g_perf, g_perf_past[PERF_KEPT];  /* counts: a torn read only misprints */
static unsigned g_perf_n;
static int64_t g_period_ns;                    /* the display's refresh, as last measured */
static int64_t g_pace_ns;                      /* its fastest lately */
static int64_t g_shown_at;                     /* a refresh at which a picture really appeared */
static int64_t g_draw_ns;
static volatile int g_draw_tid;
void (*pw_work_hook)(int64_t work_ns, int draw_tid);

static void worst(int64_t *w, int64_t v) { if (v > *w && v < 250000000) *w = v; }

/* A picture reached the screen this long after the one before. */
void pw_perf_shown(int64_t ns) {
    if (!pw_flying || ns > 250000000) return;
    g_perf.seen++;
    if (ns < 27000000 || ns > 40000000) g_perf.hitches++;
}
void pw_perf_gl(int64_t ns) { worst(&g_perf.gl, ns); }
static void least(int64_t *l, int64_t v) { if (v && (!*l || v < *l)) *l = v; }
void pw_displayed(int64_t at, int64_t due, int64_t ready) {
    if (at) g_shown_at = at;
    if (!pw_flying || !due) return;
    if (at && at > due + g_pace_ns / 2) g_perf.missed++;
    if (ready && due - ready < SPARE_BASE / 4 && ready - due < SPARE_BASE / 4) least(&g_perf.spare, SPARE_BASE + due - ready);
}

static void perf_rate(int64_t period, int64_t pace) {
    if (pace) g_pace_ns = pace;
    if (!period) return;
    int64_t was = g_period_ns;
    g_period_ns = period;
    if (was && pw_flying && (period > was + was / 8 || period < was - was / 8)) g_perf.rates++;
}

void pw_perf_text(char *out, size_t n) {
    unsigned kept = g_perf_n < PERF_KEPT ? g_perf_n : PERF_KEPT;
    if (!kept) { snprintf(out, n, "measuring: fly for a few seconds"); return; }
    perf_t all = { 0 };
    for (unsigned i = 0; i < kept; i++) {
        perf_t p = g_perf_past[i];
        all.seen += p.seen, all.hitches += p.hitches, all.skipped += p.skipped, all.late += p.late, all.rates += p.rates;
        all.missed += p.missed, least(&all.spare, p.spare);
        worst(&all.step, p.step), worst(&all.draw, p.draw), worst(&all.gl, p.gl);
    }
    char hitches[24] = "n/a";
    if (all.seen) snprintf(hitches, sizeof hitches, "%u", all.hitches);
    char shown[80] = "";
    if (all.spare)
        snprintf(shown, sizeof shown, "\nshown late %u, ready at least %.0f ms ahead", all.missed, (all.spare - SPARE_BASE) / 1e6);
    snprintf(out, n, "%.1f frames/s   screen %.0f Hz\nlast %u s: hitches %s, skipped %u, late %u, rate changes %u\n"
             "slowest: game %.0f ms, drawing %.0f ms, graphics %.0f ms%s",
             g_perf_past[(g_perf_n - 1) % PERF_KEPT].frames / 5.0, g_period_ns ? 1e9 / g_period_ns : 0.0,
             kept * 5, hitches, all.skipped, all.late, all.rates, all.step / 1e6, all.draw / 1e6, all.gl / 1e6, shown);
}

static void perf_roll(int64_t now) {
    static int64_t since;
    if (now - since < 5000000000LL) return;
    int stale = now - since > 6000000000LL;      /* paused or loading in between */
    since = now;
    if (stale || !pw_flying) { memset(&g_perf, 0, sizeof g_perf); return; }
    g_perf_past[g_perf_n % PERF_KEPT] = g_perf;
    g_perf_n++;
    memset(&g_perf, 0, sizeof g_perf);
    char text[400];
    pw_perf_text(text, sizeof text);
    for (char *t = text; *t; t++) if (*t == '\n') *t = ';';
    fprintf(stderr, "[perf] %s\n", text);
}

/* When to step next: a steady beat, a whole number of refreshes long, eased
 * (never jumped) towards 2 ms after one. */
static int64_t beat(int64_t last, int64_t at, int64_t period, int64_t *step) {
    *step = 1000000000 / 30;
    if (!period) return last + *step;
    int64_t n = (*step + period / 2) / period;
    *step = (n > 0 ? n : 1) * period;
    int64_t target = last + *step;
    int64_t off = (target - 2000000 - at) % period;
    if (off < 0) off += period;
    if (off > period / 2) off -= period;
    return target - (off > 300000 ? 300000 : off < -300000 ? -300000 : off);
}

/* The refresh a picture should appear at: exactly a step after the one before,
 * for as long as that leaves it time to be ready and is not needlessly late.
 * The refresh clock only says roughly where refreshes fall; the times pictures
 * really appeared (shown) say exactly, and asking half a refresh ahead of one of
 * those cannot fall on either side of it by chance. */
static int64_t aim(int64_t *due, int64_t target, int64_t step, int64_t period, int64_t shown) {
    int64_t soonest = target + (period < 12000000 ? 38000000 : 30000000);
    int64_t next = *due + step;
    int fresh = !*due || next < soonest - 3000000 || next > soonest + 18000000;
    if (fresh) next = soonest;
    if (shown && next > shown && next - shown < 1000000000)
        next = shown + (next - shown + (fresh ? period - 1 : period / 2)) / period * period;
    return *due = next;
}

/* Wait for the next frame's time. Returns how long after the last one it is in
 * seconds, and sets *late when this phone is not keeping up. The game's other
 * thread draws while this one waits. */
static double next_frame(int *late) {
    static int64_t last;
    int64_t now = now_ns(), at, seen, period = refresh(now, &at, &seen);
    perf_rate(seen, period);
    int64_t step, target = beat(last, at, period, &step);
    int resumed = !last || now - last > 250000000;
    if (resumed || now > target + step) target = now;
    hle_block_begin();                           /* always: the drawing thread needs its turn */
    if (target > now && target - now < 1000000000) {
        struct timespec ts = { 0, (long)(target - now) };
        nanosleep(&ts, NULL);
    }
    hle_block_end();
    double dt = resumed ? step * 1e-9 : (target - last) * 1e-9;
    if (dt < 0.004) dt = 0.004;
    if (dt > 0.1) dt = 0.1;
    *late = !resumed && (dt * 1e9 > step * 1.5 || now_ns() - target > step / 3);
    last = target;
    pw_stats.at = now_ns();
    static int64_t due;
    pw_stats.present = pw_stats.due = 0;
    if (period && !resumed) {
        pw_stats.due = aim(&due, target, step, period, g_shown_at);
        pw_stats.present = pw_stats.due - period / 2;
    } else due = 0;
    return dt;
}

/* The game's drawing thread draws as fast as it can, and its first thread can
 * be interrupted by it at any call or loop in the middle of a step: the picture
 * then had the plane moved on but not the camera, and the world stood still for
 * a frame and jumped the next. So they take turns. This one is held at each flip
 * until a step is complete; the step waits (drawing_done) until it is back. */
static volatile unsigned g_stepped, g_drawn;     /* steps completed; the one last drawn */
static volatile int64_t g_drawer_at;

static void drawing_done(void) {
    int64_t now = now_ns();
    if (!g_drawer_at || now - g_drawer_at > 300000000) return;    /* it is not drawing */
    for (int64_t until = now + 25000000; g_drawn != g_stepped && now_ns() < until;) {
        hle_block_begin();
        usleep(300);
        hle_block_end();
    }
}
void pw_flip_gate(void) {
    if (pw_on_main_thread()) return;
    static int64_t began;
    if (began) {
        g_draw_ns = now_ns() - began;
        worst(&g_perf.draw, g_draw_ns);
    }
    g_draw_tid = (int)syscall(SYS_gettid);
    static unsigned drew;                        /* the step the picture just drawn shows */
    g_drawn = drew;
    g_drawer_at = now_ns();
    int64_t until = g_drawer_at + 200000000;     /* loading: no steps are coming */
    while (g_stepped == drew && now_ns() < until) {
        hle_block_begin();
        usleep(500);
        hle_block_end();
    }
    drew = g_stepped;
    began = now_ns();
}
static void software_flip(surf_t *front, surf_t *back) { (void)front, (void)back; pw_flip_gate(); }
void pw_software_drawing(void) { hle_dd_flip_hook = software_flip; }

extern int hle_screen_host_paced;
void __real_sub_00441A70(void);
static void chapter_music(void);
static void checkpoint_frame(void);
/* Once a frame, on the game's first thread: (double seconds since the last). */
void __wrap_sub_00441A70(void) {
    double one = 1.0;
    memcpy((void *)ADDR(PW_PERIOD), &one, 8);    /* the game's own limiter: off */
    int late, drawn = 0;
    double dt = next_frame(&late);
    drawing_done();
    if (pw_gpu) {
        drawn = pw_gl_take();
        if (!drawn && pw_flying) g_perf.skipped++;
    } else {
        hle_screen_host_paced = 1;
        hle_screen_hold(200);                    /* only here, while frames keep coming */
        hle_screen_present();
    }
    pw_stats.frames++, pw_stats.late += late;
    if (pw_test_dt > 0) dt = pw_test_dt;
    static int64_t stepped;
    int64_t t = now_ns();
    if (t - stepped > 300000000) pw_stats.sim = 0;
    stepped = t, pw_stats.sim += dt;
    memcpy((void *)ADDR(g_esp + 4), &dt, 8);
    pw_stats.dt = dt;
    int64_t before = now_ns();
    __real_sub_00441A70();
    chapter_music();
    checkpoint_frame();
    g_stepped++;                                 /* now it may be drawn */
    if (pw_flying) g_perf.frames++, g_perf.late += late, worst(&g_perf.step, now_ns() - before);
    if (drawn) {
        pw_gl_show();                            /* while the next picture is drawn */
        if (pw_work_hook) {
            int64_t mine = now_ns() - pw_stats.at;
            pw_work_hook(mine > g_draw_ns ? mine : g_draw_ns, g_draw_tid);
        }
    }
    perf_roll(now_ns());
}

/* ---- pausing (the app's settings screen, or the app leaving the screen) ---- */
void hle_dsound_pause(int paused);
static pthread_mutex_t g_clock = PTHREAD_MUTEX_INITIALIZER;
static volatile int g_pause_wanted;
static uint32_t g_paused_at, g_paused_ms;     /* time the game must not see */

static uint32_t now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint32_t)((uint64_t)ts.tv_sec * 1000u + (uint64_t)ts.tv_nsec / 1000000u);
}
/* The game's two clocks, GetTickCount and timeGetTime: they stop the moment a
 * pause is asked for, so the plane has not flown on when it resumes. */
static void pw_ticks(void) {
    pthread_mutex_lock(&g_clock);
    uint32_t t = (g_pause_wanted ? g_paused_at : now_ms()) - g_paused_ms;
    pthread_mutex_unlock(&g_clock);
    RET(t, 0);
}

void pw_pause(int on) {
    pthread_mutex_lock(&g_clock);
    if (on && !g_pause_wanted) g_paused_at = now_ms();
    else if (!on && g_pause_wanted) g_paused_ms += now_ms() - g_paused_at;
    g_pause_wanted = on;
    pthread_mutex_unlock(&g_clock);
}

/* On the game's thread, from the screen's poll hook: hold it here while paused,
 * still servicing the system's events. */
static void music_poll(void);
void pw_pause_gate(void) {
    music_poll();
    if (MEM32(PW_STATE) != 3) {                  /* no frames to wait on: give the game its limiter back */
        double ms = PW_PERIOD_30, cur;
        memcpy(&cur, (void *)ADDR(PW_PERIOD), 8);
        if (cur == 1.0) memcpy((void *)ADDR(PW_PERIOD), &ms, 8);
    }
    if (!g_pause_wanted) return;
    hle_dsound_pause(1);
    for (int i = 0; g_pause_wanted; i++) {
        SDL_PumpEvents();
        SDL_Delay(20);
        if (i % 5 == 4) {                        /* keep the picture up through a fold or a resume */
            if (pw_gpu) pw_gl_redraw(); else hle_screen_present();
        }
    }
    hle_dsound_pause(0);
}

/* A phone has no mouse. In flight the game reads the pointer as a second stick:
 * it puts it back at (160,100) every frame and flies by how far it has moved.
 * Android's SDL answers a warp by reporting a motion at the warped window
 * point, which maps back through the picture's scale one pixel short on most
 * sizes: a constant nose-down. So nothing moves the pointer but the game.
 * Call once the screen is open. */
extern void (*hle_cursor_hook)(int x, int y);
void pw_no_pointer(void) {
    g_main = pthread_self();
    hle_cursor_hook = NULL;
    SDL_EventState(SDL_MOUSEMOTION, SDL_IGNORE);
}

/* ---- the music ----
 * The soundtrack is audio tracks on the game's CD, played through MCI's
 * "cdaudio" device: from track a up to the start of track b, with a message to
 * the window at the end (the game then starts it again). Here the host plays a
 * file for each track. The drive always opens; a track nobody has is silent. */
#define MCI_CLOSE_CMD 0x804
#define MCI_PLAY_CMD  0x806
#define MCI_STOP_CMD  0x808
#define MCI_PAUSE_CMD 0x809
pw_music_t pw_music;
static uint32_t g_music_window;
static volatile int g_music_over;
static int g_music_track;                          /* what is playing, 0 if nothing */

void pw_music_over(void) { g_music_over = 1; }     /* from any thread */

static void music_poll(void) {                     /* the game's first thread */
    if (!g_music_over) return;
    g_music_over = 0;
    if (g_music_window) hle_post_message(g_music_window, 0x3B9 /* MM_MCINOTIFY */, 1 /* done */, 1 /* device */);
    g_music_window = 0;
}

/* ---- the CD ----
 * The program starts only with a CD-ROM drive holding a disc of the right name.
 * It does its own checking, untouched. When the build was given the owner's disc
 * image, drive D: is that disc: a CD-ROM with the name read from the image. */
static char g_disc[33];
void pw_set_disc(const char *name) { snprintf(g_disc, sizeof g_disc, "%s", name); }

static int disc_drive(const char *root) { return g_disc[0] && root && (root[0] | 32) == 'd' && root[1] == ':'; }

static void pw_GetDriveTypeA(void) {
    const char *r = ASTR(0);
    if (disc_drive(r)) RET(5 /* DRIVE_CDROM */, 1);
    char path[16], host[1024];
    if (!r || !*r) RET(3, 1);
    snprintf(path, sizeof path, "%c:\\", r[0]);
    RET(hle_host_path(path, host, sizeof host) && host[0] ? 3 : 1, 1);
}
static void pw_GetVolumeInformationA(void) {             /* (root, name, nameN, &serial, &maxComp, &flags, fs, fsN) */
    const char *r = ASTR(0);
    char *name = ASTR(1), *fs = ASTR(6);
    int cd = disc_drive(r);
    if (name && A32(2)) snprintf(name, A32(2), "%s", cd ? g_disc : "HLE");
    if (A32(3)) MEM32(A32(3)) = 0x1234ABCDu;
    if (A32(4)) MEM32(A32(4)) = 255;
    if (A32(5)) MEM32(A32(5)) = 0x3u;
    if (fs && A32(7)) snprintf(fs, A32(7), "%s", cd ? "CDFS" : "NTFS");
    RET(1, 8);
}

static void pw_mciSendCommand(void) {              /* (device, message, flags, params) */
    uint32_t msg = A32(1), flags = A32(2), *p = APTR(3);
    if (msg == 0x803 /* open */ && p) p[1] = 1;
    else if (msg == MCI_PLAY_CMD && p) {
        int first = flags & 4 ? (int)(p[1] & 255) : 0, end = flags & 8 ? (int)(p[2] & 255) : 0;
        g_music_window = flags & 1 ? p[0] : 0;
        g_music_over = 0;
        g_music_track = first;
        if (first && pw_music.play) pw_music.play(first, end);
    } else if (msg == MCI_STOP_CMD || msg == MCI_PAUSE_CMD || msg == MCI_CLOSE_CMD) {
        g_music_window = 0, g_music_track = 0;
        if (pw_music.stop) pw_music.stop();
    }
    RET(0, 4);
}

/* Thirty levels, five chapters of six, a track for each chapter (CD tracks 2
 * to 6). The game starts it only when a mission begins at a chapter's first
 * level; entering any other level keeps whatever was playing, or nothing after
 * a pause. So: on coming into a level, ask the game to play its chapter's. */
#define PW_SCREEN 0x498C68u     /* which screen is up: 0 = flying */
#define PW_LEVEL  0x4F8A98u     /* 1..30 */
void sub_0047FC70(void);        /* the game's play(first, last, repeat), cdecl */
volatile int pw_flying;                    /* for the host's controls */
static void chapter_music(void) {
    static uint32_t settled, done_level;
    pw_flying = MEM32(PW_SCREEN) == 0 && MEM32(PW_SCREEN + 4) == 0;
    uint32_t level = MEM32(PW_LEVEL);
    if (MEM32(PW_SCREEN) != 0 || MEM32(PW_SCREEN + 4) != 0 || level < 1 || level > 30) {
        settled = done_level = 0;
        return;
    }
    if (++settled < 3 || level == done_level) return;     /* after the game's own choice */
    done_level = level;
    int track = 2 + (int)(level - 1) / 6;
    if (g_music_track == track) return;
    uint32_t eax = g_eax, ecx = g_ecx, edx = g_edx, args[4] = { 0, (uint32_t)track, (uint32_t)track, 1 };
    g_esp -= sizeof args;
    memcpy((void *)ADDR(g_esp), args, sizeof args);       /* return address, then the three */
    sub_0047FC70();
    g_esp += 12;
    g_eax = eax, g_ecx = ecx, g_edx = edx;
}

/* ---- checkpoints ----
 * The game remembers which themes are open, not how far into one you were. So:
 * as each level begins, keep what the game itself carries from the level before
 * (its routine at 0x443460), and on request start that level again the way a
 * theme button does, then put those things back. */
#define PW_HOLDER  0x4F897Cu     /* +0x644: the player */
#define PW_RESULT  0x4F96F4u     /* 0 flying, 2 level won, 5 then 4 theme won */
#define PW_CP_MAGIC 0x31504350u  /* "PCP1" */
void sub_00443460(void);         /* load level PW_LEVEL; cdecl (1: a new game) */
static char g_cp_path[1024];
static volatile int g_cp_load;

static int theme_start(uint32_t level) { return (level - 1) % 6 == 0; }

int pw_checkpoint_read(const char *path, pw_checkpoint_t *cp) {
    FILE *f = path[0] ? fopen(path, "rb") : NULL;
    if (!f) return 0;
    int ok = fread(cp, sizeof *cp, 1, f) == 1 && cp->magic == PW_CP_MAGIC && cp->level >= 1 && cp->level <= 30;
    fclose(f);
    return ok;
}

static void checkpoint_write(const pw_checkpoint_t *cp) {
    char temp[1100];
    if (!g_cp_path[0]) return;
    snprintf(temp, sizeof temp, "%s.new", g_cp_path);
    FILE *f = fopen(temp, "wb");
    if (!f) return;
    int ok = fwrite(cp, sizeof *cp, 1, f) == 1;
    if (fclose(f) == 0 && ok) rename(temp, g_cp_path);
}

void pw_checkpoint_file(const char *path) { snprintf(g_cp_path, sizeof g_cp_path, "%s", path); }
void pw_checkpoint_load(void) { g_cp_load = 1; }       /* from any thread */

static uint32_t player(void) {
    uint32_t holder = MEM32(PW_HOLDER);
    return holder ? MEM32(holder + 0x644) : 0;
}

static void checkpoint_resume(void) {
    pw_checkpoint_t cp;
    if (!pw_checkpoint_read(g_cp_path, &cp) || !player()) return;
    uint32_t eax = g_eax, ecx = g_ecx, edx = g_edx, args[2] = { 0, 1 };
    MEM32(PW_LEVEL) = cp.level;
    g_esp -= sizeof args;
    memcpy((void *)ADDR(g_esp), args, sizeof args);       /* return address, then "new game" */
    sub_00443460();
    g_esp += 4;
    g_eax = eax, g_ecx = ecx, g_edx = edx;
    uint32_t p = player();
    if (cp.fresh || !p) return;
    MEM32(p + 0x64) = cp.score, MEM32(p + 0x3C0) = cp.lives, MEM32(p + 0x3C4) = cp.extra;
    if (theme_start(cp.level)) return;                    /* the game resets the rest there */
    MEM32(p + 0xCC) = cp.cc;
    for (int i = 0; i < 39; i++) MEM32(p + 0x1B4 + i * 4) = cp.weapons[i];
    for (int i = 0; i < 9; i++) MEM32(p + 0x390 + i * 4) = cp.more[i];
}

static void checkpoint_frame(void) {
    static uint32_t kept, coming, settled, calm;
    uint32_t screen = MEM32(PW_SCREEN), level = MEM32(PW_LEVEL), result = MEM32(PW_RESULT);
    int steady = screen == MEM32(PW_SCREEN + 4);
    calm = steady && (screen == 0 || screen == 5) ? calm + 1 : 0;
    if (g_cp_load && calm > 10) {                         /* the main menu, or in a mission */
        g_cp_load = 0, calm = 0, kept = settled = 0;
        checkpoint_resume();
        return;
    }
    if (!steady || screen != 0 || level < 1 || level > 30) {
        kept = settled = 0;
        return;
    }
    pw_checkpoint_t cp;
    memset(&cp, 0, sizeof cp);
    cp.magic = PW_CP_MAGIC;
    if ((result == 4 || result == 5) && level % 6 == 0) { /* theme won: on to the next */
        if (kept != 100 + level) {
            kept = 100 + level;
            cp.level = level + 1, cp.fresh = 1;
            if (level < 30) checkpoint_write(&cp);
            else if (g_cp_path[0]) remove(g_cp_path);
        }
        return;
    }
    if (result != 0 || kept == level || kept == 100 + level) return;
    if (level != coming) coming = level, settled = 0;
    uint32_t p = player();
    if (++settled < 3 || !p) return;
    kept = level;
    cp.level = level;
    cp.score = MEM32(p + 0x64), cp.lives = MEM32(p + 0x3C0), cp.extra = MEM32(p + 0x3C4), cp.cc = MEM32(p + 0xCC);
    for (int i = 0; i < 39; i++) cp.weapons[i] = MEM32(p + 0x1B4 + i * 4);
    for (int i = 0; i < 9; i++) cp.more[i] = MEM32(p + 0x390 + i * 4);
    checkpoint_write(&cp);
    fprintf(stderr, "[checkpoint] level %u score %u lives %u\n", cp.level, cp.score, cp.lives);
}

/* The game's "set the music volume", 0..1 (it goes to a Windows mixer, which is
 * not here). cdecl. Linked with -Wl,--wrap=sub_0047FD10. */
void __real_sub_0047FD10(void);
void __wrap_sub_0047FD10(void) {
    float v;
    memcpy(&v, (void *)ADDR(g_esp + 4), 4);
    if (pw_music.volume) pw_music.volume(v < 0 ? 0 : v > 1 ? 1 : v);
    __real_sub_0047FD10();
}

/* No mixer or aux device exists here, and each says so. */
static void pw_TerminateThread(void)   { RET(1, 2); }
static void pw_mixerGetDevCaps(void)   { RET(2, 3); }     /* MMSYSERR_BADDEVICEID */
static void pw_auxGetNumDevs(void)     { RET(0, 0); }
static void pw_auxGetDevCaps(void)     { RET(2, 3); }

const win32hle_shim pw_shims[] = {
    { "TerminateThread", pw_TerminateThread }, { "mixerGetDevCapsA", pw_mixerGetDevCaps },
    { "joySetCapture", pw_joySetCapture }, { "joyReleaseCapture", pw_joyReleaseCapture },
    { "joyGetDevCapsA", pw_joyGetDevCaps }, { "joyGetPosEx", pw_joyGetPosEx },
    { "auxGetNumDevs", pw_auxGetNumDevs }, { "auxGetDevCapsA", pw_auxGetDevCaps },
    { "mciSendCommandA", pw_mciSendCommand },
    { "GetDriveTypeA", pw_GetDriveTypeA }, { "GetVolumeInformationA", pw_GetVolumeInformationA },
    { "GetTickCount", pw_ticks }, { "timeGetTime", pw_ticks }, { 0, 0 } };

/* The intro movie (pw.avi) plays through DirectShow, which is not here. The
 * game does not survive the open failing (it goes on to use a null object), so
 * the open itself is replaced: nothing is opened, and the other three movie
 * functions all treat that as "no movie". cdecl: pop the return address only.
 * Linked with -Wl,--wrap=sub_00480000. */
void __wrap_sub_00480000(void) { g_eax = 0; g_esp += 4; }

/* Exception frames: the game installs them, nothing here raises into them yet. */
void recomp_eh_push(recomp_ehframe_t *f) { (void)f; }
void recomp_eh_pop(recomp_ehframe_t *f) { (void)f; }
