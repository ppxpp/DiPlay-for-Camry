#include <dlfcn.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <dirent.h>
#include <android/log.h>
#define TAG "SmmWchan"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
struct Ctx{void* spd; int(*fn)(void*,int,int,const char*,int); volatile int done; volatile int ret;};
static void* thr(void* a){struct Ctx* c=(struct Ctx*)a; c->ret=c->fn(c->spd,0,0,"diplay",1); c->done=1; return NULL;}
static void rd(const char* path,char* out,int n){FILE* f=fopen(path,"r"); if(!f){out[0]=0;return;} if(!fgets(out,n,f)) out[0]=0; fclose(f);} 
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("wchan loaded pid=%d uid=%d",getpid(),getuid());
    void*h=dlopen("/system/lib/libSmartPhoneDeviceService.so",RTLD_NOW);
    if(!h){say("no spd");goto out;}
    typedef void*(*S)(void); typedef int(*U)(void*,int,int,const char*,int);
    S self=(S)dlsym(h,"_ZN7android23SmartPhoneDeviceService4selfEv");
    U u4=(U)dlsym(h,"_ZN7android23SmartPhoneDeviceService16usb_connect4iPodEiiPKcb");
    say("self=%p u4=%p",self,u4);
    void* spd=self?self():0; say("SPD=%p",spd);
    struct Ctx c; memset(&c,0,sizeof(c)); c.spd=spd; c.fn=u4;
    pthread_t t=0;
    if(spd&&u4){ pthread_create(&t,0,thr,&c); pthread_setname_np(t,"usbprobe"); say("thread started"); }
    sleep(3);
    say("done_flag=%d ret=%d", c.done, c.ret);
    /* dump all threads comm+state+wchan */
    DIR* d=opendir("/proc/self/task");
    if(d){ struct dirent* de; char p[128],comm[64],st[256],wc[128],stat[256];
      while((de=readdir(d))){ if(de->d_name[0]=='.') continue; snprintf(p,sizeof(p),"/proc/self/task/%s/comm",de->d_name); rd(p,comm,sizeof(comm)); comm[strcspn(comm,"\n")]=0;
        snprintf(p,sizeof(p),"/proc/self/task/%s/wchan",de->d_name); rd(p,wc,sizeof(wc)); wc[strcspn(wc,"\n")]=0;
        snprintf(p,sizeof(p),"/proc/self/task/%s/stat",de->d_name); rd(p,stat,sizeof(stat)); /* state is 3rd field but comm has spaces; grep by ch */
        char stt='?'; char* rp=strrchr(stat,')'); if(rp&&rp[1]==' ') stt=rp[2];
        say("T %s state=%c wchan=%s", comm, stt, wc);
      } closedir(d);
    }
    say("wchan done");
out: if(rf){fclose(rf);rf=NULL;}
}
