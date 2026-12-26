#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <stdlib.h>
#include <unistd.h>
#include <pthread.h>
#include <math.h>
#include <sys/mman.h>
#include <dlfcn.h>
#include <android/log.h>

#define TAG "IpodNative96"
#define LOGF "/data/local/tmp/ipod_read.log"

static uint32_t g_base;
static int g_calls;
static double g_phase;
static FILE* g_pcm; static long g_pcm_len;
static void* pump_thread(void* arg);

static void jam(const char* fmt, ...) {
    FILE* f = fopen(LOGF, "a");
    if (!f) return;
    va_list ap; va_start(ap, fmt); vfprintf(f, fmt, ap); va_end(ap);
    fputc('\n', f); fclose(f);
}

typedef void (*MemcpyFn)(void*, void*, uint32_t);

__attribute__((noinline)) static int my_read(void* self) {
    uint32_t* p = (uint32_t*)*(uint32_t*)((char*)self + 0x28);
    uint32_t size = p ? p[3] : 0;          /* [[self+0x28]+0xc] */
    void* arec = *(void**)((char*)self + 0x24);
    g_calls++;
    if (g_calls <= 15 || g_calls % 200 == 0)
        jam("read#%d self=%p arec=%p p=%p size=%u", g_calls, self, arec, p, size);
    if (!p || size == 0) return 0;
    char mode[32] = "tone";
    FILE* mf = fopen("/data/local/tmp/ipod_mode.txt", "r");
    if (mf) { if (fgets(mode, sizeof mode, mf)) { char* n = strchr(mode, '\n'); if (n) *n = 0; } fclose(mf); }
    char* buf = (char*)self + 0x2c;
    if (strcmp(mode, "silent") == 0) {
        /* silence */
    } else if (strcmp(mode, "orig") == 0) {
        return 0; /* simulate original failure path */
    } else {
        if (!g_pcm) {
            g_pcm = fopen("/data/local/tmp/ipod_music_44100.raw", "rb");
            if (g_pcm) { fseek(g_pcm, 0, SEEK_END); g_pcm_len = ftell(g_pcm); fseek(g_pcm, 0, SEEK_SET);
                jam("PCM opened len=%ld (%.1fs @44.1k)", g_pcm_len, g_pcm_len / 4.0 / 44100.0); }
            else jam("PCM file missing, fallback to tone");
        }
        if (g_pcm && g_pcm_len > 0) {
            size_t got = fread(buf, 1, size, g_pcm);
            if (got < size) { memset(buf + got, 0, size - got); fseek(g_pcm, 0, SEEK_SET); }
            if (g_calls <= 3) jam("PCM chunk size=%u", size);
        } else {
            int16_t* s = (int16_t*)buf;
            uint32_t frames = size / 4;
            for (uint32_t i = 0; i < frames; i++) {
                int16_t v = (int16_t)(9000.0 * sin(g_phase));
                g_phase += 2.0 * 3.14159265358979 * 1000.0 / 44100.0;
                if (g_phase > 6.28318530717958) g_phase -= 6.28318530717958;
                s[2*i] = v; s[2*i+1] = v;
            }
        }
    }
    MemcpyFn mc = (MemcpyFn)(uintptr_t)((g_base + 0x2c674) | 1u);
    mc((void*)p, buf, size);
    return (int)size;
}

