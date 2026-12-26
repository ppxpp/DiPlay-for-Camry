#include <dlfcn.h>
#include <pthread.h>
#include <setjmp.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <android/log.h>

#define TAG "SmmHijack"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"

static FILE* rf;
static sigjmp_buf g_jmp;
static volatile sig_atomic_t g_guard;

static void say(const char* fmt, ...) {
    char buf[512];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(buf, sizeof(buf), fmt, ap);
    va_end(ap);
    __android_log_print(ANDROID_LOG_INFO, TAG, "%s", buf);
    if (rf) { fprintf(rf, "%s\n", buf); fflush(rf); }
}

static void segv_handler(int sig) {
    (void)sig;
    if (g_guard) { g_guard = 0; siglongjmp(g_jmp, 1); }
}

#define TRY_INT(label, expr) \
    do { \
        if (sigsetjmp(g_jmp, 1) == 0) { \
            g_guard = 1; \
            int _r = (expr); \
            g_guard = 0; \
            say("%s -> %d", (label), _r); \
        } else { \
            say("%s -> FAULT", (label)); \
        } \
    } while (0)

/* Thread context for usb_connect4iPod */
struct SpdCtx {
    void *spd;
    int (*fn)(void*, int, int, const char*, int);
    volatile int done;
    volatile int result;
};

static void* spd_thread(void* arg) {
    struct SpdCtx* ctx = (struct SpdCtx*)arg;
    say("SPD-THREAD: calling usb_connect4iPod...");
    ctx->result = ctx->fn(ctx->spd, 0, 0, "diplay", 1);
    ctx->done = 1;
    say("SPD-THREAD: usb_connect4iPod -> %d", ctx->result);
    return NULL;
}

__attribute__((constructor)) void init(void) {
    rf = fopen(RESULT, "w");
    say("inject23 loaded pid=%d uid=%d", getpid(), getuid());

    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_handler = segv_handler;
    sigemptyset(&sa.sa_mask);
    sa.sa_flags = 0;
    sigaction(SIGSEGV, &sa, NULL);
    sigaction(SIGBUS, &sa, NULL);

    void *h  = dlopen("/system/lib/libSmartPhoneDeviceService.so", RTLD_NOW);
    void *lc = dlopen("/system/lib/libcutils.so", RTLD_NOW);
    if (!h) { say("dlopen spd failed"); goto out; }
    say("libs spd=%p", h);

    /* ---- SMM functions ---- */
    typedef void* (*SelfFn)(void);
    typedef int   (*SmmIsEnFn)(void*, int);
    typedef int   (*SmmGetAuthFn)(void*, int);
    typedef int   (*SmmSetAuthFn)(void*, int, int);
    typedef int   (*SmmNotifyFn)(void*, int, int);
    typedef int   (*SmmSetEnFn)(void*, int, int);
    typedef int   (*PropGetFn)(const char*, char*);

    SelfFn    smmSelf    = (SelfFn)    dlsym(h, "_ZN7android17SmartMediaManager4selfEv");
    SmmIsEnFn smmIsEn    = (SmmIsEnFn)  dlsym(h, "_ZNK7android17SmartMediaManager14isSourceEnableEi");
    SmmGetAuthFn smmGetAuth = (SmmGetAuthFn) dlsym(h, "_ZNK7android17SmartMediaManager12getAuthStateEi");
    SmmSetAuthFn smmSetAuth = (SmmSetAuthFn) dlsym(h, "_ZN7android17SmartMediaManager12setAuthStateEii");
    SmmNotifyFn smmNotify = (SmmNotifyFn) dlsym(h, "_ZN7android17SmartMediaManager23notifyFrontSourceStatusEii");
    SmmSetEnFn smmSetEn   = (SmmSetEnFn)  dlsym(h, "_ZN7android17SmartMediaManager15setSourceEnableEib");
    PropGetFn  propGet    = lc ? (PropGetFn) dlsym(lc, "__system_property_get") : NULL;

    /* ---- SPD functions ---- */
    typedef void* (*SpdSelfFn)(void);
    typedef int   (*Usb4iPodFn)(void*, int, int, const char*, int);
    SpdSelfFn spdSelf = (SpdSelfFn) dlsym(h, "_ZN7android23SmartPhoneDeviceService4selfEv");
    Usb4iPodFn usb4iPod = (Usb4iPodFn) dlsym(h, "_ZN7android23SmartPhoneDeviceService16usb_connect4iPodEiiPKcb");

    say("smmSelf=%p spdSelf=%p usb4iPod=%p", smmSelf, spdSelf, usb4iPod);

    void *smm = smmSelf ? smmSelf() : NULL;
    void *spd = spdSelf ? spdSelf() : NULL;
    say("SMM=%p SPD=%p", smm, spd);

    /* ---- SMM: read initial state ---- */
    if (smm) {
        for (int i = 0; i < 8; i++)
            say("before idx=%d enable=%d auth=%d", i, smmIsEn(smm, i), smmGetAuth(smm, i));
    }

    /* ---- SPD: spawn thread for usb_connect4iPod ---- */
    pthread_t thr;
    struct SpdCtx ctx;
    memset(&ctx, 0, sizeof(ctx));

    if (spd && usb4iPod) {
        ctx.spd = spd;
        ctx.fn = usb4iPod;
        pthread_create(&thr, NULL, spd_thread, &ctx);
        say("SPD thread started");
    } else {
        say("SPD not available, skipping usb_connect4iPod");
    }

    /* ---- SMM: enable+auth+notify in main thread ---- */
    if (smm) {
        TRY_INT("setSourceEnable(2,1)", smmSetEn(smm, 2, 1));
        TRY_INT("setAuthState(2,2)", smmSetAuth(smm, 2, 2));
        TRY_INT("notifyFrontSourceStatus(2,3)", smmNotify(smm, 2, 3));
    }

    /* Wait for SPD thread (timeout 8s) */
    if (spd && usb4iPod) {
        for (int i = 0; i < 80 && !ctx.done; i++) {
            usleep(100000);
        }
        if (ctx.done) {
            say("SPD thread done, result=%d", ctx.result);
        } else {
            say("SPD thread TIMEOUT (still running)");
        }
    }

    /* ---- Final state ---- */
    if (smm) {
        sleep(1);
        for (int i = 0; i < 8; i++)
            say("after idx=%d enable=%d auth=%d", i, smmIsEn(smm, i), smmGetAuth(smm, i));
    }
    if (propGet) {
        char prop[92];
        propGet("sys.pioneer.source.smp", prop);
        say("prop: [%s]", prop);
    }
    say("inject23 done");

out:
    if (rf) { fclose(rf); rf = NULL; }
}
