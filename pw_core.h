#ifndef PW_CORE_H
#define PW_CORE_H
#include <stdint.h>
#include "win32hle.h"
extern const win32hle_shim pw_shims[];
void pw_set_stick(float x, float y);   /* -1..1; x right, y down (stick pulled back) */
void pw_pause(int on);                 /* from any thread */
void pw_no_pointer(void);              /* after the screen opens */
void pw_vsync(int64_t ns);             /* a display refresh, CLOCK_MONOTONIC */
typedef struct { unsigned frames, late; double dt; int64_t at, present, due; double sim; } pw_stats_t;   /* sim: game seconds since the last load */
extern double pw_test_dt;              /* test host: step by this instead */
extern pw_stats_t pw_stats;
extern int pw_gpu;                     /* the host drew pw_gl_init */
void pw_software_drawing(void);        /* otherwise */
int pw_on_main_thread(void);           /* the thread pw_no_pointer was called on */
void pw_flip_gate(void);               /* the drawing thread, at each flip */
void pw_pause_gate(void);              /* from the screen's poll hook */
typedef struct {                       /* the host's player: any may be NULL */
    void (*play)(int first, int end);  /* CD tracks first .. end-1 (end 0: to the last) */
    void (*stop)(void);
    void (*volume)(float v);           /* 0..1 */
} pw_music_t;
extern pw_music_t pw_music;
void pw_set_disc(const char *name);     /* the name of the CD in drive D: */
void pw_music_over(void);              /* what play started has finished */
void pw_perf_shown(int64_t ns);        /* a picture reached the screen, ns after the last */
/* When one really did (the display's own report), the refresh it was meant for,
 * and when the graphics chip had finished it; 0 for what is not known. */
void pw_displayed(int64_t at, int64_t due, int64_t ready);
void pw_perf_gl(int64_t ns);           /* what showing one took */
void pw_perf_text(char *out, size_t n);    /* the last five seconds, two lines */
extern void (*pw_work_hook)(int64_t work_ns, int draw_tid);   /* the host's, after each frame */
typedef struct {                       /* where to pick up again */
    uint32_t magic, level, fresh, score, lives, extra, cc, weapons[39], more[9];
} pw_checkpoint_t;
void pw_checkpoint_file(const char *path);     /* where it is kept; before the game runs */
int pw_checkpoint_read(const char *path, pw_checkpoint_t *cp);    /* 0: none */
void pw_checkpoint_load(void);                 /* go to it, from any thread */
extern volatile int pw_flying;         /* in a mission, not in a menu */
#endif
