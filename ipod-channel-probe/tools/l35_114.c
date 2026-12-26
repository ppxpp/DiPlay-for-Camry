#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <stdlib.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
__attribute__((constructor)) void init(void){
    jam("=== l35_114 loaded pid=%d",getpid());
    void* L=dlopen("libipod.so",RTLD_NOW|RTLD_NOLOAD);
    jam("libipod=%p",L);
    if(!L) return;
    void*(*c1)(void*)=(void*(*)(void*))dlsym(L,"_ZN7android20IPODSourceControllerC1Ev");
    jam("IPODSourceController::C1=%p",c1);
    if(!c1) return;
    unsigned char* buf=(unsigned char*)calloc(1,0x100);
    c1(buf);
    uint32_t f0=*(uint32_t*)(buf+0x1c);
    uint32_t sptr=*(uint32_t*)(buf+0x20);
    uint32_t f2=*(uint32_t*)(buf+0x24);
    jam("controller=%p item: field0=%d(0x%x) strptr=%08x field2=%d", buf, (int)f0, f0, sptr, (int)f2);
    const char* s=(const char*)(uintptr_t)sptr;
    if(s && (uintptr_t)s>0x1000 && (uintptr_t)s<0xf0000000){
        char tmp[64]; strncpy(tmp,s,63); tmp[63]=0;
        int ok=1; for(char* q=tmp;*q;q++) if((unsigned char)*q<0x20||(unsigned char)*q>0x7e){ok=0;break;}
        jam("item name: %s ('%s')", ok?"ascii":"binary", ok?tmp:"");
    } else jam("strptr invalid");
    jam("l35_114 done");
}
