#include <jni.h>
#include <android/log.h>
#include <dlfcn.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

#ifndef RTLD_NOLOAD
#define RTLD_NOLOAD 0x0004
#endif

#define TAG "IpodChannelProbeNative"
#define OUT_CAP 12288
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

static void append(char *out, size_t cap, const char *fmt, ...) {
    size_t used = strlen(out);
    if (used >= cap - 1) return;
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(out + used, cap - used, fmt, ap);
    va_end(ap);
}

static const char *dlerr_dup(void) {
    const char *e = dlerror();
    return e == NULL ? "(no dlerror)" : e;
}

JNIEXPORT jstring JNICALL
Java_com_shilapi_xcertplay_ipodprobe_NativeProbe_resolveSymbols(JNIEnv *env, jclass clazz) {
    (void) clazz;
    char out[OUT_CAP];
    out[0] = '\0';

    const char *libs[] = {
            "libmediamanager_jni.so",
            "libmediamanager.so",
    };
    const int lib_count = (int) (sizeof(libs) / sizeof(libs[0]));
    void *handles[2] = {NULL, NULL};

    append(out, sizeof(out), "native ABI=%d\n", (int) sizeof(void *) * 8);
    for (int i = 0; i < lib_count; i++) {
        dlerror();
        handles[i] = dlopen(libs[i], RTLD_NOW | RTLD_NOLOAD);
        const char *how = "RTLD_NOLOAD";
        if (handles[i] == NULL) {
            (void) dlerr_dup();
            handles[i] = dlopen(libs[i], RTLD_NOW);
            how = "RTLD_NOW";
        }
        if (handles[i] != NULL) {
            append(out, sizeof(out), "dlopen(%s, %s) = %p OK\n", libs[i], how, handles[i]);
        } else {
            append(out, sizeof(out), "dlopen(%s, %s) FAIL: %s\n", libs[i], how, dlerr_dup());
        }
    }

    const char *symbols[] = {
            "_ZN7android6Source6createERKNS_2spINS_15ISourceListenerEEE",
            "_ZN7android6Source14registerSourceERKNS_12MMSourceItemE",
            "_ZN7android6Source16deregisterSourceERKNS_12MMSourceItemE",
            "_ZN7android6Source14setMediaStatusEii",
            "_ZN7android6Source14changeSourceOnEii",
            "_ZN7android6Source15changeSourceOffEii",
            "_ZN7android6Source13change2SourceEiRKNS_14MMSourceVrInfoE",
            "_ZN7android6Source16publishMediaInfoEiRKNS_15MediaInfoParcelE",
            "_ZN7android20IPODSourceControllerC1Ei",
            "_ZN7android17IPODPlayerServiceC1ENS_2spINS_20IPODSourceControllerEEES3_S3_",
    };
    const int symbol_count = (int) (sizeof(symbols) / sizeof(symbols[0]));

    append(out, sizeof(out), "\nSymbols:\n");
    for (int i = 0; i < symbol_count; i++) {
        void *addr = NULL;
        for (int j = 0; j < lib_count && addr == NULL; j++) {
            if (handles[j] != NULL) {
                addr = dlsym(handles[j], symbols[i]);
            }
        }
        if (addr == NULL) {
            addr = dlsym(RTLD_DEFAULT, symbols[i]);
        }
        append(out, sizeof(out), "  %-64s %p%s\n", symbols[i], addr,
               addr == NULL ? "  (not found)" : "");
    }

    LOGI("%s", out);
    return (*env)->NewStringUTF(env, out);
}

#if defined(__arm__)
typedef void (*SourceCreateFn)(void *sret, const void *listenerSpRef);
typedef int (*SourceSetMediaStatusFn)(void *self, int sourceId, int status);
typedef int (*SourceChangeSourceOnFn)(void *self, int displayId, int sourceId);

static void *g_source_lib;
static uint32_t g_source_sp[1];
static void *g_source;
static SourceCreateFn g_source_create;
static SourceSetMediaStatusFn g_source_set_status;
static SourceChangeSourceOnFn g_source_change_on;

