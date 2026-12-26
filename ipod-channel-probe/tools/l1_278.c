/* L1-278: 两阶段伪造 —— 先 remove 305a(Android)，再 add 05ac(Apple)
 * 阶段0: ACTION=remove, PRODUCT=305a/1406/100  (让 parser 回到非就绪态)
 * 阶段1: ACTION=add,    PRODUCT=5ac/12a8/100   (走 Apple 判定)
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <time.h>
#define LOGF "/data/local/tmp/l1_278.log"
#define ATTR "/2-1.1/"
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
typedef const char* (*FpFn)(void*,const char*);
typedef void (*OdFn)(void*,void*);
typedef FILE* (*FoFn)(const char*,const char*);
typedef int (*OpFn)(const char*,int,...);
typedef int (*OaFn)(int,const char*,int,...);
static FpFn o_fp; static OdFn o_od; static FoFn o_fo; static OpFn o_op; static OaFn o_oa;
static volatile int g_phase=0, g_dn=0, g_act=1;
static const char* my_fp(void* s,const char* n){
    if(!n) return o_fp(s,n);
    if(!g_act) return o_fp(s,n);
    int a=-1; if(s) a=*(int*)((char*)s+0xc);
    if(!strcmp(n,"ACTION")){
        const char* v=g_phase==0?"remove":"add";
        jam("  ACTION->%s",v); return v;
    }
    if(!strcmp(n,"PRODUCT")){
        const char* v=g_phase==0?"305a/1406/100":"5ac/12a8/100";
        jam("  PRODUCT->%s",v); return v;
    }
    if(!strcmp(n,"DEVPATH")) return FAKE_DEVPATH;
    if(!strcmp(n,"DEVTYPE")) return "usb_device";
    if(!strcmp(n,"INTERFACESUM")) return "1";
    if(!strcmp(n,"SUBSYSTEM")) return "usb";
    if(!strcmp(n,"DEVNAME")){ int k=__sync_fetch_and_add(&g_dn,1); return (k&1)?"hidraw0":"snd/pcmC0D0c"; }
    return o_fp(s,n);
}
static void my_od(void* s,void* c){ if(g_act) __sync_fetch_and_add(&g_dn,0); if(o_od) o_od(s,c); }
static char* rem(const char* p,char* b,size_t n){ const char* k=strstr(p,ATTR); if(!k)return 0; snprintf(b,n,"/data/local/tmp/fakeusb/%s",k+strlen(ATTR)); return b; }
static FILE* my_fo(const char* p,const char* m){ char b[256]; char* r=rem(p,b,sizeof b); return o_fo(r?r:p,m); }
static int my_op(const char* p,int f,...){ mode_t d=0; va_list ap; va_start(ap,f); d=va_arg(ap,int); va_end(ap); char b[256]; char* r=rem(p,b,sizeof b); return o_op(r?r:p,f,d); }
static int my_oa(int fd,const char* p,int f,...){ mode_t d=0; va_list ap; va_start(ap,f); d=va_arg(ap,int); va_end(ap); char b[256]; char* r=rem(p,b,sizeof b); return o_oa(fd,r?r:p,f,d); }
static const char* kT[]={"/sys/bus/usb/devices/2-1.1:1.0/uevent","/sys/class/net/lo/uevent",0};
static uint32_t mstart(const char* n){
    FILE* f=fopen("/proc/self/maps","r"); if(!f)return 0; char l[512]; uint32_t bb=0xffffffffu;
    while(fgets(l,sizeof l,f)){ if(!strstr(l,n))continue; unsigned long a,b,o; char p[8];
        if(sscanf(l,"%lx-%lx %7s %lx",&a,&b,p,&o)!=4)continue; if(a<bb)bb=(uint32_t)a; }
    fclose(f); return bb==0xffffffffu?0:bb;
}
static void fire(void){ for(int i=0;kT[i];i++){ int fd=open(kT[i],O_WRONLY); if(fd>=0){ write(fd,"add",3); close(fd); return; } } }
static void* run(void* x){
    sleep(2);
    g_phase=0; jam("=== PHASE0 remove 305a ===");
    for(int i=0;i<2;i++){ fire(); usleep(400000); }
    sleep(1);
    g_phase=1; g_dn=0; jam("=== PHASE1 add 5ac ===");
    for(int i=0;i<4;i++){ fire(); usleep(400000); }
    jam("done phase=%d dn=%d",g_phase,g_dn);
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_278 loaded pid=%d",getpid());
    uint32_t b=mstart("/system/bin/connectmanager"); jam("base=%08x",b); if(!b)return;
    void* hs=dlopen("libsysutils.so",RTLD_NOW);
    o_fp=(FpFn)dlsym(hs,"_ZN12NetlinkEvent9findParamEPKc");
    o_od=(OdFn)dlsym(hs,"_ZN15NetlinkListener15onDataAvailableEP12SocketClient");
    o_fo=(FoFn)dlsym(RTLD_DEFAULT,"fopen"); o_op=(OpFn)dlsym(RTLD_DEFAULT,"open"); o_oa=(OaFn)dlsym(RTLD_DEFAULT,"openat");
    uintptr_t pf=b+0x30e50, pd=b+0x30e20;
    if(!o_fp) o_fp=(FpFn)*(uintptr_t*)pf;
    if(!o_od) o_od=(OdFn)*(uintptr_t*)pd;
    if(!o_fp){jam("no fp");return;}
    mprotect((void*)(pf&~0xfffUL),0x2000,PROT_READ|PROT_WRITE|PROT_EXEC);
    *(uintptr_t*)pf=(uintptr_t)my_fp;
    if(o_od) *(uintptr_t*)pd=(uintptr_t)my_od;
    uintptr_t ff=b+0x30e78, fo=b+0x30f80, fa=b+0x30eb8;
    if(o_fo&&o_op&&o_oa){ mprotect((void*)(ff&~0xfffUL),0x3000,PROT_READ|PROT_WRITE|PROT_EXEC);
        *(uintptr_t*)ff=(uintptr_t)my_fo; *(uintptr_t*)fo=(uintptr_t)my_op; *(uintptr_t*)fa=(uintptr_t)my_oa; }
    jam("hooks ready");
    pthread_t t; pthread_create(&t,0,run,0);
}
