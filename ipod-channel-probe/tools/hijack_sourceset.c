#include <dlfcn.h>
#include <setjmp.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <unistd.h>
#include <android/log.h>

#define TAG "MmSrcSet"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"

static FILE* rf;
static sigjmp_buf g_jmp;
static volatile sig_atomic_t g_guard;

static void say(const char* fmt, ...) {
    char buf[400];
    va_list ap; va_start(ap, fmt);
    vsnprintf(buf, sizeof(buf), fmt, ap); va_end(ap);
    __android_log_print(ANDROID_LOG_INFO, TAG, "%s", buf);
    if (rf) { fprintf(rf, "%s\n", buf); fflush(rf); }
}
static void segv(int s){ (void)s; if(g_guard){g_guard=0; siglongjmp(g_jmp,1);} }
#define TRY_INT(label, expr) do { if(sigsetjmp(g_jmp,1)==0){ g_guard=1; int _r=(expr); g_guard=0; say("%s -> %d",(label),_r);} else say("%s -> FAULT",(label)); } while(0)

__attribute__((constructor)) void init(void) {
    rf = fopen(RESULT, "w");
    say("srcset loaded pid=%d uid=%d", getpid(), getuid());

    struct sigaction sa; memset(&sa,0,sizeof(sa));
    sa.sa_handler = segv; sigemptyset(&sa.sa_mask); sa.sa_flags=0;
    sigaction(SIGSEGV,&sa,0); sigaction(SIGBUS,&sa,0);

    void* mm = dlopen("libmediamanager.so", RTLD_NOW | RTLD_NOLOAD);
    if (!mm) mm = dlopen("/system/lib/libmediamanager.so", RTLD_NOW);
    say("libmediamanager=%p", mm);
    if (!mm) { say("no libmediamanager"); goto out; }

    typedef void (*createFn)(void* outSp, const void* listenerRef);
    typedef int (*setMediaStatusFn)(void* self, int sourceId, int status);
    typedef int (*getCurSourceFn)(void* self, int display);
    typedef int (*changeSourceOnFn)(void* self, int display, int sourceId);

    createFn create = (createFn) dlsym(mm, "_ZN7android6Source6createERKNS_2spINS_15ISourceListenerEEE");
    setMediaStatusFn setMediaStatus = (setMediaStatusFn) dlsym(mm, "_ZN7android6Source14setMediaStatusEii");
    getCurSourceFn getCurSource = (getCurSourceFn) dlsym(mm, "_ZN7android6Source12getCurSourceEi");
    changeSourceOnFn changeSourceOn = (changeSourceOnFn) dlsym(mm, "_ZN7android6Source14changeSourceOnEii");
    say("create=%p setMediaStatus=%p getCurSource=%p changeSourceOn=%p",
        create, setMediaStatus, getCurSource, changeSourceOn);

    if (!create) { say("no create"); goto out; }

    uint32_t outSp = 0;
    uint32_t nullListener = 0;   /* sp<ISourceListener> = null */
    create(&outSp, &nullListener);
    say("Source* = %08x", outSp);
    if (!outSp) { say("source null"); goto out; }

    if (getCurSource) TRY_INT("getCurSource(1)", getCurSource((void*)outSp, 1));

    /* status: 1=invisible? 2=invalid 3=valid per MediaController */
    if (setMediaStatus) TRY_INT("setMediaStatus(203,3)", setMediaStatus((void*)outSp, 203, 3));
    usleep(300000);
    if (getCurSource) TRY_INT("getCurSource(1) after valid", getCurSource((void*)outSp, 1));

    /* try changeSourceOn */
    if (changeSourceOn) TRY_INT("changeSourceOn(1,203)", changeSourceOn((void*)outSp, 1, 203));
    usleep(300000);
    if (getCurSource) TRY_INT("getCurSource(1) after changeOn", getCurSource((void*)outSp, 1));

    say("srcset done");
out:
    if (rf) { fclose(rf); rf = NULL; }
}
