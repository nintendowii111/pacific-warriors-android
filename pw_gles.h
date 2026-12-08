/* The game's drawing on the phone's graphics chip (OpenGL ES 3). */
#ifndef PW_GLES_H
#define PW_GLES_H

/* Before hle_screen_open: ask for a GL window. */
void pw_gl_prepare(void);
/* After it, on the same thread: 0 and in use, or -1 (the caller falls back). */
int pw_gl_init(int scale);
/* The frame clock's two halves: take what the game has drawn (holding the
 * machine), then draw and show it (letting the machine go). */
int pw_gl_take(void);
void pw_gl_show(void);
/* Show the last picture again (paused, or the window changed). */
void pw_gl_redraw(void);
/* The window as it is on screen, to a PPM file (tests). */
void pw_gl_shot(const char *path);

#endif
