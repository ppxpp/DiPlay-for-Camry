/* L1-212: uhid 建真实 hidraw0 -> usb_connect4iPod 指向它 -> initInstance -> 看 iAP 是否 open 并开始收发 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <fcntl.h>
#include <errno.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
#define UHID_CREATE2 11
struct uhid_create2_req { uint8_t name[128],phys[64],uniq[64]; uint16_t rd_size,bus; uint32_t vendor,product,version,country; uint8_t rd_data[4096]; } __attribute__((packed));
struct uhid_event { uint32_t type; union { struct uhid_create2_req create2; uint8_t data[4380]; } u; } __attribute__((packed));
static const uint8_t rdesc[]={0x06,0x00,0xFF,0x09,0x01,0xA1,0x01,0x15,0x00,0x26,0xFF,0x00,0x75,0x08,0x95,0x40,0x09,0x01,0x81,0x02,0x95,0x40,0x09,0x02,0x91,0x02,0xC0};
static int g_fd=-1;
static void* evthread(void* a){
    struct uhid_event ev;
    for(;;){ ssize_t n=read(g_fd,&ev,sizeof(ev)); if(n<=0){usleep(150000);continue;}
        uint8_t* p=ev.u.data; char h[600]; int o=0;h[0]=0;
        for(int i=0;i<32&&i<n-4;i++) o+=snprintf(h+o,sizeof(h)-o,"%02x ",p[i]);
        jam("UHID ev type=%u len=%zd data=%s",ev.type,n,h); }
    return 0;
}
typedef void** (*SelfFn)(void);
typedef int (*Conn4Fn)(void*,int,int,const char*,int);
typedef int (*InitInstFn)(void*,const char*,const char*,int);
static SelfFn g_self; static Conn4Fn g_conn; static void* g_ios; static InitInstFn g_inst;
static void* connector(void* a){
    sleep(1);
    void** slot=g_self(); if(!slot||!*slot){ jam("SPD null"); return 0; }
    void* spd=*slot; *((uint8_t*)spd+0x64)=0;
    jam("usb_connect4iPod(/dev/hidraw0) = %d", g_conn(spd,0,0,"/dev/hidraw0",0));
    if(g_ios&&g_inst){ jam("initInstance = %d", g_inst(g_ios,"iPod","Virtual",0)); }
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_212 loaded pid=%d",getpid());
    g_fd=open("/dev/uhid",O_RDWR); jam("uhid=%d",g_fd); if(g_fd<0) return;
    struct uhid_event ev; memset(&ev,0,sizeof(ev)); ev.type=UHID_CREATE2;
    strncpy((char*)ev.u.create2.name,"iPod",127); strncpy((char*)ev.u.create2.phys,"usb",63);
    ev.u.create2.rd_size=sizeof(rdesc); ev.u.create2.bus=3;
    ev.u.create2.vendor=0x05AC; ev.u.create2.product=0x12A8; ev.u.create2.version=0x0100;
    memcpy(ev.u.create2.rd_data,rdesc,sizeof(rdesc));
    jam("CREATE2=%zd", write(g_fd,&ev,sizeof(ev)));
    pthread_t t; if(pthread_create(&t,0,evthread,0)==0) pthread_detach(t);
    void* S=dlopen("libSmartPhoneDeviceService.so",RTLD_NOW|RTLD_NOLOAD);
    if(S){ g_self=(SelfFn)dlsym(S,"_ZN7android23SmartPhoneDeviceService4selfEv");
           g_conn=(Conn4Fn)dlsym(S,"_ZN7android23SmartPhoneDeviceService16usb_connect4iPodEiiPKcb"); }
    void* I=dlopen("libiosmgr.so",RTLD_NOW|RTLD_NOLOAD);
    if(I){ SelfFn s2=(SelfFn)dlsym(I,"_ZN7android6IOSMgr4selfEv");
           g_inst=(InitInstFn)dlsym(I,"_ZN7android6IOSMgr12initInstanceEPKcS2_i");
           if(s2){ void** sl=s2(); if(sl&&*sl) g_ios=*sl; } }
    jam("spd=%p conn=%p ios=%p inst=%p",g_self,g_conn,g_ios,g_inst);
    if(g_self&&g_conn){ pthread_t t2; if(pthread_create(&t2,0,connector,0)==0) pthread_detach(t2); }
    jam("l1_212 done");
}
