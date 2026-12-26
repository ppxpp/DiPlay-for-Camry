#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <dlfcn.h>
#include <sys/wait.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef void (*CreateFn)(void* out, const void* listener);
typedef int (*RegFn)(void* self, const void* item);
typedef void (*Str8Ctor)(void* obj, const char* s);
static void trial(const char* name, int layout, CreateFn create, RegFn reg, Str8Ctor s8){
    uint32_t sp_out=0, sp_null=0;
    create(&sp_out,&sp_null);
    if(!sp_out){ jam("TRIAL %s L%d: create failed",name,layout); _exit(0); }
    uint32_t s8obj[2]={0,0}; if(s8) s8(s8obj,name);
    uint32_t item[4]; memset(item,0,sizeof item);
    item[0]=0;
    if(layout==1) item[1]=(uint32_t)(uintptr_t)s8obj;              /* pointer to String8 object */
    else if(layout==2) item[1]=*(uint32_t*)(uintptr_t)s8obj;       /* String8 by value */
    else item[1]=(uint32_t)(uintptr_t)name;                        /* raw char* */
    item[2]=2;
    int r=reg((void*)(uintptr_t)sp_out,item);
    jam("TRIAL %s L%d: sp=%08x s8=%08x/%08x ret=%d",name,layout,sp_out,s8obj[0],s8obj[1],r);
    _exit(0);
}
__attribute__((constructor)) void init(void){
    jam("=== l35_116 loaded pid=%d",getpid());
    void* M=dlopen("libmediamanager.so",RTLD_NOW|RTLD_NOLOAD);
    void* U=dlopen("libutils.so",RTLD_NOW|RTLD_NOLOAD);
    jam("mm=%p utils=%p",M,U);
    if(!M) return;
    CreateFn create=(CreateFn)dlsym(M,"_ZN7android6Source6createERKNS_2spINS_15ISourceListenerEEE");
    RegFn reg=(RegFn)dlsym(M,"_ZN7android6Source14registerSourceERKNS_12MMSourceItemE");
    Str8Ctor s8=U?(Str8Ctor)dlsym(U,"_ZN7android7String8C1EPKc"):0;
    jam("create=%p reg=%p s8=%p",create,reg,s8);
    if(!create||!reg) return;
    struct { const char* n; int layout; } trials[]={
        {"ipod1",1},{"ipod1",2},{"ipod1",3},
        {"mediamanager.source.name.ipod",1},{"mediamanager.source.name.ipod",2},
        {"mediamanager.name.invalid",1}
    };
    for(unsigned i=0;i<sizeof(trials)/sizeof(trials[0]);i++){
        pid_t p=fork();
        if(p==0){ trial(trials[i].n,trials[i].layout,create,reg,s8); _exit(0); }
        int st=0; waitpid(p,&st,0);
        jam("child %s L%d exited status=%d",trials[i].n,trials[i].layout,st);
        sleep(1);
    }
    jam("l35_116 done");
}
