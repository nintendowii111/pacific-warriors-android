/* The Android host: SDL's Java activity calls SDL_main, which boots the lifted
 * game under win32hle with a real window. Tilt and settings reach it through
 * the two functions at the bottom. */
#include <dlfcn.h>
#include <jni.h>
#include <sys/resource.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <SDL2/SDL.h>
#include "win32hle.h"
#include "host.h"
#include "pw_core.h"
#include "pw_gles.h"
#include "recomp_types.h"

/* The CD player: GameActivity.music(command, a, b). Any of the game's threads. */
static void java_music(int command, int a, int b) {
    JNIEnv *env = (JNIEnv *)SDL_AndroidGetJNIEnv();
    jobject activity = (jobject)SDL_AndroidGetActivity();
    if (!env || !activity) return;
    jclass c = (*env)->GetObjectClass(env, activity);
    jmethodID m = (*env)->GetMethodID(env, c, "music", "(III)V");
    if (m) (*env)->CallVoidMethod(env, activity, m, (jint)command, (jint)a, (jint)b);
    else (*env)->ExceptionClear(env);
    (*env)->DeleteLocalRef(env, c);
    (*env)->DeleteLocalRef(env, activity);
}
static void music_play(int first, int end) { fprintf(stderr, "[app] music: track %d\n", first); java_music(1, first, end); }
static void music_stop(void) { java_music(2, 0, 0); }
static void music_volume(float v) { java_music(3, (int)(v * 1000), 0); }

/* Android lowers the processor's speed between frames, and is slow to raise it
 * when a scene gets busy. Telling it what each frame takes (Android 13 on) and
 * asking for priority keeps the two threads that matter quick. */
static void keep_quick(int64_t work_ns, int draw_tid) {
    static void *(*manager_of)(void);
    static void *(*open_session)(void *, const int32_t *, size_t, int64_t);
    static int (*report)(void *, int64_t);
    static void (*close_session)(void *);
    static void *manager, *session;
    static int for_tid, looked;
    if (!looked) {
        looked = 1;
        void *so = dlopen("libandroid.so", RTLD_NOW);
        if (so) {
            *(void **)&manager_of = dlsym(so, "APerformanceHint_getManager");
            *(void **)&open_session = dlsym(so, "APerformanceHint_createSession");
            *(void **)&report = dlsym(so, "APerformanceHint_reportActualWorkDuration");
            *(void **)&close_session = dlsym(so, "APerformanceHint_closeSession");
        }
        if (manager_of && open_session && report && close_session) manager = manager_of();
    }
    if (!draw_tid) return;
    if (draw_tid != for_tid) {
        for_tid = draw_tid;
        int32_t tids[2] = { (int32_t)gettid(), draw_tid };
        setpriority(PRIO_PROCESS, tids[0], -8);
        setpriority(PRIO_PROCESS, tids[1], -8);
        if (session) close_session(session);
        session = manager ? open_session(manager, tids, 2, 12000000) : NULL;   /* aim: 12 ms */
        fprintf(stderr, "[app] performance hints %s\n", session ? "on" : "not available");
    }
    if (session && work_ns > 0) report(session, work_ns);
}

/* argv from GameActivity: 1 game folder, 2 exe name, 3 font folder, 4 log file,
 * 5 "gpu" or "soft", 6 a file that exists while the GPU drawing is on trial: if
 * the app finds it at the next start, the last one never got going; 7 where
 * the checkpoint is kept; 8 the name of the owner's disc, from the build. */
extern volatile int hle_screen_top;
int hle_screen_use_renderer(void);

static char g_trial[1024];
static void poll_hook(void) {
    if (g_trial[0] && pw_stats.frames > 60) unlink(g_trial), g_trial[0] = 0;
    pw_pause_gate();
}

/* "Exit Game": close the activity before the process goes, or Android takes it
 * for a crash and starts it again. */
static void app_ExitProcess(void) {
    fprintf(stderr, "[app] the game exited (%u)\n", A32(0));
    JNIEnv *env = (JNIEnv *)SDL_AndroidGetJNIEnv();
    jobject activity = (jobject)SDL_AndroidGetActivity();
    if (env && activity) {
        jclass c = (*env)->GetObjectClass(env, activity);
        jmethodID finish = (*env)->GetMethodID(env, c, "finishAndRemoveTask", "()V");
        if (finish) (*env)->CallVoidMethod(env, activity, finish);
    }
    SDL_Delay(500);
    fflush(NULL);
    _exit(0);
}
static const win32hle_shim app_shims[] = { { "ExitProcess", app_ExitProcess }, { 0, 0 } };

/* Runs on SDL's thread: the lifted code was measured at about 150 KB of stack,
 * well inside a Java thread's. */
