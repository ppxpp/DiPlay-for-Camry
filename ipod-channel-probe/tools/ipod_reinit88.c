#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/ipod_read.log"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
static void dump(const char* t,void* m){ if(!m){jam("%s NULL",t);return;} jam("%s mgr=%p [+4]=%p [+8]=%p [+14]=%d",t,m,*(void**)((char*)m+4),*(void**)((char*)m+8),(int)*(unsigned char*)((char*)m+0x14)); }
static void* run(void* a){
    void* ii=dlopen("libiosmgr.so",RTLD_NOW|RTLD_NOLOAD);
    void*(*self)(void)=(void*(*)(void))dlsym(ii,"_ZN7android16iPodAudioManager4selfEv");
    void(*c1)(void*)=(void(*)(void*))dlsym(ii,"_ZN7android16iPodAudioManagerC1Ev");
    int(*initfn)(void*,int)=(int(*)(void*,int))dlsym(ii,"_ZN7android16iPodAudioManager4initEi");
    int(*startfn)(void*,int,int,int,int)=(int(*)(void*,int,int,int,int))dlsym(ii,"_ZN7android16iPodAudioManager5startEiibb");
    void* m=self?self():0; dump("before",m);
    if(m&&c1){ jam("calling C1(mgr) re-construct..."); c1(m); dump("after C1",m); }
    if(m&&initfn){ int r=initfn(m,0); jam("init(0)->%d",r); dump("after init",m); }
    if(m&&startfn){ int r=startfn(m,0,0,1,1); jam("start(0,0,1,1)->%d",r); dump("after start",m); }
    jam("reinit88 done"); return 0;
}
__attribute__((constructor)) void init(void){ jam("=== reinit88 loaded pid=%d uid=%d",getpid(),getuid()); pthread_t t; if(pthread_create(&t,0,run,0)==0) pthread_detach(t); }
