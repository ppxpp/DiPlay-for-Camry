#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <dlfcn.h>
#include <unistd.h>
#include <errno.h>
#include <sys/ptrace.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <sys/mman.h>
#include <android/log.h>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "SmmPtrace", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "SmmPtrace", __VA_ARGS__)

/*
 * Ptrace-based .so injector for ARM32 Android.
 *
 * Usage: smm_ptrace_inject <target_pid> <library_path>
 *
 * Injects the given shared library into the target process by:
 * 1. Attaching with PTRACE_ATTACH
 * 2. Saving registers
 * 3. Finding dlopen() in the target's address space
 * 4. Writing the library path to target's stack
 * 5. Calling dlopen(libpath, RTLD_NOW) via register manipulation
 * 6. The library's constructor runs automatically
 * 7. Restoring original state
 * 8. Detaching
 */

/* ARM register indices for PTRACE_GETREGS/PTRACE_SETREGS */
struct arm_regs {
    uint32_t r[13];  /* r0-r12 */
    uint32_t sp;
    uint32_t lr;
    uint32_t pc;
    uint32_t cpsr;
};

/* Find a process by name, return PID or -1 */
static int find_pid(const char* name) {
    char path[256], buf[256];
    for (int i = 1; i < 32768; i++) {
        snprintf(path, sizeof(path), "/proc/%d/cmdline", i);
        FILE* f = fopen(path, "r");
        if (!f) continue;
        size_t n = fread(buf, 1, sizeof(buf)-1, f);
        fclose(f);
        if (n > 0) {
            buf[n] = 0;
            if (strstr(buf, name)) return i;
        }
    }
    return -1;
}

/* Find function address in a loaded library of the target process.
 * Read /proc/<pid>/maps to find the library base, then add offset.
 */
static uint32_t find_func_in_target(int pid, const char* libname, const char* funcname) {
    /* First, find the function in OUR process to get the offset */
    void* our_lib = dlopen(libname, RTLD_NOW | RTLD_NOLOAD);
    if (!our_lib) our_lib = dlopen(libname, RTLD_NOW);
    if (!our_lib) { LOGE("Cannot dlopen %s locally", libname); return 0; }

    void* our_func = dlsym(our_lib, funcname);
    if (!our_func) { LOGE("Cannot dlsym %s in %s", funcname, libname); return 0; }

    /* Get the base address of the library in our process */
    uint32_t our_base = 0;
    char maps_path[64];
    snprintf(maps_path, sizeof(maps_path), "/proc/%d/maps", getpid());
    FILE* f = fopen(maps_path, "r");
    if (f) {
        char line[256];
        while (fgets(line, sizeof(line), f)) {
            if (strstr(line, libname)) {
                sscanf(line, "%x", &our_base);
                break;
            }
        }
        fclose(f);
    }

    uint32_t offset = (uint32_t)our_func - our_base;
    LOGI("Our lib %s base=0x%x func=%p offset=0x%x", libname, our_base, our_func, offset);

    /* Now find the base of the same library in the target process */
    snprintf(maps_path, sizeof(maps_path), "/proc/%d/maps", pid);
    f = fopen(maps_path, "r");
    if (!f) { LOGE("Cannot open %s", maps_path); return 0; }

    uint32_t target_base = 0;
    char line[256];
    while (fgets(line, sizeof(line), f)) {
        if (strstr(line, libname) && strstr(line, "r-xp")) {  /* executable mapping */
            sscanf(line, "%x", &target_base);
            break;
        }
    }
    fclose(f);

    if (!target_base) { LOGE("Cannot find %s in target process", libname); return 0; }

    uint32_t target_addr = target_base + offset;
    LOGI("Target %s base=0x%x func=%s addr=0x%x", libname, target_base, funcname, target_addr);
    return target_addr;
}

