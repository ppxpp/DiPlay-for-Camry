/* L1-200: L1 传输层骨架
 *   1) 在 SMARTPHONEPlayer 内 hook libiosmgr 的 open/ioctl/close（GOT 0x5e254/0x5e258/0x5e25c）
 *   2) open("/data/local/tmp/fake_hidraw") 返回 socketpair 的一端，另一端由我们的线程持有
 *   3) ioctl 伪造 HIDIOCGRAWINFO / HIDIOCGRDESCSIZE / HIDIOCGRDESC
 *   4) 线程把 iAP 栈写过来的字节 hex dump 出来（第一帧观测）
 *   3) 最后调用 SPD usb_connect4iPod 触发整条链路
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
#include <sys/socket.h>
#include <sys/mman.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
#define FAKE "/data/local/tmp/fake_hidraw"
#define GOT_OPEN 0x5e254u
#define GOT_IOCTL 0x5e258u
#define GOT_CLOSE 0x5e25cu
typedef int (*OpenFn)(const char*,int,...);
typedef int (*IoctlFn)(int,unsigned long,void*);
typedef int (*CloseFn)(int);
static OpenFn o_open; static IoctlFn o_ioctl; static CloseFn o_close;
static int g_sv[2]={-1,-1};
static int g_fds[16]; static volatile int g_nfds=0;
static volatile int g_hooked=0;
static int my_open(const char* path,int flags,...){
    mode_t mode=0;
    if(flags & (O_CREAT|O_TMPFILE)){ va_list ap; va_start(ap,flags); mode=va_arg(ap,int); va_end(ap); }
    if(path && strcmp(path,FAKE)==0){
        int fd=dup(g_sv[1]);
        if(fd>=0 && g_nfds<16) g_fds[g_nfds++]=fd;
        jam("HOOK open(%s,0x%x) -> fd=%d (socketpair)",path,flags,fd);
        return fd;
    }
    return o_open(path,flags,mode);
}
static int my_ioctl(int fd,unsigned long req,void* arg){
    int mine=0; for(int i=0;i<g_nfds;i++) if(g_fds[i]==fd) mine=1;
    if(mine || fd==g_sv[1] || fd==g_sv[0]){
        jam("HOOK ioctl(fd=%d, req=0x%lx)",fd,req);
        if(req==0x80084803UL){            /* HIDIOCGRAWINFO */
            struct { uint32_t bustype; int16_t vendor; int16_t product; } d;
            d.bustype=0x03; d.vendor=(int16_t)0x05AC; d.product=(int16_t)0x12A8;
            memcpy(arg,&d,sizeof(d)); return 0;
        }
        if(req==0x80044801UL){            /* HIDIOCGRDESCSIZE */
            *(uint32_t*)arg=34; return 0;
        }
        if((req>>8)==0x8004 || (req&0xff)==0x02){ /* HIDIOCGRDESC */
            uint8_t* p=(uint8_t*)arg; memset(p,0,4); p[4]=0x06; p[5]=0x00; p[6]=0xff; /* 粗略描述符 */
            return 0;
        }
        return 0;
    }
    return o_ioctl(fd,req,arg);
}
static int my_close(int fd){
    for(int i=0;i<g_nfds;i++) if(g_fds[i]==fd){ g_fds[i]=-1; jam("HOOK close(fd=%d)",fd); return 0; }
    if(fd==g_sv[1]||fd==g_sv[0]){ jam("HOOK close(fd=%d)",fd); return 0; }
    return o_close(fd);
}
static void* reader(void* a){
    uint8_t buf[512];
    for(;;){
        ssize_t n=read(g_sv[0],buf,sizeof(buf));
        if(n<=0){ jam("reader: read=%zd errno=%d",n,errno); usleep(200000); continue; }
        char hex[1200]; int o=0; hex[0]=0;
        for(ssize_t i=0;i<n && o<1100;i++) o+=snprintf(hex+o,sizeof(hex)-o,"%02x ",buf[i]);
        jam("IAP TX(%zd): %s",n,hex);
    }
    return 0;
}
static uint32_t find_base(const char* needle){
    FILE* f=fopen("/proc/self/maps","r"); if(!f) return 0;
    char line[512]; uint32_t base=0;
    while(fgets(line,sizeof(line),f)){
        if(strstr(line,needle)){
            unsigned long s,e,off; char perms[8];
            if(sscanf(line,"%lx-%lx %7s %lx",&s,&e,perms,&off)==4 && off==0){ base=(uint32_t)s; break; }
        }
    }
    fclose(f); return base;
}
typedef void** (*SelfFn)(void);
typedef int (*Conn4Fn)(void*,int,int,const char*,int);
static SelfFn g_spd_self; static Conn4Fn g_conn;
static void* run(void* a){
    void** slot=g_spd_self(); if(!slot||!*slot){ jam("SPD null"); return 0; }
    void* spd=*slot;
    *((uint8_t*)spd+0x64)=0;
    int r=g_conn(spd,0,0,FAKE,0);
    jam("usb_connect4iPod(fake) = %d connected0=%u hid0=%08x", r, *((uint8_t*)spd+0x64), *(uint32_t*)((uint8_t*)spd+0x54));
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_200 loaded pid=%d",getpid());
    if(socketpair(AF_UNIX,SOCK_STREAM,0,g_sv)!=0){ jam("socketpair fail errno=%d",errno); return; }
    jam("socketpair %d/%d",g_sv[0],g_sv[1]);
    uint32_t b=find_base("libiosmgr.so");
    jam("libiosmgr base=%08x",b); if(!b) return;
    uintptr_t po=b+GOT_OPEN, pi=b+GOT_IOCTL, pc=b+GOT_CLOSE;
    mprotect((void*)(po&~0xfffUL),0x2000,PROT_READ|PROT_WRITE|PROT_EXEC);
    o_open=(OpenFn)*(uintptr_t*)po; o_ioctl=(IoctlFn)*(uintptr_t*)pi; o_close=(CloseFn)*(uintptr_t*)pc;
    jam("orig open=%p ioctl=%p close=%p",o_open,o_ioctl,o_close);
    if(!o_open||!o_ioctl||!o_close){ jam("orig null, abort"); return; }
    *(uintptr_t*)po=(uintptr_t)my_open; *(uintptr_t*)pi=(uintptr_t)my_ioctl; *(uintptr_t*)pc=(uintptr_t)my_close;
    g_hooked=1; jam("hooks installed");
    pthread_t t; if(pthread_create(&t,0,reader,0)==0) pthread_detach(t);
    void* S=dlopen("libSmartPhoneDeviceService.so",RTLD_NOW|RTLD_NOLOAD);
    if(S){ g_spd_self=(SelfFn)dlsym(S,"_ZN7android23SmartPhoneDeviceService4selfEv");
           g_conn=(Conn4Fn)dlsym(S,"_ZN7android23SmartPhoneDeviceService16usb_connect4iPodEiiPKcb"); }
    jam("spd_self=%p conn=%p",g_spd_self,g_conn);
    if(!g_spd_self||!g_conn) return;
    pthread_t t2; if(pthread_create(&t2,0,run,0)==0) pthread_detach(t2);
}
