/* L1-210: 用 uhid 创建虚拟 HID 设备（Apple VID/PID），让内核生成真实 /dev/hidrawN */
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
#define HID_MAX_DESCRIPTOR_SIZE 4096
struct uhid_create2_req {
    uint8_t name[128]; uint8_t phys[64]; uint8_t uniq[64];
    uint16_t rd_size; uint16_t bus; uint32_t vendor; uint32_t product;
    uint32_t version; uint32_t country; uint8_t rd_data[HID_MAX_DESCRIPTOR_SIZE];
} __attribute__((packed));
struct uhid_event { uint32_t type; union { struct uhid_create2_req create2; uint8_t data[4380]; } u; } __attribute__((packed));
static const uint8_t rdesc[] = {
 0x06,0x00,0xFF, 0x09,0x01, 0xA1,0x01,
 0x15,0x00, 0x26,0xFF,0x00, 0x75,0x08, 0x95,0x40,
 0x09,0x01, 0x81,0x02,
 0x95,0x40, 0x09,0x02, 0x91,0x02,
 0xC0
};
static int g_fd=-1;
static void* evthread(void* a){
    struct uhid_event ev;
    for(;;){
        ssize_t n=read(g_fd,&ev,sizeof(ev));
        if(n<=0){ usleep(200000); continue; }
        jam("UHID event type=%u len=%zd", ev.type, n);
    }
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_210 loaded pid=%d",getpid());
    g_fd=open("/dev/uhid",O_RDWR);
    jam("open /dev/uhid = %d errno=%d", g_fd, errno);
    if(g_fd<0) return;
    struct uhid_event ev; memset(&ev,0,sizeof(ev));
    ev.type=UHID_CREATE2;
    strncpy((char*)ev.u.create2.name,"iPod",127);
    strncpy((char*)ev.u.create2.phys,"usb",63);
    ev.u.create2.rd_size=sizeof(rdesc);
    ev.u.create2.bus=3;              /* BUS_USB */
    ev.u.create2.vendor=0x05AC;
    ev.u.create2.product=0x12A8;
    ev.u.create2.version=0x0100;
    memcpy(ev.u.create2.rd_data,rdesc,sizeof(rdesc));
    ssize_t w=write(g_fd,&ev,sizeof(ev));
    jam("UHID_CREATE2 write=%zd errno=%d", w, errno);
    pthread_t t; if(pthread_create(&t,0,evthread,0)==0) pthread_detach(t);
    jam("l1_210 done");
}
