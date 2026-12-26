#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#include <sys/mman.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
static uint32_t g_base; static unsigned char* g_tramp;
static int (*g_orig)(void*, const void*);
__attribute__((noinline)) static int my_reg(void* self, const void* item){
    jam("REGISTER_SOURCE called self=%p item=%p", self, item);
    if(item){
        const uint32_t* p=(const uint32_t*)item;
        jam("item words: %08x %08x %08x %08x | %08x %08x %08x %08x",
            p[0],p[1],p[2],p[3],p[4],p[5],p[6],p[7]);
        for(int i=0;i<8;i++){ const char* s=(const char*)p[i]; if(s && (uintptr_t)s>0x1000 && (uintptr_t)s<0xf0000000){ char buf[64]; strncpy(buf,s,63); buf[63]=0; int ok=1; for(char* q=buf;*q;q++) if((unsigned char)*q<0x20||(unsigned char)*q>0x7e){ok=0;break;} if(ok&&buf[0]) jam("  item[%d] str='%s'",i,buf); } }
    }
    int r = g_orig? g_orig(self,item): -999;
    jam("REGISTER_SOURCE -> %d", r);
    return r;
}
static void install(uint32_t base){
    uint32_t fn=base+0x25F5Cu; /* Source::registerSource */
    g_tramp=(unsigned char*)mmap(0,64,PROT_READ|PROT_WRITE|PROT_EXEC,MAP_PRIVATE|MAP_ANONYMOUS,-1,0);
    if(g_tramp==MAP_FAILED){g_tramp=0;jam("tramp fail");return;}
    memcpy(g_tramp,(void*)(uintptr_t)fn,8);
    unsigned char j[8]={0xDF,0xF8,0x00,0xF0,0,0,0,0};
    uint32_t back=(fn+8)|1u; memcpy(g_tramp+8,j,4); memcpy(g_tramp+12,&back,4);
    __builtin___clear_cache((char*)g_tramp,(char*)g_tramp+16);
    g_orig=(int(*)(void*,const void*))(uintptr_t)(g_tramp+1);
    uintptr_t pg=(uintptr_t)fn&~0xFFFu;
    int pr=mprotect((void*)pg,0x1000,PROT_READ|PROT_WRITE|PROT_EXEC);
    jam("hook fn=%08x mprotect=%d tramp=%p",fn,pr,g_tramp);
    if(pr) return;
    unsigned char p[8]={0xDF,0xF8,0x00,0xF0,0,0,0,0};
    uint32_t stub=(uint32_t)(uintptr_t)&my_reg|1u; memcpy(p+4,&stub,4);
    memcpy((void*)(uintptr_t)fn,p,8); __builtin___clear_cache((char*)(uintptr_t)fn,(char*)(uintptr_t)fn+8);
    jam("hook installed stub=%08x",stub);
}
__attribute__((constructor)) void init(void){
    jam("=== l35_113 loaded pid=%d uid=%d",getpid(),getuid());
    uint32_t base=0; FILE* m=fopen("/proc/self/maps","r"); char line[512];
    while(m&&fgets(line,sizeof line,m)){ if(strstr(line,"libmediamanager.so")&&strstr(line,"r-xp")){ sscanf(line,"%x",&base); break; } }
    if(m)fclose(m); g_base=base; jam("libmediamanager base=%08x",base);
    if(base) install(base);
    /* 触发本地流程，看是否调用 registerSource */
    void* L=dlopen("libipod.so",RTLD_NOW|RTLD_NOLOAD);
    jam("libipod=%p",L);
    if(L){
        void*(*libget)(void)=(void*(*)(void))dlsym(L,"_ZN14media_lib_ipod7IpodLib11getInstanceEv");
        void*(*dm)(void)=(void*(*)(void))dlsym(L,"_ZN14media_lib_ipod17IpodDeviceManager11getInstanceEv");
        int(*add)(void*,int)=(int(*)(void*,int))dlsym(L,"_ZN14media_lib_ipod17IpodDeviceManager3addEi");
        int(*so)(void*,const int*,int,int)=(int(*)(void*,const int*,int,int))dlsym(L,"_ZN14media_lib_ipod7IpodLib11sourceOnOffERKibNS_20LIB_IPOD_SCREEN_TypeE");
        void* mgr=dm?dm():0; if(mgr&&add) jam("add(0)->%d", add(mgr,0));
        void* lib=libget?libget():0;
        if(lib&&so){ const int ch=0; jam("sourceOnOff->%d", so(lib,&ch,1,0)); }
        /* 尝试 IpodSource::initialize */
        void*(*gs)(void*,int)=(void*(*)(void*,int))dlsym(L,"_ZN14media_lib_ipod7IpodLib13getIpodSourceEi");
        int(*sinit)(void*)=(int(*)(void*))dlsym(L,"_ZN14media_lib_ipod10IpodSource10initializeEv");
        void* src=lib&&gs?gs(lib,0):0;
        jam("ipodSource=%p init=%p",src,sinit);
        if(src&&sinit){ int r=sinit(src); jam("IpodSource::initialize -> %d",r); }
        int(*ostart)(void*)=(int(*)(void*))dlsym(L,"_ZN14media_lib_ipod10IpodSource7onStartEv");
        jam("onStart=%p",ostart);
        if(src&&ostart){ int r=ostart(src); jam("IpodSource::onStart -> %d",r); }
    }
    jam("l35_113 done");
}