static void* start_thread(void* a) {
    (void)a;
    sleep(2);
    void* ip = dlopen("libipod.so", RTLD_NOW | RTLD_NOLOAD);
    void* ii = dlopen("libiosmgr.so", RTLD_NOW | RTLD_NOLOAD);
    jam("start: libipod=%p libiosmgr=%p", ip, ii);
    if (ii) {
        typedef void* (*SelfFn)(void);
        typedef int (*StartFn)(void*, int, int, int, int);
        SelfFn self = (SelfFn)dlsym(ii, "_ZN7android16iPodAudioManager4selfEv");
        StartFn st = (StartFn)dlsym(ii, "_ZN7android16iPodAudioManager5startEiibb");
        int (*initfn)(void*,int)=(int(*)(void*,int))dlsym(ii,"_ZN7android16iPodAudioManager4initEi");
        if (self && st) {
            void* mgr = self();
            void (*c1)(void*)=(void(*)(void*))dlsym(ii,"_ZN7android16iPodAudioManagerC1Ev");
            jam("AudioMgr::self() -> %p start=%p init=%p c1=%p", mgr, st, initfn, c1);
            if (mgr) {
                jam("before C1: [+4]=%p [+8]=%p", *(void**)((char*)mgr+4), *(void**)((char*)mgr+8));
                if (c1) { c1(mgr); jam("after C1: [+4]=%p [+8]=%p", *(void**)((char*)mgr+4), *(void**)((char*)mgr+8)); }
                if (initfn) { int ir = initfn(mgr, 0); jam("AudioMgr::init(0) -> %d (f14=%d)", ir, (int)*(unsigned char*)((char*)mgr+0x14)); }
                int r = st(mgr, 0, 0, 1, 1); jam("AudioMgr::start(0,0,1,1) -> %d", r);
                void* wrapper=*(void**)((char*)mgr+4);
                jam("wrapper=%p", wrapper);
                if(wrapper){
                    void* rt=*(void**)((char*)wrapper+0x30);
                    void* wt=*(void**)((char*)wrapper+0x34);
                    jam("readThread=%p writeThread=%p", rt, wt);
                    if(wt){
                        uint32_t t0=*(uint32_t*)((char*)wt+0x28);
                        jam("wt28(track0)=%08x wt2c=%08x wt24=%08x", t0, *(uint32_t*)((char*)wt+0x2c), *(uint32_t*)((char*)wt+0x24));
                        if(!t0){
                            int (*sat)(void*,int)=(int(*)(void*,int))(uintptr_t)((g_base+0x47564)|1u);
                            int sr=sat(wt,0);
                            jam("startAudioTrack(0) -> %d track0=%08x", sr, *(uint32_t*)((char*)wt+0x28));
                        }
                        pthread_t pt; if(pthread_create(&pt,0,pump_thread,wt)==0) pthread_detach(pt);
                    }
                }
            }
        } else jam("audio symbols missing self=%p st=%p", self, st);
    }
    if (ip) {
        typedef void* (*GetFn)(void);
        typedef int (*IntFn)(void*, int);
        typedef int (*DbFn)(void*, int);
        GetFn dim = (GetFn)dlsym(ip, "_ZN14media_lib_ipod17IpodDeviceManager11getInstanceEv");
        IntFn add = (IntFn)dlsym(ip, "_ZN14media_lib_ipod17IpodDeviceManager3addEi");
        void* mgr = dim ? dim() : 0;
        jam("IpodDeviceManager=%p add=%p", mgr, add);
        if (mgr && add) { int r = add(mgr, 0); jam("add(0) -> %d", r); }
        IntFn odc = (IntFn)dlsym(ip, "_ZN14media_lib_ipod17IpodDeviceManager17onDeviceConnectedEh");
        IntFn oac = (IntFn)dlsym(ip, "_ZN14media_lib_ipod17IpodDeviceManager20onDeviceAuthCompleteEi");
        if (mgr && odc) jam("onDeviceConnected(0) -> %d", odc(mgr, 0));
        if (mgr && oac) jam("onDeviceAuthComplete(0) -> %d", oac(mgr, 0));
        void* d = mgr ? ((void*(*)(void*,int))dlsym(ip,"_ZN14media_lib_ipod17IpodDeviceManager17findByDeviceIndexEi"))(mgr,0) : 0;
        if (d) {
            uint32_t data = ((uint32_t*)d)[2];
            jam("dev=%p data=%08x", d, data);
            if (data) {
                DbFn sdb = (DbFn)dlsym(ip, "_ZN14media_lib_ipod8IpodData14setIpodDBReadyEb");
                if (sdb) jam("setIpodDBReady -> %d", sdb((void*)(uintptr_t)data, 1));
            }
        }
        typedef void* (*LibGetFn)(void);
        typedef int (*SrcFn)(void*, const int*, int, int);
        LibGetFn gl = (LibGetFn)dlsym(ip, "_ZN14media_lib_ipod7IpodLib11getInstanceEv");
        SrcFn so = (SrcFn)dlsym(ip, "_ZN14media_lib_ipod7IpodLib11sourceOnOffERKibNS_20LIB_IPOD_SCREEN_TypeE");
        void* lib = gl ? gl() : 0;
        if (lib && so) { const int ch = 0; jam("IpodLib=%p sourceOnOff -> %d", lib, so(lib, &ch, 1, 0)); }
        else jam("sourceOnOff missing lib=%p fn=%p", lib, so);
    }
    return 0;
}


