#include <dlfcn.h>
#include <setjmp.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <android/log.h>

#define TAG "MmHijack"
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

__attribute__((constructor)) void init(void) {
    rf = fopen(RESULT, "w");
    say("MM-HIJACK loaded pid=%d uid=%d", getpid(), getuid());

    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_handler = segv_handler;
    sigemptyset(&sa.sa_mask);
    sa.sa_flags = 0;
    sigaction(SIGSEGV, &sa, NULL);
    sigaction(SIGBUS, &sa, NULL);

    /* Open libmediamanager.so */
    void *mm = dlopen("/system/lib/libmediamanager.so", RTLD_NOW);
    void *lb = dlopen("/system/lib/libbinder.so", RTLD_NOW);
    say("libmediamanager=%p libbinder=%p", mm, lb);

    if (mm) {
        /* Try to resolve getSourceStatus and change2Source */
        typedef int (*GetSourceStatusFn)(void*, int);
        typedef int (*Change2SourceFn)(void*, int, int);
        
        GetSourceStatusFn getSourceStatus = (GetSourceStatusFn) dlsym(mm, "_ZN7android12MediaManager15getSourceStatusEi");
        Change2SourceFn change2Source = (Change2SourceFn) dlsym(mm, "_ZN7android12MediaManager13change2SourceEii");
        
        say("getSourceStatus=%p change2Source=%p", getSourceStatus, change2Source);
        
        /* These need a MediaManager* (this pointer). Let's try to find it.
         * Search for known singletons or global objects. */
        
        /* Try defaultServiceManager to find the MediaManager binder service */
        if (lb) {
            typedef void* (*DefSvcMgrFn)(void);
            DefSvcMgrFn defSvcMgr = (DefSvcMgrFn) dlsym(lb, "_ZN7android21defaultServiceManagerEv");
            say("defaultServiceManager=%p", defSvcMgr);
        }
        
        /* Look for global/static objects */
        void* sLock = dlsym(mm, "_ZN7android12MediaManager5sLockE");
        say("MediaManager::sLock=%p", sLock);
    }

    /* Dump /proc/self/maps for relevant libs */
    say("--maps--");
    FILE* maps = fopen("/proc/self/maps", "r");
    if (maps) {
        char line[256];
        while (fgets(line, sizeof(line), maps)) {
            if (strstr(line, "libmediamanager") || strstr(line, "libsourceOperation") ||
                strstr(line, "libbinder") || strstr(line, "libutils")) {
                line[strcspn(line, "\n")] = 0;
                say("%s", line);
            }
        }
        fclose(maps);
    }

    say("MM-HIJACK done");
    if (rf) { fclose(rf); rf = NULL; }
}