/* Simple injection: use ptrace to call dlopen in target */
static int inject_library(int pid, const char* libpath) {
    LOGI("Injecting %s into pid=%d", libpath, pid);

    /* Attach */
    if (ptrace(PTRACE_ATTACH, pid, 0, 0) == -1) {
        LOGE("PTRACE_ATTACH failed: %s", strerror(errno));
        return -1;
    }

    int status;
    if (waitpid(pid, &status, 0) == -1) {
        LOGE("waitpid failed");
        ptrace(PTRACE_DETACH, pid, 0, 0);
        return -1;
    }

    LOGI("Attached to pid=%d, status=0x%x", pid, status);

    /* Find dlopen in target */
    uint32_t dlopen_addr = find_func_in_target(pid, "libdl.so", "dlopen");
    if (!dlopen_addr) {
        LOGE("Cannot find dlopen in target");
        ptrace(PTRACE_DETACH, pid, 0, 0);
        return -1;
    }

    /* Allocate memory in target for the library path string */
    /* On ARM, we need to write to the target's stack */
    /* Simple approach: use the target's stack directly */
    
    /* Read current registers */
    struct arm_regs regs, saved_regs;
    if (ptrace(PTRACE_GETREGS, pid, 0, &regs) == -1) {
        LOGE("PTRACE_GETREGS failed");
        ptrace(PTRACE_DETACH, pid, 0, 0);
        return -1;
    }
    memcpy(&saved_regs, &regs, sizeof(regs));

    /* Write the library path string to the target's stack */
    uint32_t str_addr = regs.sp - 256;  /* Use 256 bytes below SP */
    str_addr &= ~3;  /* Align */
    
    size_t path_len = strlen(libpath) + 1;
    for (size_t i = 0; i < path_len; i += 4) {
        uint32_t word = 0;
        memcpy(&word, libpath + i, (i + 4 <= path_len) ? 4 : (path_len - i));
        if (ptrace(PTRACE_POKEDATA, pid, (void*)(str_addr + i), (void*)word) == -1) {
            LOGE("PTRACE_POKEDATA failed at offset %zu", i);
            ptrace(PTRACE_DETACH, pid, 0, 0);
            return -1;
        }
    }

    /* Set up ARM calling convention: dlopen(path, RTLD_NOW)
     * r0 = str_addr (path)
     * r1 = 2 (RTLD_NOW)
     * lr = 0 (return will cause SIGSEGV which we catch)
     * pc = dlopen_addr
     */
    regs.r[0] = str_addr;
    regs.r[1] = 2;  /* RTLD_NOW */
    regs.lr = 0;    /* Return to 0 causes fault */
    regs.pc = dlopen_addr;
    /* Thumb mode: set bit 0 */
    if (dlopen_addr & 1) regs.pc = dlopen_addr;
    else regs.pc = dlopen_addr;  /* ARM mode */

    if (ptrace(PTRACE_SETREGS, pid, 0, &regs) == -1) {
        LOGE("PTRACE_SETREGS failed");
        ptrace(PTRACE_DETACH, pid, 0, 0);
        return -1;
    }

    /* Continue the target. dlopen will execute and the .so constructor runs */
    if (ptrace(PTRACE_CONT, pid, 0, 0) == -1) {
        LOGE("PTRACE_CONT failed");
        ptrace(PTRACE_DETACH, pid, 0, 0);
        return -1;
    }

    /* Wait for the SIGSEGV (or other signal) when dlopen returns to 0 */
    if (waitpid(pid, &status, 0) == -1) {
        LOGE("waitpid after cont failed");
        ptrace(PTRACE_DETACH, pid, 0, 0);
        return -1;
    }

    LOGI("dlopen returned, status=0x%x (WIFSTOPPED=%d WSTOPSIG=%d)", 
         status, WIFSTOPPED(status), WIFSTOPPED(status) ? WSTOPSIG(status) : 0);

    /* Restore registers */
    ptrace(PTRACE_SETREGS, pid, 0, &saved_regs);

    /* Detach */
    ptrace(PTRACE_DETACH, pid, 0, 0);

    LOGI("Injection complete");
    return 0;
}

int main(int argc, char** argv) {
    LOGI("SmmPtraceInject starting");

    const char* libpath = "/data/local/tmp/libpioneer_smm_inject.so";
    int pid = -1;

    if (argc >= 2) {
        pid = atoi(argv[1]);
    }
    if (pid <= 0) {
        /* Try to find the mediaserver or SmartPhoneDeviceService process */
        pid = find_pid("mediaserver");
        if (pid <= 0) pid = find_pid("SmartPhone");
        if (pid <= 0) pid = find_pid("system_server");
    }
    if (argc >= 3) {
        libpath = argv[2];
    }

    if (pid <= 0) {
        LOGE("Cannot find target process");
        printf("ERROR: no target pid\n");
        return 1;
    }

    LOGI("Target pid=%d, lib=%s", pid, libpath);
    printf("Target: pid=%d lib=%s\n", pid, libpath);

    int r = inject_library(pid, libpath);
    printf("Result: %d\n", r);
    return r;
}
