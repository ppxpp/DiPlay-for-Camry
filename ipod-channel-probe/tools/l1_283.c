/* L1-283: 按真实 USB 枚举顺序在 USB1 上伪造：
 *   phase0: add 设备级  DEVPATH=.../usb1/1-1        DEVTYPE=usb_device
 *   phase1: add 接口级  DEVPATH=.../usb1/1-1/1-1:1.0 DEVTYPE=usb_interface
 * 每相重复 3 次，间隔 300ms；观察 connectmanager→SMP→sysd 反应。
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
#define LOGF "/data/local/tmp/l1_283.log"
static pthread_mutex_t g_lk=PTHREAD_MUTEX_INITIALIZER; static int g_n=0;
static void jam(const char* fmt,...){
    if(g_n>3000) return; FILE* f=fopen(LOGF,"a"); if(!f) return;
    pthread_mutex_lock(&g_lk); struct timespec ts; clock_gettime(CLOCK_MONOTONIC,&ts);
    fprintf(f,"[%ld.%03ld] ",(long)ts.tv_sec,ts.tv_nsec/1000000);
    va_list ap; va_start(ap,fmt); vfprintf(f,fmt,ap); va_end(ap);
    fputc('\n',f); g_n++; pthread_mutex_unlock(&g_lk); fclose(f);
}
typedef const char* (*FpFn)(void*,const char*);
static FpFn o_fp; static volatile int g_act=0,g_ph=0,g_dn=0;
static const char* DEV_DP="/devices/soc0/soc/2100000.aips-bus/2184000.usb/ci_hdrc.0/usb1/1-1";
static const char* IF_DP ="/devices/soc0/soc/2100000.aips-bus/2184000.usb/ci_hdrc.0/usb1/1-1/1-1:1.0";
static const char* my_fp(void* s,const char* n){
    if(!n) return o_fp(s,n);
    if(!g_act) return o_fp(s,n);
    if(!strcmp(n,"ACTION")) return "add";
    if(!strcmp(n,"PRODUCT")) return "5ac/12a8/100";
    if(!strcmp(n,"DEVPATH")) return g_ph?IF_DP:DEV_DP;
    if(!strcmp(n,"DEVTYPE")) return g_ph?"usb_interface":"usb_device";
    if(!strcmp(n,"INTERFACESUM")) return "1";
    if(!strcmp(n,"SUBSYSTEM")) return "usb";
    if(!strcmp(n,"INTERFACE")) return "3/0/0";
    if(!strcmp(n,"DEVNAME")){ int k=__sync_fetch_and_add(&g_dn,1); return (k&1)?"hidraw0":"snd/pcmC4D0c"; }
    return o_fp(s,n);
}
static const char* kT[]={"/sys/class/net/lo/uevent",0};
static uint32_t mstart(const char* n){ FILE* f=fopen("/proc/self/maps","r"); if(!f)return 0; char l[512]; uint32_t bb=0xffffffffu;
  while(fgets(l,sizeof l,f)){ if(!strstr(l,n))continue; unsigned long a,b,o; char p[8];
   if(sscanf(l,"%lx-%lx %7s %lx",&a,&b,p,&o)!=4)continue; if(a<bb)bb=(uint32_t)a; } fclose(f); return bb==0xffffffffu?0:bb; }
static void fire(void){ for(int i=0;kT[i];i++){ int fd=open(kT[i],O_WRONLY); if(fd>=0){ write(fd,"add",3); close(fd); return; } } }
static void* run(void* x){
    sleep(1); g_act=1;
    g_ph=0; jam("=== phase0 device-level x3 ===");
    for(int i=0;i<3;i++){ fire(); usleep(300000); }
    usleep(500000);
    g_ph=1; g_dn=0; jam("=== phase1 interface-level x3 ===");
    for(int i=0;i<3;i++){ fire(); usleep(300000); }
    jam("done dn=%d",g_dn);
    sleep(15); g_act=0; jam("=== closed ===");
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_283 loaded pid=%d",getpid());
    uint32_t b=mstart("/system/bin/connectmanager"); if(!b){jam("no base");return;}
    o_fp=(FpFn)dlsym(RTLD_DEFAULT,"_ZN12NetlinkEvent9findParamEPKc");
    uintptr_t pf=b+0x30e50;
    if(!o_fp) o_fp=(FpFn)*(uintptr_t*)pf;
    if(!o_fp){jam("no sym");return;}
    mprotect((void*)(pf&~0xfffUL),0x2000,PROT_READ|PROT_WRITE|PROT_EXEC);
    *(uintptr_t*)pf=(uintptr_t)my_fp; jam("hooks ready");
    pthread_t t; pthread_create(&t,0,run,0);
}
