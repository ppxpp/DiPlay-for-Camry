#include <stdio.h>
#include <stdint.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/ipod_read.log"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
static void dump(const char* tag, void* m){
    if(!m){ jam("%s mgr=NULL",tag); return; }
    jam("%s mgr=%p [+4]=%p [+8]=%p [+c]=%p [+14]=%d", tag, m,
        *(void**)((char*)m+4), *(void**)((char*)m+8), *(void**)((char*)m+0xc), (int)*(unsigned char*)((char*)m+0x14));
}
__attribute__((constructor)) void init(void){
    jam("=== diag87 loaded pid=%d uid=%d", getpid(), getuid());
    void* ii=dlopen("libiosmgr.so",RTLD_NOW|RTLD_NOLOAD);
    void* ip=dlopen("libipod.so",RTLD_NOW|RTLD_NOLOAD);
    jam("libiosmgr=%p libipod=%p", ii, ip);
    if(!ii) return;
    void*(*self)(void)=(void*(*)(void))dlsym(ii,"_ZN7android16iPodAudioManager4selfEv");
    int(*initfn)(void*,int)=(int(*)(void*,int))dlsym(ii,"_ZN7android16iPodAudioManager4initEi");
    void* m=self?self():0; dump("after self",m);
    if(m&&initfn){ int r=initfn(m,0); jam("init(0)->%d",r); dump("after init",m); }
    if(ip){
        void*(*gl)(void)=(void*(*)(void))dlsym(ip,"_ZN14media_lib_ipod7IpodLib11getInstanceEv");
        int(*so)(void*,const int*,int,int)=(int(*)(void*,const int*,int,int))dlsym(ip,"_ZN14media_lib_ipod7IpodLib11sourceOnOffERKibNS_20LIB_IPOD_SCREEN_TypeE");
        void* lib=gl?gl():0; jam("IpodLib=%p sourceOnOff=%p",lib,so);
        if(lib&&so){ const int ch=0; jam("sourceOnOff->%d",so(lib,&ch,1,0)); }
    }
    sleep(1); dump("after sourceOnOff",m);
    jam("diag87 done");
}
