#include <stdio.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#include <sys/stat.h>
#include <stdarg.h>
#define LOGF "/data/alsa_player.log"
struct pcm_config {
    unsigned int channels, rate, period_size, period_count;
    unsigned int format;
    unsigned int start_threshold, stop_threshold, silence_threshold;
    int avail_min;
};
typedef void* (*OpenFn)(unsigned int, unsigned int, unsigned int, struct pcm_config*);
typedef int (*WriteFn)(void*, const void*, unsigned int);
typedef int (*CloseFn)(void*);
typedef int (*StartFn)(void*);
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
static void* run(void* a){
    jam("run start");
    void* h=dlopen("libtinyalsa.so",RTLD_NOW|RTLD_NOLOAD);
    if(!h) h=dlopen("libtinyalsa.so",RTLD_NOW);
    jam("libtinyalsa=%p",h);
    if(!h) return 0;
    OpenFn open_=(OpenFn)dlsym(h,"pcm_open");
    WriteFn write_=(WriteFn)dlsym(h,"pcm_write");
    CloseFn close_=(CloseFn)dlsym(h,"pcm_close");
    StartFn start_=(StartFn)dlsym(h,"pcm_start");
    jam("open=%p write=%p close=%p start=%p",open_,write_,close_,start_);
    if(!open_||!write_) return 0;
    struct pcm_config cfg; memset(&cfg,0,sizeof cfg);
    cfg.channels=2; cfg.rate=44100; cfg.period_size=192; cfg.period_count=16; cfg.format=0;
    void* pcm=open_(1,0,0,&cfg);
    jam("pcm_open(1,0,OUT) -> %p",pcm);
    if(!pcm) return 0;
    if(start_) jam("pcm_start -> %d", start_(pcm));
    FILE* f=fopen("/data/ipod_music_44100.raw","rb");
    jam("pcm file=%p",f);
    if(!f){ close_(pcm); return 0; }
    unsigned char buf[4096]; unsigned long n=0,total=0;
    for(;;){
        size_t got=fread(buf,1,sizeof buf,f);
        if(got==0){ fseek(f,0,SEEK_SET); continue; }
        int r=write_(pcm,buf,(unsigned)got);
        n++; total+=got;
        if(n<=3||n%300==0) jam("alsa write#%lu got=%u ret=%d total=%lu",n,(unsigned)got,r,total);
        if(r<0) usleep(5000);
    }
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== alsaplay107 pid=%d uid=%d",getpid(),getuid());
    chmod("/data/alsa_player.log",0666);
    pthread_t t; int cr=pthread_create(&t,0,run,0); jam("pthread_create=%d",cr); if(cr==0) pthread_detach(t);
}
