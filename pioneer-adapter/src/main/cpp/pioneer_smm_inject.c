#include <dlfcn.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#define LOG_TAG "SmmInject"
#include <android/log.h>
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

/* Function pointer types for SmartMediaManager methods */
typedef void* (*SmmSelfFn)(void);
typedef int   (*SmmSetSourceEnableFn)(void*, int, int);
typedef int   (*SmmSetAuthStateFn)(void*, int, int);
typedef int   (*SmmNotifyFrontSourceStatusFn)(void*, int, int);
typedef int   (*SmmNotifyRearSourceStatusFn)(void*, int, int, int);
typedef int   (*SmmSetConnectTypeFn)(void*, int);
typedef int   (*SmmSetPlayStatusFn)(void*, int, int);

/* Source::create and friends */
typedef void  (*SourceCreateFn)(uint32_t* sret, const void* listenerSp);
typedef int   (*SourceRegisterSourceFn)(void* self, const void* item);
typedef int   (*SourceSetMediaStatusFn)(void* self, int sourceId, int status);
typedef int   (*SourceChangeSourceOnFn)(void* self, int displayId, int sourceId);

static void* find_func(void* lib, const char* name) {
    void* f = dlsym(lib, name);
    if (!f) {
        LOGE("dlsym(%s) failed: %s", name, dlerror());
    }
    return f;
}

/* Called when this library is loaded via dlopen in the target process */
__attribute__((constructor))
static void inject_init(void) {
    LOGI("SmmInject loaded in pid=%d", getpid());

    /* Load libSmartPhoneDeviceService.so (already loaded in the target process) */
    void* lib = dlopen("libSmartPhoneDeviceService.so", RTLD_NOW | RTLD_NOLOAD);
    if (!lib) {
        lib = dlopen("libSmartPhoneDeviceService.so", RTLD_NOW);
        if (!lib) {
            LOGE("dlopen libSmartPhoneDeviceService.so failed: %s", dlerror());
            return;
        }
    }
    LOGI("libSmartPhoneDeviceService.so loaded at %p", lib);

    /* Resolve SmartMediaManager functions */
    SmmSelfFn smm_self = (SmmSelfFn) find_func(lib,
        "_ZN7android17SmartMediaManager4selfEv");
    SmmSetSourceEnableFn smm_enable = (SmmSetSourceEnableFn) find_func(lib,
        "_ZN7android17SmartMediaManager15setSourceEnableEib");
    SmmSetAuthStateFn smm_auth = (SmmSetAuthStateFn) find_func(lib,
        "_ZN7android17SmartMediaManager12setAuthStateEii");
    SmmNotifyFrontSourceStatusFn smm_notify = (SmmNotifyFrontSourceStatusFn) find_func(lib,
        "_ZN7android17SmartMediaManager23notifyFrontSourceStatusEii");

    if (!smm_self || !smm_enable) {
        LOGE("Critical SMM functions not found");
        return;
    }

    /* Get the singleton */
    void* smm = smm_self();
    LOGI("SmartMediaManager::self() = %p", smm);
    if (!smm) {
        LOGE("SmartMediaManager::self() returned NULL");
        return;
    }

    /* Enable iPod source (sourceId=0 in SMM namespace) */
    int r = smm_enable(smm, 0, 1);
    LOGI("setSourceEnable(ipod=0, enable=1) = %d", r);

    /* Set auth state: DEVICE_USB_1=0, AUTH_STATE_COMPLETE=1 */
    if (smm_auth) {
        r = smm_auth(smm, 0, 1);
        LOGI("setAuthState(device=0, state=COMPLETE=1) = %d", r);
    }

    /* Notify front source status: SOURCE_IPOD=0, VALID=3? Actually SMM has its own enum */
    if (smm_notify) {
        r = smm_notify(smm, 0, 3);
        LOGI("notifyFrontSourceStatus(source=0, status=3) = %d", r);
    }

    LOGI("SmmInject initialization complete");
}

/* Also provide a function that can be called via dlsym after loading */
int smm_inject_enable_ipod(void) {
    void* lib = dlopen("libSmartPhoneDeviceService.so", RTLD_NOW | RTLD_NOLOAD);
    if (!lib) { LOGE("lib not found"); return -1; }

    SmmSelfFn self = (SmmSelfFn) dlsym(lib, "_ZN7android17SmartMediaManager4selfEv");
    SmmSetSourceEnableFn enable = (SmmSetSourceEnableFn) dlsym(lib, "_ZN7android17SmartMediaManager15setSourceEnableEib");
    SmmSetAuthStateFn auth = (SmmSetAuthStateFn) dlsym(lib, "_ZN7android17SmartMediaManager12setAuthStateEii");

    if (!self || !enable) return -2;

    void* smm = self();
    if (!smm) return -3;

    int r = enable(smm, 0, 1);
    LOGI("smm_inject_enable_ipod: setSourceEnable=%d", r);

    if (auth) {
        r = auth(smm, 0, 1);
        LOGI("smm_inject_enable_ipod: setAuthState=%d", r);
    }

    return r;
}
