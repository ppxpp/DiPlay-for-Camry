#include <dlfcn.h>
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

#define TRY_VOID(label, expr) \
    do { \
        if (sigsetjmp(g_jmp, 1) == 0) { \
            g_guard = 1; \
            (expr); \
            g_guard = 0; \
            say("%s -> ok", (label)); \
        } else { \
            say("%s -> FAULT", (label)); \
        } \
    } while (0)

__attribute__((constructor)) void init(void) {
    rf = fopen(RESULT, "w");
    say("loaded pid=%d uid=%d", getpid(), getuid());

    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_handler = segv_handler;
    sigemptyset(&sa.sa_mask);
    sa.sa_flags = 0;
    sigaction(SIGSEGV, &sa, NULL);
    sigaction(SIGBUS, &sa, NULL);

    void *h  = dlopen("/system/lib/libSmartPhoneDeviceService.so", RTLD_NOW);
    void *lu = dlopen("/system/lib/libutils.so", RTLD_NOW);
    void *lc = dlopen("/system/lib/libcutils.so", RTLD_NOW);
    if (!h) { say("dlopen spd failed: %s", dlerror()); if (rf) fclose(rf); return; }
    say("libs spd=%p libutils=%p libcutils=%p", h, lu, lc);

    typedef void* (*SelfFn)(void);
    typedef int   (*SmmIsEnFn)(void*, int);
    typedef int   (*SmmGetAuthFn)(void*, int);
    typedef int   (*SmmSetAuthFn)(void*, int, int);
    typedef int   (*SmmNotifyFn)(void*, int, int);
    typedef int   (*SmmSetEnFn)(void*, int, int);
    typedef int   (*SmmSetBundleFn)(void*, int, void*);
    typedef int   (*SmmChange2SrcFn)(void*, int, int);
    typedef void  (*Str8CtorFn)(void*, const char*);
    typedef void  (*Str8DtorFn)(void*);
    typedef int   (*PropGetFn)(const char*, char*);

    SelfFn          smmSelf      = (SelfFn)          dlsym(h, "_ZN7android17SmartMediaManager4selfEv");
    SmmIsEnFn       smmIsEn      = (SmmIsEnFn)        dlsym(h, "_ZNK7android17SmartMediaManager14isSourceEnableEi");
    SmmGetAuthFn    smmGetAuth   = (SmmGetAuthFn)      dlsym(h, "_ZNK7android17SmartMediaManager12getAuthStateEi");
    SmmSetAuthFn    smmSetAuth   = (SmmSetAuthFn)      dlsym(h, "_ZN7android17SmartMediaManager12setAuthStateEii");
    SmmNotifyFn     smmNotify    = (SmmNotifyFn)       dlsym(h, "_ZN7android17SmartMediaManager23notifyFrontSourceStatusEii");
    SmmSetEnFn      smmSetEn     = (SmmSetEnFn)        dlsym(h, "_ZN7android17SmartMediaManager15setSourceEnableEib");
    SmmSetBundleFn  smmSetBundle = (SmmSetBundleFn)    dlsym(h, "_ZN7android17SmartMediaManager13setBundleNameEiRNS_7String8E");
    SmmChange2SrcFn smmChange2   = (SmmChange2SrcFn)   dlsym(h, "_ZN7android17SmartMediaManager13change2SourceEii");
    Str8CtorFn      str8Ctor     = lu ? (Str8CtorFn)   dlsym(lu, "_ZN7android7String8C1EPKc") : NULL;
    Str8DtorFn      str8Dtor     = lu ? (Str8DtorFn)   dlsym(lu, "_ZN7android7String8D1Ev") : NULL;
    PropGetFn       propGet      = lc ? (PropGetFn)    dlsym(lc, "__system_property_get") : NULL;

    say("smmSelf=%p str8Ctor=%p setBundle=%p change2Source=%p propGet=%p",
        smmSelf, str8Ctor, smmSetBundle, smmChange2, propGet);

    void *smm = smmSelf ? smmSelf() : NULL;
    say("SMM=%p", smm);
    if (!smm) { say("no SMM"); goto out; }

    char prop[92];
    if (propGet) {
        propGet("sys.pioneer.source.smp", prop);
        say("prop before: [%s]", prop);
    }

    for (int i = 0; i < 8; i++)
        say("before idx=%d enable=%d auth=%d", i, smmIsEn(smm, i), smmGetAuth(smm, i));

    /* setBundleName crashes the injected constructor (SIGSEGV intercepted by
     * ptrace before our signal handler runs). Skip it entirely.
     *
     * Source-to-slot mapping: sources 201-208 register as SMM clients.
     * Natural mapping: source 201=slot0, 202=slot1, 203=slot2, 205=slot4, etc.
     * inject13 only touched slot0 (FM) — wrong slot for source 203.
     * inject14: target slot2 (203), also sweep all 8 slots for diagnostics. */

    /* Mark slot 2 (source 203 = ipod1) authorized and front-source valid. */
    TRY_INT("setAuthState(2,2)", smmSetAuth(smm, 2, 2));
    TRY_INT("notifyFrontSourceStatus(2,3)", smmNotify(smm, 2, 3));

    /* Also try slot 0 in case mapping differs */
    TRY_INT("setAuthState(0,2)", smmSetAuth(smm, 0, 2));
    TRY_INT("notifyFrontSourceStatus(0,3)", smmNotify(smm, 0, 3));

    sleep(1);
    for (int i = 0; i < 8; i++)
        say("after idx=%d enable=%d auth=%d", i, smmIsEn(smm, i), smmGetAuth(smm, i));

    say("inject14: slot2+slot0 auth/notify done");

    sleep(2);
    if (propGet) {
        propGet("sys.pioneer.source.smp", prop);
        say("prop after: [%s]", prop);
    }
    for (int i = 0; i < 8; i++)
        say("final idx=%d enable=%d auth=%d", i, smmIsEn(smm, i), smmGetAuth(smm, i));

out:
    say("done");
    if (rf) { fclose(rf); rf = NULL; }
}
