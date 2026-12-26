/* L1-235: connectmanager 完整伪造 Apple iPod 接入
 *   A) findParam hook：把任意 uevent 改写成 2-1.1 Apple 设备（PRODUCT/DEVPATH/DEVNAME/INTERFACESUM）
 *   B) fopen/open/openat hook：把 .../usb2/2-1/2-1.1/<attr> 重定向到 /data/local/tmp/fakeusb/<attr>，
 *      让 CM_SourceiPod 的端口/设备就绪判断读到 Apple 的 sysfs 属性
 *   C) 触发线程：向存在的 kobject 写 "add"，产生真实 netlink 广播，3 条事件、300ms 节奏
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <errno.h>
#include <sys/mman.h>
#include <time.h>

#define LOGF "/data/local/tmp/l1_241.log"
#define FAKE_DEVPATH "/devices/soc0/soc/2100000.aips-bus/2184200.usb/ci_hdrc.1/usb2/2-1/2-1.1/2-1.1:1.0"
#define FAKE_DIR "/data/local/tmp/fakeusb/"

static pthread_mutex_t g_lk = PTHREAD_MUTEX_INITIALIZER;
static int g_n=0;
static void jam(const char* fmt,...){
    if(g_n>8000) return;
    FILE* f=fopen(LOGF,"a"); if(!f) return;
    pthread_mutex_lock(&g_lk);
    struct timespec ts; clock_gettime(CLOCK_MONOTONIC,&ts);
    fprintf(f,"[%ld.%03ld] ",(long)ts.tv_sec,ts.tv_nsec/1000000);
    va_list ap; va_start(ap,fmt); vfprintf(f,fmt,ap); va_end(ap);
    fputc('\n',f); g_n++;
    pthread_mutex_unlock(&g_lk); fclose(f);
}

/* ---------- A: findParam ---------- */
typedef const char* (*FindParamFn)(void*, const char*);
typedef void (*OnDataAvailFn)(void*, void*);
static FindParamFn  o_findParam;
static OnDataAvailFn o_onDataAvailable;
static volatile int g_devname_n=0, g_evt_n=0, g_active=1;

static const char* my_findParam(void* self,const char* name){
    if(!name) return o_findParam(self,name);
    if(!g_active) return o_findParam(self,name);
    int act=-1; if(self) act=*(int*)((char*)self+0xc);
    if(!strcmp(name,"PRODUCT"))      { jam("ev%d act%d PRODUCT->5ac/12a8/100",g_evt_n,act); return "5ac/12a8/100"; }
    if(!strcmp(name,"DEVPATH"))      { jam("ev%d act%d DEVPATH->2-1.1",g_evt_n,act); return FAKE_DEVPATH; }
    if(!strcmp(name,"DEVTYPE"))      return "usb_device";
    if(!strcmp(name,"INTERFACESUM")) return "1";
    if(!strcmp(name,"ACTION"))       return "add";
    if(!strcmp(name,"SUBSYSTEM"))    return "usb";
    if(!strcmp(name,"DEVNAME")){
        int n=__sync_fetch_and_add(&g_devname_n,1);
        const char* v=(n&1)?"hidraw0":"snd/pcmC0D0c";
        jam("ev%d act%d DEVNAME#%d -> %s",g_evt_n,act,n,v);
        if(n>=1){ g_active=0; jam("*** fake window closed"); }
        return v;
    }
    return o_findParam(self,name);
}
static void my_onDataAvailable(void* self,void* client){
    if(g_active){ int e=__sync_fetch_and_add(&g_evt_n,1)+1; jam("=== event #%d devname_n=%d",e,g_devname_n); }
    if(o_onDataAvailable) o_onDataAvailable(self,client);
}

/* ---------- B: fopen/open/openat ---------- */
typedef FILE* (*FopenFn)(const char*,const char*);
typedef int (*OpenFn)(const char*,int,...);
typedef int (*OpenatFn)(int,const char*,int,...);
static FopenFn o_fopen; static OpenFn o_open; static OpenatFn o_openat;
static char* remap(const char* p,char* buf,size_t n){
    const char* k=strstr(p,"/2-1.1/");
    if(!k) return 0;
    snprintf(buf,n,"%s%s",FAKE_DIR,k+strlen("/2-1.1/"));
    return buf;
}
static FILE* my_fopen(const char* p,const char* m){
    char b[256]; char* r=remap(p,b,sizeof(b));
    if(r){ FILE* f=o_fopen(r,m); jam("FOPEN %s -> %s = %p",p,r,f); return f; }
    return o_fopen(p,m);
}
static int my_open(const char* p,int fl,...){
    mode_t md=0; va_list ap; va_start(ap,fl); md=va_arg(ap,int); va_end(ap);
    char b[256]; char* r=remap(p,b,sizeof(b));
    if(r){ int fd=o_open(r,fl,md); jam("OPEN %s -> %s = %d",p,r,fd); return fd; }
    return o_open(p,fl,md);
}
static int my_openat(int d,const char* p,int fl,...){
    mode_t md=0; va_list ap; va_start(ap,fl); md=va_arg(ap,int); va_end(ap);
    char b[256]; char* r=remap(p,b,sizeof(b));
    if(r){ int fd=o_openat(d,r,fl,md); jam("OPENAT %s -> %s = %d",p,r,fd); return fd; }
    return o_openat(d,p,fl,md);
}

