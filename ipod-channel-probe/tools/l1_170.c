/* L1-170（方案 L1.1 第②步，先"观察"）:
 * 在 SMARTPHONEPlayer 内调用 SmartPhoneDeviceService::usb_connect4iPod(0, cardNo, fakeHidPath, false)
 * fakeHidPath 指向一个 FIFO（/data/local/tmp/fake_hidraw），用来观察 iAP 栈是否会去 open/ioctl/read 它。
 * 目的：拿到下游真实行为日志，再决定 hook 哪几个 syscall / 需要伪造哪些 ioctl。
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#include <sys/stat.h>
#include <fcntl.h>
#include <errno.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef void* (*SelfFn)(void);
typedef int (*Conn4Fn)(void* self,int usbIndex,int cardNo,const char* hidPath,int autoOn);
static SelfFn g_self; static Conn4Fn g_conn;
static void ensure_path(void){
    unlink("/data/local/tmp/fake_hidraw");
    int r=mknod("/data/local/tmp/fake_hidraw", S_IFIFO|0666, 0);
    jam("mknod fifo -> %d errno=%d", r, errno);
    if(r!=0){
        int fd=open("/data/local/tmp/fake_hidraw", O_CREAT|O_RDWR, 0666);
        jam("creat fallback fd=%d errno=%d", fd, errno);
        if(fd>=0) close(fd);
    }
}
static void* run(void* a){
    ensure_path();
    void* spd=g_self();
    jam("SPD self=%p", spd);
    if(!spd){ jam("SPD null"); return 0; }
    jam("-> usb_connect4iPod(0, cardNo=%s, path=%s, autoOn=0)", (const char*)a, "/data/local/tmp/fake_hidraw");
    int r=g_conn(spd,0,0,"/data/local/tmp/fake_hidraw",0);
    jam("<- usb_connect4iPod = %d", r);
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_170 loaded pid=%d",getpid());
    void* S=dlopen("libSmartPhoneDeviceService.so",RTLD_NOW|RTLD_NOLOAD);
    if(!S) S=dlopen("/system/lib/libSmartPhoneDeviceService.so",RTLD_NOW);
    jam("SPDlib=%p",S); if(!S) return;
    g_self=(SelfFn)dlsym(S,"_ZN7android23SmartPhoneDeviceService4selfEv");
    g_conn=(Conn4Fn)dlsym(S,"_ZN7android23SmartPhoneDeviceService16usb_connect4iPodEiiPKcb");
    jam("self=%p conn4=%p",g_self,g_conn);
    if(!g_self||!g_conn) return;
    pthread_t t; if(pthread_create(&t,0,run,(void*)"0")==0) pthread_detach(t);
}
