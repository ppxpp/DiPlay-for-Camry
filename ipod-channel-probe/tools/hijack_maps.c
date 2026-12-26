#include <dlfcn.h>
#include <stdarg.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <android/log.h>

#define TAG "MmMaps"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"

static FILE* rf;
static void say(const char* fmt, ...) {
    char buf[400];
    va_list ap; va_start(ap, fmt);
    vsnprintf(buf, sizeof(buf), fmt, ap); va_end(ap);
    __android_log_print(ANDROID_LOG_INFO, TAG, "%s", buf);
    if (rf) { fprintf(rf, "%s\n", buf); fflush(rf); }
}

__attribute__((constructor)) void init(void) {
    rf = fopen(RESULT, "w");
    say("maps-probe loaded pid=%d uid=%d", getpid(), getuid());
    if (!rf) say("WARN: result file not writable (SELinux?), using logcat only");

    /* Report presence + base of key libs by parsing own maps */
    const char* keys[] = {"libsourceOperation", "libmediamanager", "libSmartPhoneDeviceService", "libipod", "libIPOD", "libsource", "mediamanager"};
    char line[512];
    FILE* maps = fopen("/proc/self/maps", "r");
    if (!maps) { say("cannot open maps"); goto out; }
    while (fgets(line, sizeof(line), maps)) {
        for (unsigned k = 0; k < sizeof(keys)/sizeof(keys[0]); k++) {
            if (strstr(line, keys[k])) {
                line[strcspn(line, "\n")] = 0;
                say("%s", line);
                break;
            }
        }
    }
    fclose(maps);

    /* If libsourceOperation present, resolve key symbols and its base */
    void* so = dlopen("libsourceOperation.so", RTLD_NOW | RTLD_NOLOAD);
    say("libsourceOperation RTLD_NOLOAD handle=%p", so);
    if (so) {
        void* sc = dlsym(so, "_ZN12MediaLibrary15SourceOperation12sourceChangeENS_25SOURCE_FRONT_REAR_APPOINTENS_11SOURCE_NAMEE");
        void* cis = dlsym(so, "_ZN12MediaLibrary15SourceOperation15changeIntSourceENS_11SOURCE_NAMEEb");
        void* gfs = dlsym(so, "_ZN12MediaLibrary15SourceOperation11getFrontSrcEv");
        void* sss = dlsym(so, "_ZN12MediaLibrary12sourceStatus3setEhh");
        void* snf = dlsym(so, "_ZN12MediaLibrary15SourceOperation17frontNextSourceOnEv");
        say("sourceChange=%p changeIntSource=%p getFrontSrc=%p sourceStatus::set=%p frontNext=%p",
            sc, cis, gfs, sss, snf);
    }

    /* check libmediamanager presence */
    void* mm = dlopen("libmediamanager.so", RTLD_NOW | RTLD_NOLOAD);
    say("libmediamanager RTLD_NOLOAD handle=%p", mm);

    say("maps-probe done");
out:
    if (rf) { fclose(rf); rf = NULL; }
}
