/* L1-277: connectmanager 持续伪造 iPod（20轮，每轮重置DEVNAME），观察 203 是否保持 */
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
#define LOGF "/data/local/tmp/l1_277.log"
#define FAKE_DEVPATH "/devices/soc0/soc/2100000.aips-bus/2184200.usb/ci_hdrc.1/usb2/2-1/2-1.1/2-1.1:1.0"
static pthread_mutex_t g_lk=PTHREAD_MUTEX_INITIALIZER; static int g_n=0;
static void jam(const char* fmt,...){
    if(g_n>3000) return;
    FILE* f=fopen(LOGF,"a"); if(!f) return;
    pthread_mutex_lock(&g_lk);
    struct timespec ts; clock_gettime(CLOCK_MONOTONIC,&ts);
    fprintf(f,"[%ld.%03ld] ",(long)ts.tv_sec,ts.tv_nsec/1000000);
    va_list ap; va_start(ap,fmt); vfprintf(f,fmt,ap); va_end(ap);
    fputc('\n',f); g_n++; pthread_mutex_unlock(&g_lk); fclose(f);
}
typedef const char* (*FindParamFn)(void*,const char*);
typedef void (*OnDataAvailFn)(void*,void*);
typedef FILE* (*FopenFn)(const char*,const char*);
typedef int (*OpenFn)(const char*,int,...);
typedef int (*OpenatFn)(int,const char*,int,...);
static FindParamFn o_fp; static OnDataAvailFn o_od;
static FopenFn o_fopen; static OpenFn o_open; static OpenatFn o_openat;
static volatile int g_devname_n=0, g_active=1, g_evt=0;
static const char* my_fp(void* self,const char* name){
    if(!name) return o_fp(self,name);
    if(!g_active) return o_fp(self,name);
    int act=-1; if(self) act=*(int*)((char*)self+0xc);
    if(!strcmp(name,"PRODUCT")) return "5ac/12a8/100";
    if(!strcmp(name,"DEVPATH")) return FAKE_DEVPATH;
    if(!strcmp(name,"DEVTYPE")) return "usb_device";
    if(!strcmp(name,"INTERFACESUM")) return "1";
    if(!strcmp(name,"ACTION")) return "add";
    if(!strcmp(name,"SUBSYSTEM")) return "usb";
    if(!strcmp(name,"DEVNAME")){
        int n=__sync_fetch_and_add(&g_devname_n,1);
        return (n&1)?"hidraw0":"snd/pcmC0D0c";
    }
    return o_fp(self,name);
}
static void my_od(void* self,void* cl){ if(g_active){__sync_fetch_and_add(&g_evt,1);} if(o_od) o_od(self,cl); }
static char* remap(const char* p,char* buf,size_t n){
    const char* k=strstr(p,"/2-1.1/"); if(!k) return 0;
    snprintf(buf,n,"/data/local/tmp/fakeusb/%s",k+strlen("/2-1.1/")); return buf;
}
static FILE* my_fopen(const char* p,const char* m){ char b[256]; char* r=remap(p,b,sizeof b); return o_fopen(r?r:p,m); }
static int my_open(const char* p,int fl,...){ mode_t md=0; va_list ap; va_start(ap,fl); md=va_arg(ap,int); va_end(ap); char b[256]; char* r=remap(p,b,sizeof b); return o_open(r?r:p,fl,md); }
static int my_openat(int d,const char* p,int fl,...){ mode_t md=0; va_list ap; va_start(ap,fl); md=va_arg(ap,int); va_end(ap); char b[256]; char* r=remap(p,b,sizeof b); return o_openat(d,r?r:p,fl,md); }
static const char* kT[]={"/sys/bus/usb/devices/2-1.1:1.0/uevent","/sys/class/net/lo/uevent",0};
static uint32_t map_start(const char* n){
    FILE* f=fopen("/proc/self/maps","r"); if(!f) return 0;
    char l[512]; uint32_t bb=0xffffffffu;
    while(fgets(l,sizeof l,f)){ if(!strstr(l,n))continue; unsigned long a,b,o; char p[8];
        if(sscanf(l,"%lx-%lx %7s %lx",&a,&b,p,&o)!=4)continue; if(a<bb)bb=(uint32_t)a; }
    fclose(f); return bb==0xffffffffu?0:bb;
}
static void* trig(void* a){
    sleep(2);
    for(int r=0;r<20;r++){
        g_devname_n=0;
        for(int k=0;k<3;k++){
            for(int i=0;kT[i];i++){ int fd=open(kT[i],O_WRONLY); if(fd>=0){ write(fd,"add",3); close(fd); break; } }
            usleep(300000);
        }
        jam("round %d evt=%d devname_n=%d", r, g_evt, g_devname_n);
        sleep(2);
    }
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_277 loaded pid=%d",getpid());
    uint32_t b=map_start("/system/bin/connectmanager"); jam("base=%08x",b); if(!b)return;
    void* hs=dlopen("libsysutils.so",RTLD_NOW);
    o_fp=(FindParamFn)dlsym(hs,"_ZN12NetlinkEvent9findParamEPKc");
    o_od=(OnDataAvailFn)dlsym(hs,"_ZN15NetlinkListener15onDataAvailableEP12SocketClient");
    o_fopen=(FopenFn)dlsym(RTLD_DEFAULT,"fopen"); o_open=(OpenFn)dlsym(RTLD_DEFAULT,"open"); o_openat=(OpenatFn)dlsym(RTLD_DEFAULT,"openat");
    uintptr_t pf=b+0x30e50, pd=b+0x30e20;
    if(!o_fp) o_fp=(FindParamFn)*(uintptr_t*)pf;
    if(!o_od) o_od=(OnDataAvailFn)*(uintptr_t*)pd;
    if(!o_fp){jam("no fp");return;}
    mprotect((void*)(pf&~0xfffUL),0x2000,PROT_READ|PROT_WRITE|PROT_EXEC);
    *(uintptr_t*)pf=(uintptr_t)my_fp;
    if(o_od) *(uintptr_t*)pd=(uintptr_t)my_od;
    uintptr_t ff=b+0x30e78, fo=b+0x30f80, fa=b+0x30eb8;
    if(o_fopen&&o_open&&o_openat){ mprotect((void*)(ff&~0xfffUL),0x3000,PROT_READ|PROT_WRITE|PROT_EXEC);
        *(uintptr_t*)ff=(uintptr_t)my_fopen; *(uintptr_t*)fo=(uintptr_t)my_open; *(uintptr_t*)fa=(uintptr_t)my_openat; }
    jam("hooks ready");
    pthread_t t; pthread_create(&t,0,trig,0);
}
