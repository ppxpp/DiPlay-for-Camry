/* L1-205: 装好 libiosmgr 的 open/ioctl/close hook 后，直接调
 * usbliAPSetConnectType(type, hidPath, 1, cardNo)（libiPodiAP1_dio），
 * 看它是否会驱动 transport 去 open(x) 我们的 fake_hidraw。
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <errno.h>
#include <sys/socket.h>
#include <pthread.h>
#include <sys/mman.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
#define FAKE "/data/local/tmp/fake_hidraw"
typedef int (*OpenFn)(const char*,int,...);
typedef int (*IoctlFn)(int,unsigned long,void*);
typedef int (*CloseFn)(int);
static OpenFn o_open; static IoctlFn o_ioctl; static CloseFn o_close;
static int g_sv[2]={-1,-1}; static int g_fds[16]; static volatile int g_nfds=0;
static int my_open(const char* path,int flags,...){
    if(path && strcmp(path,FAKE)==0){ int fd=dup(g_sv[1]); if(fd>=0&&g_nfds<16) g_fds[g_nfds++]=fd;
        jam("HOOK open(%s,0x%x) -> %d",path,flags,fd); return fd; }
    return o_open(path,flags,0);
}
static int my_ioctl(int fd,unsigned long req,void* arg){
    int mine=0; for(int i=0;i<g_nfds;i++) if(g_fds[i]==fd) mine=1;
    if(mine||fd==g_sv[1]||fd==g_sv[0]){
        jam("HOOK ioctl(fd=%d,req=0x%lx)",fd,req);
        if(req==0x80084803UL){ struct{uint32_t b;int16_t v,p;} d; d.b=3; d.v=0x05AC; d.p=0x12A8; memcpy(arg,&d,8); return 0; }
        if(req==0x80044801UL){ *(uint32_t*)arg=34; return 0; }
        return 0;
    }
    return o_ioctl(fd,req,arg);
}
static int my_close(int fd){ for(int i=0;i<g_nfds;i++) if(g_fds[i]==fd){ g_fds[i]=-1; jam("HOOK close(%d)",fd); return 0; }
    return o_close(fd); }
static void* reader(void* a){ uint8_t b[512]; for(;;){ ssize_t n=read(g_sv[0],b,sizeof(b)); if(n>0){ char h[1200]; int o=0;h[0]=0; for(ssize_t i=0;i<n&&o<1100;i++) o+=snprintf(h+o,sizeof(h)-o,"%02x ",b[i]); jam("IAP TX(%zd): %s",n,h);} else usleep(200000);} return 0; }
static uint32_t find_base(const char* n){ FILE* f=fopen("/proc/self/maps","r"); if(!f) return 0; char l[512]; uint32_t bb=0;
  while(fgets(l,sizeof(l),f)){ if(strstr(l,n)){ unsigned long s,e,o; char p[8]; if(sscanf(l,"%lx-%lx %7s %lx",&s,&e,p,&o)==4&&o==0){ bb=(uint32_t)s; break; } } } fclose(f); return bb; }
typedef int (*SetTypeFn)(int,const char*,int,int);
__attribute__((constructor)) void init(void){
    jam("=== l1_205 loaded pid=%d",getpid());
    if(socketpair(AF_UNIX,SOCK_STREAM,0,g_sv)!=0){ jam("socketpair fail %d",errno); return; }
    uint32_t b=find_base("libiosmgr.so"); jam("iosmgr base=%08x sv=%d/%d",b,g_sv[0],g_sv[1]); if(!b) return;
    uintptr_t po=b+0x5e254, pi=b+0x5e258, pc=b+0x5e25c;
    mprotect((void*)(po&~0xfffUL),0x2000,PROT_READ|PROT_WRITE|PROT_EXEC);
    o_open=(OpenFn)*(uintptr_t*)po; o_ioctl=(IoctlFn)*(uintptr_t*)pi; o_close=(CloseFn)*(uintptr_t*)pc;
    jam("orig open=%p ioctl=%p close=%p",o_open,o_ioctl,o_close);
    if(!o_open||!o_ioctl||!o_close) return;
    *(uintptr_t*)po=(uintptr_t)my_open; *(uintptr_t*)pi=(uintptr_t)my_ioctl; *(uintptr_t*)pc=(uintptr_t)my_close;
    jam("hooks installed");
    pthread_t t; if(pthread_create(&t,0,reader,0)==0) pthread_detach(t);
    void* A=dlopen("libiPodiAP1_dio.so",RTLD_NOW|RTLD_NOLOAD);
    if(!A) A=dlopen("/system/lib/libiPodiAP1_dio.so",RTLD_NOW);
    jam("libiPodiAP1_dio=%p",A); if(!A) return;
    SetTypeFn f=(SetTypeFn)dlsym(A,"usbliAPSetConnectType");
    jam("usbliAPSetConnectType=%p",f); if(!f) return;
    jam("SetConnectType(0,fake,1,0) = %d", f(0,FAKE,1,0));
    sleep(1);
    jam("SetConnectType(1,fake,1,0) = %d", f(1,FAKE,1,0));
    sleep(1);
    jam("l1_205 done");
}