int SDL_main(int argc, char *argv[]) {
    if (argc < 8) return 1;
    const char *dir = argv[1];
    char exe[2048];
    if (freopen(argv[4], "w", stderr)) setvbuf(stderr, NULL, _IONBF, 0);
    if (chdir(dir)) fprintf(stderr, "[app] cannot enter %s\n", dir);
    setenv("HLE_FONTDIR", argv[3], 1);
    setenv("HLE_D3DTHREADS", sysconf(_SC_NPROCESSORS_ONLN) >= 6 ? "4" : "2", 1);

    SDL_SetHint(SDL_HINT_TOUCH_MOUSE_EVENTS, "0");
    SDL_SetHint(SDL_HINT_ACCELEROMETER_AS_JOYSTICK, "0");
    SDL_SetHint(SDL_HINT_ORIENTATIONS, "LandscapeLeft LandscapeRight");

    win32hle_register(app_shims);   /* first registration wins */
    win32hle_register(pw_shims);
    recomp_host_init();
    hle_set_drive('C', dir);
    if (argc > 8) pw_set_disc(argv[8]);
    snprintf(exe, sizeof exe, "%s/%s", dir, argv[2]);
    if (recomp_host_boot_permissive(exe)) { fprintf(stderr, "[app] could not load %s\n", exe); return 1; }
    hle_screen_bars(0);             /* plain black around the picture, under the buttons */
    int gpu = !strcmp(argv[5], "gpu");
    if (gpu) {
        snprintf(g_trial, sizeof g_trial, "%s", argv[6]);
        FILE *f = fopen(g_trial, "w");
        if (f) fclose(f);
        pw_gl_prepare();
    }
    if (hle_screen_open("Pacific Warriors", 1, 0)) { fprintf(stderr, "[app] no screen: %s\n", SDL_GetError()); return 1; }
    pw_no_pointer();
    if (gpu) pw_gpu = !pw_gl_init(3);          /* 1920x1440, four samples */
    if (!pw_gpu) {
        if (gpu && hle_screen_use_renderer()) return 1;
        pw_software_drawing();
    }
    hle_screen_poll_hook = poll_hook;
    pw_work_hook = keep_quick;
    pw_checkpoint_file(argv[7]);
    pw_music.play = music_play, pw_music.stop = music_stop, pw_music.volume = music_volume;
    uint32_t rc = recomp_host_run();
    fprintf(stderr, "[app] game returned %u\n", rc);
    return 0;
}

JNIEXPORT void JNICALL Java_org_pwport_pacificwarriors_Native_setStick(JNIEnv *env, jclass c, jfloat x, jfloat y) {
    (void)env, (void)c;
    pw_set_stick(x, y);
}
JNIEXPORT void JNICALL Java_org_pwport_pacificwarriors_Native_setPaused(JNIEnv *env, jclass c, jboolean on) {
    (void)env, (void)c;
    pw_pause(on ? 1 : 0);
}
JNIEXPORT void JNICALL Java_org_pwport_pacificwarriors_Native_setPictureTop(JNIEnv *env, jclass c, jint y) {
    (void)env, (void)c;
    hle_screen_top = y;
}
JNIEXPORT void JNICALL Java_org_pwport_pacificwarriors_Native_vsync(JNIEnv *env, jclass c, jlong ns) {
    (void)env, (void)c;
    pw_vsync(ns);
}
JNIEXPORT void JNICALL Java_org_pwport_pacificwarriors_Native_musicOver(JNIEnv *env, jclass c) {
    (void)env, (void)c;
    pw_music_over();
}
JNIEXPORT jboolean JNICALL Java_org_pwport_pacificwarriors_Native_flying(JNIEnv *env, jclass c) {
    (void)env, (void)c;
    return pw_flying != 0;
}
JNIEXPORT jstring JNICALL Java_org_pwport_pacificwarriors_Native_perf(JNIEnv *env, jclass c) {
    (void)c;
    char text[400];
    pw_perf_text(text, sizeof text);
    return (*env)->NewStringUTF(env, text);
}
/* {level, score, lives, fresh} of the checkpoint in that file, or null. */
JNIEXPORT jintArray JNICALL Java_org_pwport_pacificwarriors_Native_checkpoint(JNIEnv *env, jclass c, jstring path) {
    (void)c;
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    pw_checkpoint_t cp;
    int found = p && pw_checkpoint_read(p, &cp);
    if (p) (*env)->ReleaseStringUTFChars(env, path, p);
    if (!found) return NULL;
    jint v[4] = { (jint)cp.level, (jint)cp.score, (jint)cp.lives, (jint)cp.fresh };
    jintArray a = (*env)->NewIntArray(env, 4);
    if (a) (*env)->SetIntArrayRegion(env, a, 0, 4, v);
    return a;
}
JNIEXPORT void JNICALL Java_org_pwport_pacificwarriors_Native_loadCheckpoint(JNIEnv *env, jclass c) {
    (void)env, (void)c;
    pw_checkpoint_load();
}
