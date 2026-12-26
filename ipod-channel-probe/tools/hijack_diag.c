#include <dlfcn.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <unistd.h>
#include <android/log.h>

#define TAG "SmmDiag"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"

static FILE* rf;
static void say(const char* fmt, ...) {
    char buf[512];
    va_list ap; va_start(ap, fmt);
    vsnprintf(buf, sizeof(buf), fmt, ap); va_end(ap);
    __android_log_print(ANDROID_LOG_INFO, TAG, "%s", buf);
    if (rf) { fprintf(rf, "%s\n", buf); fflush(rf); }
}

__attribute__((constructor)) void init(void) {
    rf = fopen(RESULT, "w");
    say("diag loaded pid=%d uid=%d", getpid(), getuid());

    void *h = dlopen("/system/lib/libSmartPhoneDeviceService.so", RTLD_NOW);
    if (!h) { say("dlopen spd failed: %s", dlerror()); if (rf) fclose(rf); return; }

    typedef void* (*SpdSelfFn)(void);
    SpdSelfFn spdSelf = (SpdSelfFn) dlsym(h, "_ZN7android23SmartPhoneDeviceService4selfEv");
    void *spd = spdSelf ? spdSelf() : NULL;
    say("SPD=%p", spd);
    if (!spd) { say("no SPD"); goto out; }

    /* listener Vector: android::Vector<ISmartPhoneConnectListener*>
     * likely data ptr at +32, size at +36 (from usb_connect4iPod disasm) */
    uint32_t vecData = *(uint32_t*)((char*)spd + 32);
    uint32_t vecSize = *(uint32_t*)((char*)spd + 36);
    say("listener vecData=%08x vecSize=%u", vecData, vecSize);

    if (vecData && vecSize > 0 && vecSize < 64) {
        for (uint32_t i = 0; i < vecSize && i < 16; i++) {
            uint32_t objPtr = *(uint32_t*)(vecData + i*4);
            uint32_t vtbl = 0;
            if (objPtr) {
                /* guard read */
                vtbl = *(uint32_t*)objPtr;
            }
            say("listener[%u] obj=%08x vtbl=%08x", i, objPtr, vtbl);
            if (objPtr && vtbl) {
                /* dump first several vtable entries to identify vt[9] */
                uint32_t* vt = (uint32_t*)vtbl;
                say("  vt0=%08x vt4=%08x vt9=%08x vt11=%08x",
                    vt[0], vt[4], vt[9], vt[11]);
            }
        }
    }

    /* connected flags at +100..+104 (per slot/overload), alsaCard at +92.. */
    for (int k = 0; k < 4; k++) {
        unsigned char cflag = *(unsigned char*)((char*)spd + 100 + k);
        say("connectedFlag[+%d]=%u", 100+k, cflag);
    }

    /* mutex region at +48: dump raw words */
    say("mutex@+48: %08x %08x %08x %08x",
        *(uint32_t*)((char*)spd+48), *(uint32_t*)((char*)spd+52),
        *(uint32_t*)((char*)spd+56), *(uint32_t*)((char*)spd+60));

    /* dump more context */
    say("hdr +0..+48: %08x %08x %08x %08x %08x %08x %08x %08x %08x %08x %08x %08x",
        *(uint32_t*)((char*)spd+0),  *(uint32_t*)((char*)spd+4),
        *(uint32_t*)((char*)spd+8),  *(uint32_t*)((char*)spd+12),
        *(uint32_t*)((char*)spd+16), *(uint32_t*)((char*)spd+20),
        *(uint32_t*)((char*)spd+24), *(uint32_t*)((char*)spd+28),
        *(uint32_t*)((char*)spd+32), *(uint32_t*)((char*)spd+36),
        *(uint32_t*)((char*)spd+40), *(uint32_t*)((char*)spd+44));

out:
    say("diag done");
    if (rf) { fclose(rf); rf = NULL; }
}
