#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <dlfcn.h>
#include <unistd.h>
#include <errno.h>
#include <sys/ptrace.h>
#include <linux/ptrace.h>
#include <sys/wait.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <android/log.h>
#include <stdarg.h>
#include <signal.h>

/* PTRACE_GETREGS/SETREGS may not be in NDK headers. Define if missing. */
#ifndef PTRACE_GETREGS
#define PTRACE_GETREGS 12
#endif
#ifndef PTRACE_SETREGS
#define PTRACE_SETREGS 13
#endif

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "PioneerInject", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "PioneerInject", __VA_ARGS__)

/* File-based trace: logd drops uid=0 logs on Android 7.1 */
static void ftrace(const char* fmt, ...) {
    char buf[256];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(buf, sizeof(buf), fmt, ap);
    va_end(ap);
    FILE* f = fopen("/data/local/tmp/ptrace_trace.txt", "a");
    if (f) { fprintf(f, "%s\n", buf); fclose(f); }
}

/* Configurable target + payload via /data/local/tmp/pioneer_inject.cfg
 * line1 = payload .so path, line2 = target process cmdline pattern. */
static char g_libpath[160] = "/data/local/tmp/libpioneer_smm_inject29.so";
static char g_pattern[96]  = "SMARTPHONEPlayer";

static void load_inject_config(void) {
    FILE* f = fopen("/data/local/tmp/pioneer_inject.cfg", "r");
    if (!f) return;
    char line[200];
    if (fgets(line, sizeof(line), f)) {
        line[strcspn(line, "\r\n")] = 0;
        if (line[0]) { strncpy(g_libpath, line, sizeof(g_libpath)-1); g_libpath[sizeof(g_libpath)-1]=0; }
    }
    if (fgets(line, sizeof(line), f)) {
        line[strcspn(line, "\r\n")] = 0;
        if (line[0]) { strncpy(g_pattern, line, sizeof(g_pattern)-1); g_pattern[sizeof(g_pattern)-1]=0; }
    }
    fclose(f);
}

/* ================================================================
 * Approach 1: Direct call from current process.
 * May work if SmartMediaManager's singleton is shared or proxied.
 * ================================================================ */
static int direct_enable_ipod(void) {
    void* lib = dlopen("libSmartPhoneDeviceService.so", RTLD_NOW);
    if (!lib) {
        lib = dlopen("/system/lib/libSmartPhoneDeviceService.so", RTLD_NOW);
        if (!lib) {
            LOGE("direct: cannot dlopen libSmartPhoneDeviceService.so: %s", dlerror());
            return -1;
        }
    }

    typedef void* (*SelfFn)(void);
    typedef int (*EnableFn)(void*, int, int);
    typedef int (*AuthFn)(void*, int, int);
    typedef int (*NotifyFn)(void*, int, int);

    SelfFn self = (SelfFn) dlsym(lib, "_ZN7android17SmartMediaManager4selfEv");
    EnableFn enable = (EnableFn) dlsym(lib, "_ZN7android17SmartMediaManager15setSourceEnableEib");
    AuthFn auth = (AuthFn) dlsym(lib, "_ZN7android17SmartMediaManager12setAuthStateEii");
    NotifyFn notify = (NotifyFn) dlsym(lib, "_ZN7android17SmartMediaManager23notifyFrontSourceStatusEii");

    LOGI("direct: self=%p enable=%p auth=%p notify=%p", self, enable, auth, notify);

    if (!self || !enable) { LOGE("direct: functions not found"); return -2; }

    // Try calling init() first to initialize the singleton
    typedef int (*InitFn)(void*);
    InitFn init_fn = (InitFn) dlsym(lib, "_ZN7android17SmartMediaManager4initEv");
    if (init_fn) {
        LOGI("direct: calling SmartMediaManager::init()");
        // init() might need a valid 'this' pointer. Try with NULL first.
        // If that fails, try calling self() first then init() on the result.
    }

    void* smm = self();
    LOGI("direct: SmartMediaManager::self() = %p", smm);
    
    // If self() returns NULL, try calling init as a static method
    if (!smm && init_fn) {
        LOGI("direct: self() is NULL, trying init() without instance");
        // Some singletons have init() as a static-like method
        // Try calling it as: init(nullptr) or init(&smm)
        void* null_smm = NULL;
        init_fn(&null_smm);
        smm = self();
        LOGI("direct: after init(), self() = %p", smm);
    }
    
    if (!smm) { LOGE("direct: singleton is NULL"); return -3; }

    int r = enable(smm, 0, 1);
    LOGI("direct: setSourceEnable(ipod=0, true) = %d", r);

    if (auth) { r = auth(smm, 0, 1); LOGI("direct: setAuthState(usb1=0, COMPLETE=1) = %d", r); }
    if (notify) { r = notify(smm, 0, 3); LOGI("direct: notifyFrontSourceStatus(ipod=0, 3) = %d", r); }

    return r;
}

