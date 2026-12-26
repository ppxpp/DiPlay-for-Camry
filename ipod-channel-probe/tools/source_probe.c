#include <dlfcn.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

typedef void (*SourceCreateFn)(void *sret, const void *listenerSpRef);
typedef int (*SourceSetMediaStatusFn)(void *self, int sourceId, int status);
typedef int (*SourceChangeSourceOnFn)(void *self, int displayId, int sourceId);
typedef int (*SourceChangeSourceOffFn)(void *self, int displayId, int sourceId);
typedef void *(*SmmSelfFn)(void);
typedef int (*SmmSetSourceEnableFn)(void *self, int sourceId, int enable);

static void *open_lib(void) {
    const char *paths[] = {
            "/system/lib/libmediamanager.so",
            "/system/lib/libmediamanager_jni.so",
            "libmediamanager.so",
    };
    for (int i = 0; i < (int) (sizeof(paths) / sizeof(paths[0])); i++) {
        void *h = dlopen(paths[i], RTLD_NOW);
        printf("dlopen(%s)=%p%s\n", paths[i], h,
               h == NULL ? dlerror() : "");
        if (h != NULL) return h;
    }
    return NULL;
}

int main(int argc, char **argv) {
    int sourceId = argc > 1 ? atoi(argv[1]) : 203;
    int status = argc > 2 ? atoi(argv[2]) : 3;
    int displayId = argc > 3 ? atoi(argv[3]) : 1;

    void *h = open_lib();
    if (h == NULL) return 1;

    SourceCreateFn create = (SourceCreateFn) dlsym(h,
            "_ZN7android6Source6createERKNS_2spINS_15ISourceListenerEEE");
    SourceSetMediaStatusFn setStatus = (SourceSetMediaStatusFn) dlsym(h,
            "_ZN7android6Source14setMediaStatusEii");
    SourceChangeSourceOnFn changeOn = (SourceChangeSourceOnFn) dlsym(h,
            "_ZN7android6Source14changeSourceOnEii");
    SourceChangeSourceOffFn changeOff = (SourceChangeSourceOffFn) dlsym(h,
            "_ZN7android6Source15changeSourceOffEii");
    printf("symbols create=%p set=%p on=%p off=%p\n",
           create, setStatus, changeOn, changeOff);
    if (create == NULL || setStatus == NULL || changeOn == NULL) return 2;

    // SmartMediaManager::setSourceEnable(SOURCE_ID_IPOD=0, true)
    void *smm_h = dlopen("/system/lib/libSmartPhoneDeviceService.so", RTLD_NOW);
    void *smm = NULL;
    SmmSetSourceEnableFn smm_enable = NULL;
    if (smm_h != NULL) {
        SmmSelfFn smm_self = (SmmSelfFn) dlsym(smm_h,
                "_ZN7android17SmartMediaManager4selfEv");
        smm_enable = (SmmSetSourceEnableFn) dlsym(smm_h,
                "_ZN7android17SmartMediaManager15setSourceEnableEib");
        printf("SMM lib=%p self=%p enable=%p\n", smm_h, smm_self, smm_enable);
        if (smm_self != NULL && smm_enable != NULL) {
            smm = smm_self();
            printf("SMM self=%p\n", smm);
            if (smm != NULL) {
                int e = smm_enable(smm, 0, 1);
                printf("SMM setSourceEnable(ipod,1)=%d\n", e);
            }
        }
    } else {
        printf("SMM dlopen failed: %s\n", dlerror());
    }

    uint32_t sourceSp[1] = {0};
    uint32_t listenerSp[1] = {0};
    create(sourceSp, listenerSp);
    void *source = (void *) (uintptr_t) sourceSp[0];
    printf("Source::create sret=%p source=%p\n", sourceSp, source);
    if (source == NULL) return 3;

    int r = setStatus(source, sourceId, status);
    printf("setMediaStatus(%d,%d)=%d\n", sourceId, status, r);

    r = changeOn(source, displayId, sourceId);
    printf("changeSourceOn(%d,%d)=%d\n", displayId, sourceId, r);

    printf("done. source=203 should be on now.\n");
    return 0;
}