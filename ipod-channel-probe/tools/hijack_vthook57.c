#include <dlfcn.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <sys/mman.h>
#include <errno.h>
#include <android/log.h>
#define TAG "VtHook57"
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
static uint32_t g_base;
static uint32_t g_orig_vt4;
typedef void*(*MgrFn)(void); static MgrFn g_mgrFn;
typedef int(*SetterFn)(void*,int,int); static SetterFn g_setter;
static int g_hits;
/* stub: called on mediamanager's binder thread with (self=f, display, sourceId) */
__attribute__((noinline)) static int my_stub(void* self,int display,int sourceId){
    g_hits++;
    say("STUB hit self=%p disp=%d src=%d", self, display, sourceId);
    if(sourceId==203){
        void* mgr = g_mgrFn? g_mgrFn():0;
        say("STUB mgr=%p", mgr);
        int r=-999; if(mgr&&g_setter) r=g_setter(mgr,display,203);
        say("STUB setCurSource(mgr,%d,203) -> %d", display, r);
        say("STUB return 0 (switched 203)");
        return 0;
    }
    if(g_orig_vt4) return ((int(*)(void*,int,int))g_orig_vt4)(self,display,sourceId);
    return -1;
}
static void* worker(void* a){
    uint32_t base=(uint32_t)(uintptr_t)a; g_base=base;
    usleep(600000);
    void* mm=dlopen("libmediamanager.so",RTLD_NOW|RTLD_NOLOAD); if(!mm) mm=dlopen("/system/lib/libmediamanager.so",RTLD_NOW);
    if(!mm){say("no libmm");return 0;}
    typedef void(*createFn)(void*,const void*); createFn create=(createFn)dlsym(mm,"_ZN7android12MediaManager6createERKNS_2spINS_21IMediaManagerListenerEEE");
    if(!create){say("no create");return 0;}
    uint32_t MM=0,nul=0; create(&MM,&nul); say("MediaManager*=%08x",MM); if(!MM)return 0;
    uint32_t f=0; {uint32_t a2=MM+16; memcpy(&f,(void*)a2,4);} say("f=*(MM+16)=%08x",f);
    uint32_t vt=0; {memcpy(&vt,(void*)f,4);} say("f.vtbl=%08x",vt);
    uint32_t orig=0; {memcpy(&orig,(void*)(vt+16),4);} say("orig vt[4]=%08x",orig);
    g_orig_vt4=orig; g_mgrFn=(MgrFn)(base+0x1958c); g_setter=(SetterFn)(base+0x1a0f0);
    say("mgrFn=%p setter=%p stub=%p", g_mgrFn, g_setter, (void*)my_stub);
    uintptr_t page=((uintptr_t)(vt+16))&~0xFFFu; size_t len=0x2000;
    int pr=mprotect((void*)page,len,PROT_READ|PROT_WRITE|PROT_EXEC);
    say("mprotect(%p)=%d errno=%d",(void*)page,pr,pr?errno:0);
    if(pr!=0){say("mprotect failed");return 0;}
    uint32_t stubaddr=(uint32_t)(uintptr_t)&my_stub;
    memcpy((void*)(vt+16), &stubaddr, 4); say("patched vt[4]=%08x (stub, thumb=%d)",stubaddr, stubaddr&1);
    /* readback */
    uint32_t rb=0; memcpy(&rb,(void*)(vt+16),4); say("readback vt[4]=%08x",rb);
    /* restore prot to RO */
    mprotect((void*)page,len,PROT_READ);
    say("worker done (hook installed)");
    return 0;
}
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("vthook57 loaded pid=%d uid=%d",getpid(),getuid());
    uint32_t base=0; FILE* m=fopen("/proc/self/maps","r"); char line[512];
    while(fgets(line,sizeof(line),m)){ if(strstr(line,"/system/bin/mediamanager")&&strstr(line,"r-xp")){ sscanf(line,"%x",&base); break; } }
    fclose(m); say("mmbase=%08x",base); if(!base){if(rf)fclose(rf);return;}
    pthread_t t; pthread_create(&t,0,worker,(void*)(uintptr_t)base); pthread_setname_np(t,"w-vthook57"); say("worker spawned, ctor returning");
}
