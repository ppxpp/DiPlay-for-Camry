/* L1-280: 在【正确的 iPod 端口 USB1/1-1】上伪造 Apple 接入
 * 真机日志(dmesg)证据: iPhone 枚举在 usb-ci_hdrc.0-1 => DEVPATH 属于
 *   /devices/soc0/soc/2100000.aips-bus/2184000.usb/ci_hdrc.0/usb1/1-1/...
 * 之前 l1_278 一直伪造在 USB2/2-1.1(那是 CDC-Ether 手机)，parser 处于 Android 态，
 * 永远走不到 parseUSBUndefined 的 Apple 判定。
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
#define LOGF "/data/local/tmp/l1_280.log"
#define ATTR "/1-1/"
#define FAKE_DEVPATH "/devices/soc0/soc/2100000.aips-bus/2184000.usb/ci_hdrc.0/usb1/1-1/1-1:1.0"
static pthread_mutex_t g_lk=PTHREAD_MUTEX_INITIALIZER; static int g_n=0;
static void jam(const char* fmt,...){
    if(g_n>4000) return;
    FILE* f=fopen(LOGF,"a"); if(!f) return;
    pthread_mutex_lock(&g_lk);
    struct timespec ts; clock_gettime(CLOCK_MONOTONIC,&ts);
    fprintf(f,"[%ld.%03ld] ",(long)ts.tv_sec,ts.tv_nsec/1000000);
    va_list ap; va_start(ap,fmt); vfprintf(f,fmt,ap); va_end(ap);
    fputc('\n',f); g_n++; pthread_mutex_unlock(&g_lk); fclose(f);
}
typedef const char* (*FpFn)(void*,const char*);
typedef FILE* (*FoFn)(const char*,const char*);
typedef int (*OpFn)(const char*,int,...);
typedef int (*OaFn)(int,const char*,int,...);
static FpFn o_fp; static FoFn o_fo; static OpFn o_op; static OaFn o_oa;
static volatile int g_act=0, g_dn=0;
static const char* my_fp(void* s,const char* n){
    if(!n) return o_fp(s,n);
    if(!g_act) return o_fp(s,n);
    if(!strcmp(n,"ACTION")) return "add";
    if(!strcmp(n,"PRODUCT")) return "5ac/12a8/100";
    if(!strcmp(n,"DEVPATH")) return FAKE_DEVPATH;
    if(!strcmp(n,"DEVTYPE")) return "usb_interface";
    if(!strcmp(n,"INTERFACESUM")) return "1";
    if(!strcmp(n,"SUBSYSTEM")) return "usb";
    if(!strcmp(n,"INTERFACE")) return "3/0/0";
    if(!strcmp(n,"MODALIAS")) return "usb:v05ACp12A8d0100icFFisc01ip01";
    if(!strcmp(n,"DEVNAME")){ int k=__sync_fetch_and_add(&g_dn,1); return (k&1)?"hidraw0":"snd/pcmC4D0c"; }
    return o_fp(s,n);
}
static char* rem(const char* p,char* b,size_t n){ const char* k=strstr(p,ATTR); if(!k)return 0; snprintf(b,n,"/data/local/tmp/fakeusb/%s",k+strlen(ATTR)); return b; }
static FILE* my_fo(const char* p,const char* m){ if(g_act&&p&&strstr(p,ATTR)) jam("  fopen %s",p); char b[256]; char* r=rem(p,b,sizeof b); return o_fo(r?r:p,m); }
static int my_op(const char* p,int f,...){ mode_t d=0; va_list ap; va_start(ap,f); d=va_arg(ap,int); va_end(ap); char b[256]; char* r=rem(p,b,sizeof b); return o_op(r?r:p,f,d); }
static int my_oa(int fd,const char* p,int f,...){ mode_t d=0; va_list ap; va_start(ap,f); d=va_arg(ap,int); va_end(ap); char b[256]; char* r=rem(p,b,sizeof b); return o_oa(fd,r?r:p,f,d); }
static const char* kT[]={"/sys/class/net/lo/uevent","/sys/bus/usb/devices/2-1.1:1.0/uevent",0};
static uint32_t mstart(const char* n){
    FILE* f=fopen("/proc/self/maps","r"); if(!f)return 0; char l[512]; uint32_t bb=0xffffffffu;
    while(fgets(l,sizeof l,f)){ if(!strstr(l,n))continue; unsigned long a,b,o; char p[8];
        if(sscanf(l,"%lx-%lx %7s %lx",&a,&b,p,&o)!=4)continue; if(a<bb)bb=(uint32_t)a; }
    fclose(f); return bb==0xffffffffu?0:bb;
}
static void fire(void){ for(int i=0;kT[i];i++){ int fd=open(kT[i],O_WRONLY); if(fd>=0){ int r=write(fd,"add",3); close(fd); jam("  fire %s r=%d",kT[i],r); return; } } }
static void* run(void* x){
    sleep(2);
    g_act=1;
    jam("=== USB1/1-1 add 5ac x4 ===");
    for(int i=0;i<4;i++){ fire(); usleep(500000); }
    jam("done dn=%d",g_dn);
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_280 loaded pid=%d",getpid());
    uint32_t b=mstart("/system/bin/connectmanager"); jam("base=%08x",b); if(!b)return;
    void* hs=dlopen("libsysutils.so",RTLD_NOW);
    o_fp=(FpFn)dlsym(hs,"_ZN12NetlinkEvent9findParamEPKc");
    o_fo=(FoFn)dlsym(RTLD_DEFAULT,"fopen"); o_op=(OpFn)dlsym(RTLD_DEFAULT,"open"); o_oa=(OaFn)dlsym(RTLD_DEFAULT,"openat");
    uintptr_t pf=b+0x30e50;
    if(!o_fp) o_fp=(FpFn)*(uintptr_t*)pf;
    if(!o_fp){jam("no fp");return;}
    mprotect((void*)(pf&~0xfffUL),0x2000,PROT_READ|PROT_WRITE|PROT_EXEC);
    *(uintptr_t*)pf=(uintptr_t)my_fp;
    uintptr_t ff=b+0x30e78, fo=b+0x30f80, fa=b+0x30eb8;
    if(o_fo&&o_op&&o_oa){ mprotect((void*)(ff&~0xfffUL),0x3000,PROT_READ|PROT_WRITE|PROT_EXEC);
        *(uintptr_t*)ff=(uintptr_t)my_fo; *(uintptr_t*)fo=(uintptr_t)my_op; *(uintptr_t*)fa=(uintptr_t)my_oa; }
    jam("hooks ready");
    pthread_t t; pthread_create(&t,0,run,0);
}
