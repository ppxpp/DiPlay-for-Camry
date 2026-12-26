/* L1-282: 正确 patch connectmanager 的 GOT(open/openat/fopen/opendir)，
 * 记录 USB1 伪事件窗口内所有 /sys 访问，定位需要伪造的节点。 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <dirent.h>
#include <time.h>
#define LOGF "/data/local/tmp/l1_282.log"
#define FAKE_DEVPATH "/devices/soc0/soc/2100000.aips-bus/2184000.usb/ci_hdrc.0/usb1/1-1/1-1:1.0"
static pthread_mutex_t g_lk=PTHREAD_MUTEX_INITIALIZER; static int g_n=0;
static void jam(const char* fmt,...){
    if(g_n>8000) return;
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
typedef DIR* (*OdFn)(const char*);
static FpFn o_fp; static FoFn o_fo; static OpFn o_op; static OaFn o_oa; static OdFn o_od;
static volatile int g_act=0;
static int want(const char* p){ return g_act && p && (strstr(p,"/usb1")||strstr(p,"1-1")||strstr(p,"/usb2")); }
static const char* my_fp(void* s,const char* n){
    if(!n) return o_fp(s,n);
    if(!g_act) return o_fp(s,n);
    if(!strcmp(n,"ACTION")) return "add";
    if(!strcmp(n,"PRODUCT")) return "5ac/12a8/100";
    if(!strcmp(n,"DEVPATH")) return FAKE_DEVPATH;
    if(!strcmp(n,"DEVTYPE")) return "usb_interface";
    if(!strcmp(n,"INTERFACESUM")) return "1";
    if(!strcmp(n,"SUBSYSTEM")) return "usb";
    return o_fp(s,n);
}
static char* rem(const char* p,char* b,size_t n){ const char* k=strstr(p,"/1-1/"); if(!k)return 0; snprintf(b,n,"/data/local/tmp/fakeusb/%s",k+5); return b; }
static FILE* my_fo(const char* p,const char* m){ if(want(p)) jam("fopen %s",p); char b[256]; char* r=rem(p,b,sizeof b); return o_fo(r?r:p,m); }
static int my_op(const char* p,int f,...){ va_list ap; va_start(ap,f); int d=va_arg(ap,int); va_end(ap);
  if(want(p)) jam("open %s",p); char b[256]; char* r=rem(p,b,sizeof b); return o_op(r?r:p,f,d); }
static int my_oa(int fd,const char* p,int f,...){ va_list ap; va_start(ap,f); int d=va_arg(ap,int); va_end(ap);
  if(want(p)) jam("openat %s",p); char b[256]; char* r=rem(p,b,sizeof b); return o_oa(fd,r?r:p,f,d); }
static DIR* my_od(const char* p){ if(want(p)) jam("opendir %s",p); return o_od(p); }
static const char* kT[]={"/sys/class/net/lo/uevent",0};
static uint32_t mstart(const char* n){ FILE* f=fopen("/proc/self/maps","r"); if(!f)return 0; char l[512]; uint32_t bb=0xffffffffu;
  while(fgets(l,sizeof l,f)){ if(!strstr(l,n))continue; unsigned long a,b,o; char p[8];
    if(sscanf(l,"%lx-%lx %7s %lx",&a,&b,p,&o)!=4)continue; if(a<bb)bb=(uint32_t)a; } fclose(f); return bb==0xffffffffu?0:bb; }
static void fire(void){ for(int i=0;kT[i];i++){ int fd=open(kT[i],O_WRONLY); if(fd>=0){ write(fd,"add",3); close(fd); return; } } }
static void* run(void* x){ sleep(2); g_act=1; jam("=== USB1 add x2 (window 27s) ===");
  for(int i=0;i<2;i++){ fire(); usleep(700000); }
  sleep(25); g_act=0; jam("=== window closed ==="); return 0; }
__attribute__((constructor)) void init(void){
    jam("=== l1_282 loaded pid=%d",getpid());
    uint32_t b=mstart("/system/bin/connectmanager"); if(!b){jam("no base");return;}
    o_fp=(FpFn)dlsym(RTLD_DEFAULT,"_ZN12NetlinkEvent9findParamEPKc");
    if(!o_fp) o_fp=(FpFn)*(uintptr_t*)(b+0x30e50);
    o_fo=(FoFn)dlsym(RTLD_DEFAULT,"fopen"); o_op=(OpFn)dlsym(RTLD_DEFAULT,"open");
    o_oa=(OaFn)dlsym(RTLD_DEFAULT,"openat"); o_od=(OdFn)dlsym(RTLD_DEFAULT,"opendir");
    if(!o_fp||!o_fo||!o_op||!o_oa){ jam("missing syms"); return; }
    uintptr_t pf=b+0x30e50, ff=b+0x30e78, fa=b+0x30eb8, fo=b+0x30f80, od=b+0x30eac;
    mprotect((void*)((pf&~0xfffUL)),0x3000,PROT_READ|PROT_WRITE|PROT_EXEC);
    *(uintptr_t*)pf=(uintptr_t)my_fp; *(uintptr_t*)ff=(uintptr_t)my_fo;
    *(uintptr_t*)fa=(uintptr_t)my_oa; *(uintptr_t*)fo=(uintptr_t)my_op; *(uintptr_t*)od=(uintptr_t)my_od;
    jam("hooks ready base=%08x",b);
    pthread_t t; pthread_create(&t,0,run,0);
}