/* ================================================================
 * Approach 2: Ptrace injection into the SmartMediaManager host process.
 * Finds the process, injects a minimal shellcode that calls the
 * SmartMediaManager functions directly.
 * ================================================================ */

struct arm_regs {
    uint32_t r[13];
    uint32_t sp, lr, pc, cpsr;
};

static int find_pid_by_cmdline(const char* pattern) {
    char path[256], buf[256];
    for (int i = 1; i < 32768; i++) {
        snprintf(path, sizeof(path), "/proc/%d/cmdline", i);
        FILE* f = fopen(path, "r");
        if (!f) continue;
        size_t n = fread(buf, 1, sizeof(buf)-1, f);
        fclose(f);
        if (n > 0) { buf[n] = 0; if (strstr(buf, pattern)) return i; }
    }
    return -1;
}

static uint32_t get_lib_base(int pid, const char* libname) {
    char maps[64], line[256];
    snprintf(maps, sizeof(maps), "/proc/%d/maps", pid);
    FILE* f = fopen(maps, "r");
    if (!f) return 0;
    uint32_t base = 0;
    while (fgets(line, sizeof(line), f)) {
        if (strstr(line, libname)) {
            sscanf(line, "%x", &base);
            /* Take the first mapping (usually .text) */
            fclose(f);
            return base;
        }
    }
    fclose(f);
    return 0;
}

/* Find the mapped file that contains addr in pid, copying its path out. */
static int module_for_addr(int pid, uint32_t addr, char* path, size_t path_len) {
    char maps[64], line[512];
    snprintf(maps, sizeof(maps), "/proc/%d/maps", pid);
    FILE* f = fopen(maps, "r");
    if (!f) return -1;
    int found = -1;
    while (fgets(line, sizeof(line), f)) {
        unsigned long start = 0, end = 0;
        char p[256];
        p[0] = 0;
        if (sscanf(line, "%lx-%lx %*s %*s %*s %*s %255s", &start, &end, p) >= 3) {
            if (addr >= (uint32_t)start && addr < (uint32_t)end && p[0] == '/') {
                snprintf(path, path_len, "%s", p);
                found = 0;
                break;
            }
        }
    }
    fclose(f);
    return found;
}

/* First mapping start of the given file path, used as its load bias. */
static uint32_t module_base(int pid, const char* path) {
    char maps[64], line[512];
    snprintf(maps, sizeof(maps), "/proc/%d/maps", pid);
    FILE* f = fopen(maps, "r");
    if (!f) return 0;
    uint32_t base = 0;
    while (fgets(line, sizeof(line), f)) {
        unsigned long start = 0;
        char p[256];
        p[0] = 0;
        if (sscanf(line, "%lx-%*x %*s %*s %*s %*s %255s", &start, p) >= 2) {
            if (strcmp(p, path) == 0) { base = (uint32_t)start; break; }
        }
    }
    fclose(f);
    return base;
}

