#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef void*(*GetFn)(void);
typedef int(*IntFn)(void*,int);
typedef void*(*PtrFn)(void*,int);
typedef int(*ReadyFn)(void*,int,int*);
typedef int(*SrcFn)(void*,const int*,int,int);
static void* L=0;
static void dumplib(const char* tag){
    if(!L){ jam("%s libipod=NULL",tag); return; }
    GetFn libget=(GetFn)dlsym(L,"_ZN14media_lib_ipod7IpodLib11getInstanceEv");
    PtrFn gd=(PtrFn)dlsym(L,"_ZN14media_lib_ipod7IpodLib11getIpodDataEi");
    PtrFn gs=(PtrFn)dlsym(L,"_ZN14media_lib_ipod7IpodLib13getIpodSourceEi");
    ReadyFn gr=(ReadyFn)dlsym(L,"_ZN14media_lib_ipod7IpodLib18getIpodDataIsReadyEiRi");
    void* lib=libget?libget():0;
    void* d=lib&&gd?gd(lib,0):0;
    void* s=lib&&gs?gs(lib,0):0;
    int ready=-99; if(lib&&gr){int v=-1; gr(lib,0,&v); ready=v;}
    jam("%s lib=%p data=%p source=%p dataReady=%d",tag,lib,d,s,ready);
}
__attribute__((constructor)) void init(void){
    jam("=== l15_110 loaded pid=%d uid=%d",getpid(),getuid());
    L=dlopen("libipod.so",RTLD_NOW|RTLD_NOLOAD);
    jam("libipod handle=%p",L);
    if(!L) return;
    dumplib("before");
    GetFn dm=(GetFn)dlsym(L,"_ZN14media_lib_ipod17IpodDeviceManager11getInstanceEv");
    IntFn add=(IntFn)dlsym(L,"_ZN14media_lib_ipod17IpodDeviceManager3addEi");
    PtrFn find=(PtrFn)dlsym(L,"_ZN14media_lib_ipod17IpodDeviceManager17findByDeviceIndexEi");
    void* mgr=dm?dm():0;
    jam("devMgr=%p add=%p find=%p",mgr,add,find);
    if(mgr&&add){ int r=add(mgr,0); jam("add(0) -> %d",r); }
    if(mgr&&find){ void* d=find(mgr,0); jam("findByDeviceIndex(0) -> %p",d);
        if(d){ uint32_t data=((uint32_t*)d)[2]; jam("dev+8=%08x",data);
            if(data){ int(*sdb)(void*,int)=(int(*)(void*,int))dlsym(L,"_ZN14media_lib_ipod8IpodData14setIpodDBReadyEb"); if(sdb) jam("setIpodDBReady -> %d", sdb((void*)(uintptr_t)data,1)); } } }
    dumplib("after add/db");
    SrcFn so=(SrcFn)dlsym(L,"_ZN14media_lib_ipod7IpodLib11sourceOnOffERKibNS_20LIB_IPOD_SCREEN_TypeE");
    GetFn libget=(GetFn)dlsym(L,"_ZN14media_lib_ipod7IpodLib11getInstanceEv");
    void* lib=libget?libget():0;
    if(lib&&so){ const int ch=0; int r=so(lib,&ch,1,0); jam("sourceOnOff(0,1,0) -> %d",r); }
    dumplib("after sourceOnOff");
    jam("l15_110 done");
}
