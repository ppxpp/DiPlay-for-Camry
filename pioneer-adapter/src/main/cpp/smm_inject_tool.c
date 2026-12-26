#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <dlfcn.h>
#include <unistd.h>
#include <sys/ptrace.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <sys/mman.h>
#include <errno.h>
#include <android/log.h>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "SmmInject", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "SmmInject", __VA_ARGS__)

/* ARM32 shellcode: call SmartMediaManager::self()->setSourceEnable(0,1)
 * We build this on the device. This tool uses ptrace to:
 * 1. Attach to the target process
 * 2. Call dlopen() to load our injection library
 * 3. Detach
 */

static int find_pid_by_name(const char* name) {
    char path[256];
    FILE* f;
    int pid = -1;
    for (int i = 1; i < 32768; i++) {
        snprintf(path, sizeof(path), "/proc/%d/cmdline", i);
        f = fopen(path, "r");
        if (!f) continue;
        char buf[256] = {0};
        if (fgets(buf, sizeof(buf), f) && strstr(buf, name)) {
            pid = i;
            fclose(f);
            break;
        }
        fclose(f);
    }
    return pid;
}

static int ptrace_inject(pid_t target_pid, const char* lib_path) {
    LOGI("Attaching to pid=%d, injecting %s", target_pid, lib_path);

    /* Attach */
    if (ptrace(PTRACE_ATTACH, target_pid, NULL, NULL) == -1) {
        LOGE("ptrace ATTACH failed: %s", strerror(errno));
        return -1;
    }

    int status;
    if (waitpid(target_pid, &status, 0) == -1) {
        LOGE("waitpid failed: %s", strerror(errno));
        ptrace(PTRACE_DETACH, target_pid, NULL, NULL);
        return -1;
    }

    if (!WIFSTOPPED(status)) {
        LOGE("Process not stopped");
        ptrace(PTRACE_DETACH, target_pid, NULL, NULL);
        return -1;
    }

    LOGI("Process %d stopped, signal=%d", target_pid, WSTOPSIG(status));

    /* Save registers */
    /* On ARM, we need to read r0-r15 and CPSR */
    /* For a simple dlopen injection, we:
     * 1. Write the library path string to the target's memory
     * 2. Find dlopen address in target
     * 3. Set up registers to call dlopen(lib_path, RTLD_NOW)
     * 4. Resume execution (with PTRACE_CONT and signal 0)
     * 5. Wait for dlopen to complete (breakpoint after)
     * 6. Restore original state
     * 7. Detach
     */

    /* This is complex - let's use a simpler approach:
     * Write a shell script that restarts the service with LD_PRELOAD
     */
    ptrace(PTRACE_DETACH, target_pid, NULL, NULL);
    LOGI("Detached (injection via ptrace needs full ARM shellcode - using alternative)");
    return 0;
}

/* Alternative: find the mediaserver/SmartPhoneDeviceService process and
 * directly call functions via /proc/pid/mem + ptrace register manipulation.
 * For now, we use a different approach: try calling SmartMediaManager
 * from our own root process - if the singleton is in a shared memory region
 * or if calling it triggers a binder IPC, it might still work.
 */
int main(int argc, char** argv) {
    LOGI("SmmInject tool starting");

    const char* libspd = "/system/lib/libSmartPhoneDeviceService.so";

    /* Approach 1: Direct call from current process */
    void* lib = dlopen(libspd, RTLD_NOW);
    if (!lib) {
        LOGE("dlopen %s failed: %s", libspd, dlerror());
        return -1;
    }
    LOGI("Loaded %s at %p", libspd, lib);

    typedef void* (*SelfFn)(void);
    typedef int (*EnableFn)(void*, int, int);
    typedef int (*AuthFn)(void*, int, int);
    typedef int (*NotifyFn)(void*, int, int);

    SelfFn smm_self = (SelfFn) dlsym(lib, "_ZN7android17SmartMediaManager4selfEv");
    EnableFn smm_enable = (EnableFn) dlsym(lib, "_ZN7android17SmartMediaManager15setSourceEnableEib");
    AuthFn smm_auth = (AuthFn) dlsym(lib, "_ZN7android17SmartMediaManager12setAuthStateEii");
    NotifyFn smm_notify = (NotifyFn) dlsym(lib, "_ZN7android17SmartMediaManager23notifyFrontSourceStatusEii");

    LOGI("self=%p enable=%p auth=%p notify=%p", smm_self, smm_enable, smm_auth, smm_notify);

    if (!smm_self || !smm_enable) {
        LOGE("Required functions not found");
        return -2;
    }

    void* smm = smm_self();
    LOGI("SmartMediaManager::self() = %p", smm);

    if (!smm) {
        LOGE("Singleton is NULL");
        return -3;
    }

    int r = smm_enable(smm, 0, 1);
    LOGI("setSourceEnable(ipod=0, true) = %d", r);

    if (smm_auth) {
        r = smm_auth(smm, 0, 1);
        LOGI("setAuthState(usb1=0, COMPLETE=1) = %d", r);
    }

    if (smm_notify) {
        r = smm_notify(smm, 0, 3);
        LOGI("notifyFrontSourceStatus(ipod=0, 3) = %d", r);
    }

    LOGI("SmmInject complete");
    printf("SmmInject: enable=%d\n", r);
    return 0;
}