static int ptrace_inject(int target_pid) {
    ftrace("ptrace_inject: start pid=%d uid=%d", target_pid, (int)getuid());
    LOGI("ptrace: attaching to pid=%d", target_pid);

    if (ptrace(PTRACE_ATTACH, target_pid, 0, 0) == -1) {
        LOGE("ptrace: ATTACH failed: %s", strerror(errno));
        ftrace("ptrace: ATTACH failed errno=%d", errno);
        return -1;
    }

    int status;
    if (waitpid(target_pid, &status, 0) == -1) {
        LOGE("ptrace: waitpid failed");
        ptrace(PTRACE_DETACH, target_pid, 0, 0);
        return -1;
    }

    LOGI("ptrace: attached, status=0x%x", status);

    /* Save registers */
    struct arm_regs saved, regs;
    if (ptrace(PTRACE_GETREGS, target_pid, 0, &saved) == -1) {
        LOGE("ptrace: GETREGS failed");
        ptrace(PTRACE_DETACH, target_pid, 0, 0);
        return -1;
    }
    memcpy(&regs, &saved, sizeof(regs));

    /* Find dlopen in libdl.so of the target process */
    /* Get our dlopen offset first */
    void* our_dlopen = dlsym(RTLD_DEFAULT, "dlopen");
    ftrace("ptrace: our_dlopen=%p", our_dlopen);
    if (!our_dlopen) { LOGE("ptrace: cannot find dlopen"); goto detach; }

    /* Always resolve the module that actually contains dlopen first.  On this
     * bionic dlopen is a 4-byte stub in libdl.so that branches into linker, so
     * dladdr/dlsym may resolve to linker; subtracting libdl base would produce a
     * bogus offset (observed 0x2c51 whereas the real stub is 0x8a5). */
    uint32_t our_libdl_base = 0, target_libdl_base = 0;
    {
        char modpath[256];
        modpath[0]=0;
        int mr = module_for_addr(getpid(), (uint32_t)(uintptr_t)our_dlopen, modpath, sizeof(modpath));
        ftrace("ptrace: module_for_addr=%d path=%s", mr, modpath);
        if (mr == 0) {   /* module_for_addr contract: 0 == success */
            our_libdl_base = module_base(getpid(), modpath);
            target_libdl_base = module_base(target_pid, modpath);
            ftrace("ptrace: bases our=%x target=%x", our_libdl_base, target_libdl_base);
        }
    }
    if (!our_libdl_base || !target_libdl_base) {
        our_libdl_base = get_lib_base(getpid(), "libdl.so");
        target_libdl_base = get_lib_base(target_pid, "libdl.so");
        ftrace("ptrace: fallback libdl our=%x target=%x", our_libdl_base, target_libdl_base);
    }
    if (!our_libdl_base || !target_libdl_base) {
        LOGE("ptrace: cannot find dlopen module base (our=%x target=%x)", our_libdl_base, target_libdl_base);
        goto detach;
    }

    uint32_t dlopen_offset = (uint32_t)(uintptr_t)our_dlopen - our_libdl_base;
    uint32_t target_dlopen = target_libdl_base + dlopen_offset;
    /* Thumb symbol addresses have bit 0 set. Strip it for pc; set CPSR T-bit. */
    int is_thumb = (target_dlopen & 1);
    uint32_t target_dlopen_pc = target_dlopen & ~1u;
    ftrace("ptrace: dlopen in target = 0x%x (base=0x%x offset=0x%x thumb=%d)",
           target_dlopen, target_libdl_base, dlopen_offset, is_thumb);
    LOGI("ptrace: dlopen in target = 0x%x (base=0x%x offset=0x%x thumb=%d)",
         target_dlopen, target_libdl_base, dlopen_offset, is_thumb);

    /* Write the library path string below the target's current stack top and
     * move sp under it, so dlopen's own frame cannot clobber the string. */
    load_inject_config();
    const char* libpath = g_libpath;
    size_t path_len = strlen(libpath) + 1;
    uint32_t str_addr = (regs.sp - 0x1000) & ~3u;

    for (size_t i = 0; i < path_len; i += 4) {
        uint32_t word = 0;
        memcpy(&word, libpath + i, (i + 4 <= path_len) ? 4 : (path_len - i));
        if (ptrace(PTRACE_POKEDATA, target_pid, (void*)(uintptr_t)(str_addr + i), (void*)(uintptr_t)word) == -1) {
            LOGE("ptrace: POKEDATA failed at offset %zu: %s", i, strerror(errno));
            goto detach;
        }
    }
    LOGI("ptrace: wrote lib path to 0x%x (orig sp=0x%x)", str_addr, regs.sp);

    /* Set up call: dlopen(libpath, RTLD_NOW)
     * ARM calling convention: r0=arg1, r1=arg2, lr=return_addr, pc=func
     */
    regs.r[0] = str_addr;
    regs.r[1] = 2;        /* RTLD_NOW */
    regs.lr = 0;          /* return to 0 -> SIGSEGV which we catch */
    regs.pc = target_dlopen_pc;
    regs.sp = str_addr - 0x800;   /* give dlopen/linker ample frame; 64 was clobbered */
    /* Set or clear CPSR Thumb bit (bit 5) to match the function's ISA */
    if (is_thumb)
        regs.cpsr |= (1u << 5);
    else
        regs.cpsr &= ~(1u << 5);
    ftrace("ptrace: calling dlopen at pc=0x%x cpsr=0x%x r0=0x%x sp=0x%x",
           regs.pc, regs.cpsr, regs.r[0], regs.sp);

    /* Pre-create result file as uid=0 with 0666 so the payload (vendor_smartphone)
     * can open/write it even though /data/local/tmp is 771 (no create for others). */
    {
        int rfd = open("/data/local/tmp/smm_hijack_result.txt",
                       O_CREAT | O_TRUNC | O_WRONLY, 0666);
        if (rfd >= 0) {
            /* chmod explicitly: umask may have stripped write bits */
            fchmod(rfd, 0666);
            close(rfd);
        }
    }

    if (ptrace(PTRACE_SETREGS, target_pid, 0, &regs) == -1) {
        LOGE("ptrace: SETREGS failed");
        goto detach;
    }

    /* Execute dlopen */
    if (ptrace(PTRACE_CONT, target_pid, 0, 0) == -1) {
        LOGE("ptrace: CONT failed");
        goto detach;
    }

    /* Wait for SIGSEGV from returning to 0 */
    if (waitpid(target_pid, &status, 0) == -1) {
        LOGE("ptrace: waitpid after cont failed");
        goto detach;
    }

    LOGI("ptrace: dlopen returned, status=0x%x stopped=%d sig=%d",
         status, WIFSTOPPED(status), WIFSTOPPED(status) ? WSTOPSIG(status) : 0);
    ftrace("ptrace: dlopen returned status=0x%x stopped=%d sig=%d",
           status, WIFSTOPPED(status), WIFSTOPPED(status) ? WSTOPSIG(status) : 0);

    {
        struct arm_regs after;
        if (ptrace(PTRACE_GETREGS, target_pid, 0, &after) == 0) {
            LOGI("ptrace: after-call r0(lib)=0x%x pc=0x%x lr=0x%x",
                 after.r[0], after.pc, after.lr);
            ftrace("ptrace: after-call r0(lib)=0x%x pc=0x%x lr=0x%x cpsr=0x%x",
                   after.r[0], after.pc, after.lr, after.cpsr);
        }
    }

    ptrace(PTRACE_SETREGS, target_pid, 0, &saved);
    ptrace(PTRACE_DETACH, target_pid, 0, 0);
    ftrace("ptrace: detached after injection, returning 1");
    LOGI("ptrace: detached after injection");
    return 1;

detach:
    ptrace(PTRACE_DETACH, target_pid, 0, 0);
    ftrace("ptrace: detached (failure)");
    LOGI("ptrace: detached (failure)");
    return -1;
}

