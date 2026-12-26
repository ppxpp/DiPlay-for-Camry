/* L1-281: 观察 connectmanager 在 USB1(1-1) 伪 Apple 事件后，
 * 到底去读了哪些 sysfs 路径（access/stat/lstat/open/openat/fopen/opendir）。
 * 只观察不改写返回值；用于确定伪造清单。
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
#include <sys/stat.h>
#include <dirent.h>
#include <time.h>
#define LOGF "/data/local/tmp/l1_281.log"
#define ATTR "/1-1/"
#define FAKE_DEVPATH "/devices/soc0/soc/2100000.aips-bus/2184000.usb/ci_hdrc.0/usb1/1-1/1-1:1.0"
static pthread_mutex_t g_lk=PTHREAD_MUTEX_INITIALIZER; static int g_n=0;
static void jam(const char* fmt,...){
    if(g_n>6000) return;
    FILE* f=fopen(LOGF,"a"); if(!f) return;
    pthread_mutex_lock(&g_lk);
    struct timespec ts; clock_gettime(CLOCK_MONOTONIC,&ts);
    fprintf(f,"[%ld.%03ld] ",(long)ts.tv_sec,ts.tv_nsec/1000000);
    va_list ap; va_start(ap,fmt); vfprintf(f,fmt,ap); va_end(ap);
    fputc('\n',f); g_n++; pthread_mutex_unlock(&g_lk); fclose(f);
}
typedef const char* (*FpFn)(void*,const char*);
typedef int (*AccFn)(const char*,int);
typedef int (*StFn)(const char*,struct stat*);
typedef int (*LoFn)(const char*,char*,size_t);
typedef DIR* (*OdFn)(const char*);
static FpFn o_fp; static AccFn o_acc; static StFn o_stat,o_lstat; static LoFn o_readlink; static OdFn o_opendir;
static volatile int g_act=0;
static int want(const char* p){ return g_act && p && (strstr(p,"/usb1/")||strstr(p,"/1-1")); }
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
    return o_fp(s,n);
}
static int my_acc(const char* p,int m){ int r=o_acc(p,m); if(want(p)) jam("access(%s,%d)=%d",p,m,r); return r; }
static int my_stat(const char* p,struct stat* b){ int r=o_stat(p,b); if(want(p)) jam("stat(%s)=%d",p,r); return r; }
static int my_lstat(const char* p,struct stat* b){ int r=o_lstat(p,b); if(want(p)) jam("lstat(%s)=%d",p,r); return r; }
static ssize_t (*o_readlink)(const char*,char*,size_t);
static ssize_t my_readlink(const char* p,char* b,size_t n){ ssize_t r=o_readlink(p,b,n); if(want(p)) jam("readlink(%s)=%ld",p,(long)r); return r; }
static DIR* my_opendir(const char* p){ DIR* r=o_opendir(p); if(want(p)) jam("opendir(%s)=%p",p,r); return r; }
static const char* kT[]={"/sys/class/net/lo/uevent",0};
static uint32_t mstart(const char* n){
    FILE* f=fopen("/proc/self/maps","r"); if(!f)return 0; char l[512]; uint32_t bb=0xffffffffu;
    while(fgets(l,sizeof l,f)){ if(!strstr(l,n))continue; unsigned long a,b,o; char p[8];
        if(sscanf(l,"%lx-%lx %7s %lx",&a,&b,p,&o)!=4)continue; if(a<bb)bb=(uint32_t)a; }
    fclose(f); return bb==0xffffffffu?0:bb;
}
static void fire(void){ for(int i=0;kT[i];i++){ int fd=open(kT[i],O_WRONLY); if(fd>=0){ write(fd,"add",3); close(fd); return; } } }
static void* run(void* x){
    sleep(2); g_act=1;
    jam("=== USB1 add x2 ===");
    for(int i=0;i<2;i++){ fire(); usleep(600000); }
    sleep(25);
    jam("=== window closed ===");
    g_act=0;
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_281 loaded pid=%d",getpid());
    uint32_t b=mstart("/system/bin/connectmanager"); if(!b)return;
    void* hs=dlopen("libsysutils.so",RTLD_NOW);
    o_fp=(FpFn)dlsym(hs,"_ZN12NetlinkEvent9findParamEPKc");
    o_acc=(AccFn)dlsym(RTLD_DEFAULT,"access");
    o_stat=(StFn)dlsym(RTLD_DEFAULT,"stat");
    o_lstat=(StFn)dlsym(RTLD_DEFAULT,"lstat");
    o_readlink=(LoFn)dlsym(RTLD_DEFAULT,"readlink");
    o_opendir=(OdFn)dlsym(RTLD_DEFAULT,"opendir");
    uintptr_t pf=b+0x30e50;
    if(!o_fp) o_fp=(FpFn)*(uintptr_t*)pf;
    if(!o_fp){jam("no fp");return;}
    mprotect((void*)(pf&~0xfffUL),0x2000,PROT_READ|PROT_WRITE|PROT_EXEC);
    *(uintptr_t*)pf=(uintptr_t)my_fp;
    jam("hooks ready acc=%p stat=%p",o_acc,o_stat);
    pthread_t t; pthread_create(&t,0,run,0);
}
