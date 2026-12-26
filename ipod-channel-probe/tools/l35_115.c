#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef void (*CreateFn)(void* out, const void* listener);
typedef int (*RegFn)(void* self, const void* item);
__attribute__((constructor)) void init(void){
    jam("=== l35_115 loaded pid=%d",getpid());
    void* M=dlopen("libmediamanager.so",RTLD_NOW|RTLD_NOLOAD);
    jam("libmediamanager=%p",M);
    if(!M) return;
    CreateFn create=(CreateFn)dlsym(M,"_ZN7android6Source6createERKNS_2spINS_15ISourceListenerEEE");
    RegFn reg=(RegFn)dlsym(M,"_ZN7android6Source14registerSourceERKNS_12MMSourceItemE");
    jam("create=%p reg=%p",create,reg);
    if(!create||!reg) return;
    uint32_t sp_out=0, sp_null=0;
    create(&sp_out,&sp_null);
    jam("Source::create -> sp=%08x",sp_out);
    if(!sp_out) return;
    const char* names[]={"ipod1","mediamanager.source.name.ipod","mediamanager.name.invalid"};
    for(int i=0;i<3;i++){
        uint32_t item[4]; memset(item,0,sizeof item);
        item[0]=0; item[1]=(uint32_t)(uintptr_t)names[i]; item[2]=2;
        int r=reg((void*)(uintptr_t)sp_out,item);
        jam("registerSource('%s') -> %d",names[i],r);
    }
    jam("l35_115 done");
}