/* ================================================================
 * JNI entry points
 * ================================================================ */

JNIEXPORT jint JNICALL
Java_com_shilapi_xcertplay_pioneer_SmmInjectNative_nativeInjectIpod(JNIEnv* env, jclass clazz) {
    (void)env; (void)clazz;
    /* Clear trace file from previous run */
    remove("/data/local/tmp/ptrace_trace.txt");
    ftrace("nativeInjectIpod: start pid=%d uid=%d", getpid(), (int)getuid());
    LOGI("JNI: nativeInjectIpod called (pid=%d uid=%d)", getpid(), getuid());

    /* Direct dlopen only creates an isolated instance inside this process.
     * The real singleton lives in SMARTPHONEPlayer, so always inject there. */
    int r = direct_enable_ipod();
    LOGI("JNI: direct_enable_ipod = %d (local isolated instance, ignored)", r);

    {
        load_inject_config();
        int pid = find_pid_by_cmdline(g_pattern);
        if (pid <= 0) pid = find_pid_by_cmdline("SMARTPHONEPlayer");
        if (pid <= 0) pid = find_pid_by_cmdline("mediamanager");
        if (pid > 0 && strcmp(g_libpath, "__KILL__") == 0) {
            LOGE("JNI: KILL mode, killing pid=%d", pid);
            kill(pid, SIGKILL);
            return 0;
        }

        if (pid > 0) {
            LOGI("JNI: found target pid=%d, trying ptrace injection", pid);
            r = ptrace_inject(pid);
        } else {
            LOGE("JNI: cannot find target process for ptrace injection");
            r = -2;
        }
    }

    return r;
}

/* Initialize - just log that the library is loaded */
__attribute__((constructor))
static void init(void) {
    LOGI("pioneer_inject loaded in pid=%d uid=%d", getpid(), getuid());
}