static void* pump_thread(void* arg){
    void* wt=arg;
    uint32_t track=*(uint32_t*)((char*)wt+0x28);
    jam("writer start wt=%p track=%08x track2=%08x buf=%08x", wt, track, *(uint32_t*)((char*)wt+0x2c), *(uint32_t*)((char*)wt+0x24));
    if(!track){ jam("no track, abort"); return 0; }
    typedef int(*WriteFn)(void*, const void*, uint32_t, int);
    WriteFn wf=(WriteFn)dlsym(RTLD_DEFAULT,"_ZN7android10AudioTrack5writeEPKvjb");
    jam("AudioTrack::write=%p", wf);
    if(!wf) return 0;
    unsigned char buf[4096];
    unsigned long n=0; long total=0;
    for(;;){
        if(!g_pcm){ g_pcm=fopen("/data/local/tmp/ipod_music_44100.raw","rb");
            if(g_pcm){ fseek(g_pcm,0,SEEK_END); g_pcm_len=ftell(g_pcm); fseek(g_pcm,0,SEEK_SET); jam("PCM opened len=%ld",g_pcm_len); } }
        if(!g_pcm||g_pcm_len<=0){ usleep(10000); continue; }
        size_t got=fread(buf,1,sizeof buf,g_pcm);
        if(got==0){ fseek(g_pcm,0,SEEK_SET); continue; }
        int r=wf((void*)(uintptr_t)track, buf, (uint32_t)got, 1);
        n++; total+=got;
        if(n<=5||n%100==0) jam("write#%lu bytes=%u ret=%d total=%ld", n, (unsigned)got, r, total);
        if(r<0) usleep(10000);
    }
    return 0;
}

__attribute__((constructor)) void init(void) {
    jam("=== ipod_native96 loaded pid=%d uid=%d", getpid(), getuid());
    uint32_t lo = 0xffffffffu, hi = 0;
    FILE* m = fopen("/proc/self/maps", "r");
    char line[512];
    while (m && fgets(line, sizeof line, m)) {
        if (strstr(line, "libiosmgr.so")) {
            unsigned a = 0;
            if (sscanf(line, "%x", &a) == 1) { if (a < lo) lo = a; if (a > hi) hi = a; }
        }
    }
    if (m) fclose(m);
    if (lo == 0xffffffffu) { jam("libiosmgr not found"); return; }
    g_base = lo;
    jam("libiosmgr base=%08x hi=%08x", lo, hi);
    uint32_t target = g_base + 0x46ac0;
    uintptr_t page = (uintptr_t)target & ~0xFFFu;
    int pr = mprotect((void*)page, 0x2000, PROT_READ | PROT_WRITE | PROT_EXEC);
    jam("mprotect(%08x)=%d", (uint32_t)page, pr);
    if (pr == 0) {
        unsigned char patch[8] = {0xDF,0xF8,0x00,0xF0,0,0,0,0};
        uint32_t stub = (uint32_t)(uintptr_t)&my_read | 1u;
        memcpy(patch + 4, &stub, 4);
        memcpy((void*)target, patch, 8);
        __builtin___clear_cache((char*)target, (char*)target + 8);
        jam("hooked read @%08x -> %08x", target, stub);
        mprotect((void*)page, 0x2000, PROT_READ | PROT_EXEC);
    }
    pthread_t t; if (pthread_create(&t, 0, start_thread, 0) == 0) pthread_detach(t);
}