static int ensure_source_api(char *out, size_t cap) {
    if (g_source != NULL && g_source_set_status != NULL && g_source_change_on != NULL) {
        return 1;
    }
    if (g_source_lib == NULL) {
        const char *paths[] = {
                "/system/lib/libmediamanager_jni.so",
                "/system/lib/libmediamanager.so",
                "/lib/libmediamanager_jni.so",
                "/lib/libmediamanager.so",
                "libmediamanager_jni.so",
                "libmediamanager.so",
        };
        const int path_count = (int) (sizeof(paths) / sizeof(paths[0]));
        for (int i = 0; i < path_count && g_source_lib == NULL; i++) {
            dlerror();
            g_source_lib = dlopen(paths[i], RTLD_NOW | RTLD_NOLOAD);
            const char *how = "NOLOAD";
            if (g_source_lib == NULL) {
                (void) dlerr_dup();
                g_source_lib = dlopen(paths[i], RTLD_NOW);
                how = "NOW";
            }
            append(out, cap, "source dlopen(%s,%s)=%p%s\n", paths[i], how,
                   g_source_lib, g_source_lib == NULL ? dlerr_dup() : "");
        }
    }
    if (g_source_lib == NULL) {
        append(out, cap, "native source: all dlopen attempts failed\n");
        return 0;
    }
    g_source_create = (SourceCreateFn) dlsym(g_source_lib,
            "_ZN7android6Source6createERKNS_2spINS_15ISourceListenerEEE");
    g_source_set_status = (SourceSetMediaStatusFn) dlsym(g_source_lib,
            "_ZN7android6Source14setMediaStatusEii");
    g_source_change_on = (SourceChangeSourceOnFn) dlsym(g_source_lib,
            "_ZN7android6Source14changeSourceOnEii");
    if (g_source_create == NULL || g_source_set_status == NULL || g_source_change_on == NULL) {
        append(out, cap, "native source: symbols create=%p set=%p on=%p\n",
               g_source_create, g_source_set_status, g_source_change_on);
        return 0;
    }
    if (g_source == NULL) {
        g_source_sp[0] = 0;
        uint32_t listener_sp[1] = {0};
        g_source_create(g_source_sp, listener_sp);
        g_source = (void *) (uintptr_t) g_source_sp[0];
        append(out, cap, "native source: create sret=%p source=%p\n", g_source_sp, g_source);
    }
    return g_source != NULL;
}
#endif

JNIEXPORT jstring JNICALL
Java_com_shilapi_xcertplay_ipodprobe_NativeProbe_nativeCreateSource(JNIEnv *env, jclass clazz) {
    (void) clazz;
    char out[2048];
    out[0] = '\0';
#if defined(__arm__)
    ensure_source_api(out, sizeof(out));
#else
    append(out, sizeof(out), "native source: unsupported ABI (needs 32-bit ARM)\n");
#endif
    LOGI("%s", out);
    return (*env)->NewStringUTF(env, out);
}

JNIEXPORT jstring JNICALL
Java_com_shilapi_xcertplay_ipodprobe_NativeProbe_nativeSetSourceStatus(
        JNIEnv *env, jclass clazz, jint sourceId, jint status) {
    (void) clazz;
    char out[2048];
    out[0] = '\0';
#if defined(__arm__)
    if (ensure_source_api(out, sizeof(out))) {
        int result = g_source_set_status(g_source, (int) sourceId, (int) status);
        append(out, sizeof(out), "setMediaStatus(%d,%d)=%d\n",
               (int) sourceId, (int) status, result);
    }
#else
    append(out, sizeof(out), "native source: unsupported ABI (needs 32-bit ARM)\n");
#endif
    LOGI("%s", out);
    return (*env)->NewStringUTF(env, out);
}

JNIEXPORT jstring JNICALL
Java_com_shilapi_xcertplay_ipodprobe_NativeProbe_nativeChangeSourceOn(
        JNIEnv *env, jclass clazz, jint displayId, jint sourceId) {
    (void) clazz;
    char out[2048];
    out[0] = '\0';
#if defined(__arm__)
    if (ensure_source_api(out, sizeof(out))) {
        int result = g_source_change_on(g_source, (int) displayId, (int) sourceId);
        append(out, sizeof(out), "changeSourceOn(%d,%d)=%d\n",
               (int) displayId, (int) sourceId, result);
    }
#else
    append(out, sizeof(out), "native source: unsupported ABI (needs 32-bit ARM)\n");
#endif
    LOGI("%s", out);
    return (*env)->NewStringUTF(env, out);
}