/* ---------- C: trigger ---------- */
static const char* kTrig[]={
    "/sys/bus/usb/devices/2-1.1:1.0/uevent",  /* usb_interface level */
    "/sys/bus/usb/devices/2-1/uevent",
    "/sys/class/net/lo/uevent",
    0
};
static void* trigger_thread(void* a){
    sleep(2);
    for(int r=0;r<8;r++){
        int ok=0;
        for(int i=0;kTrig[i];i++){
            int fd=open(kTrig[i],O_WRONLY); if(fd<0) continue;
            int w=write(fd,"add",3); int er=errno; close(fd);
            if(w>0){ jam("trigger r%d %s ok devname_n=%d",r,kTrig[i],g_devname_n); ok=1; break; }
            else jam("trigger r%d %s w=%d errno=%d",r,kTrig[i],w,er);
        }
        if(!ok) jam("trigger r%d no kobject",r);
        if(g_devname_n>=2){ jam("ready: 2 DEVNAME delivered"); break; }
        usleep(300000);
    }
    jam("trigger done evt=%d devname_n=%d",g_evt_n,g_devname_n);
    return 0;
}

static uint32_t find_base(const char* n){
    FILE* f=fopen("/proc/self/maps","r"); if(!f) return 0;
    char l[512]; uint32_t bb=0xffffffffu;
    while(fgets(l,sizeof(l),f)){
        if(!strstr(l,n)) continue;
        unsigned long a,b,o; char p[8];
        if(sscanf(l,"%lx-%lx %7s %lx",&a,&b,p,&o)!=4) continue;
        if(o==0 && a<bb) bb=(uint32_t)a;
    }
    fclose(f); return bb==0xffffffffu?0:bb;
}

__attribute__((constructor)) void init(void){
    jam("=== l1_235 loaded pid=%d",getpid());
    uint32_t b=find_base("/system/bin/connectmanager");
    jam("base=%08x",b); if(!b) return;

    void* hs=dlopen("libsysutils.so",RTLD_NOW);
    o_findParam=(FindParamFn)dlsym(hs,"_ZN12NetlinkEvent9findParamEPKc");
    o_onDataAvailable=(OnDataAvailFn)dlsym(hs,"_ZN15NetlinkListener15onDataAvailableEP12SocketClient");
    o_fopen=(FopenFn)dlsym(RTLD_DEFAULT,"fopen");
    o_open=(OpenFn)dlsym(RTLD_DEFAULT,"open");
    o_openat=(OpenatFn)dlsym(RTLD_DEFAULT,"openat");

    uintptr_t pf=b+0x30e50, pd=b+0x30e20;
    if(!o_findParam) o_findParam=(FindParamFn)*(uintptr_t*)pf;
    if(!o_onDataAvailable) o_onDataAvailable=(OnDataAvailFn)*(uintptr_t*)pd;
    jam("findParam=%p onData=%p fopen=%p open=%p openat=%p",o_findParam,o_onDataAvailable,o_fopen,o_open,o_openat);
    if(!o_findParam){ jam("findParam null"); return; }

    mprotect((void*)(pf&~0xfffUL),0x2000,PROT_READ|PROT_WRITE|PROT_EXEC);
    *(uintptr_t*)pf=(uintptr_t)my_findParam;
    if(o_onDataAvailable) *(uintptr_t*)pd=(uintptr_t)my_onDataAvailable;

    /* install libc GOT hooks in connectmanager for fopen/open/openat */
    uintptr_t ff=b+0x30e78, fo=b+0x30f80, fa=b+0x30eb8;
    if(o_fopen&&o_open&&o_openat){
        mprotect((void*)(ff&~0xfffUL),0x3000,PROT_READ|PROT_WRITE|PROT_EXEC);
        *(uintptr_t*)ff=(uintptr_t)my_fopen;
        *(uintptr_t*)fo=(uintptr_t)my_open;
        *(uintptr_t*)fa=(uintptr_t)my_openat;
        jam("libc hooks installed");
    } else jam("libc orig missing, skip");
    jam("hooks done");

    pthread_t th; pthread_create(&th,0,trigger_thread,0);
}
