#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <dlfcn.h>
#include <sys/mman.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
#define NS 12
static uintptr_t offs[NS]={0x5cda8,0x5cdac,0x5cdb0,0x5cdb4,0x5cdb8,0x5cdbc,0x5cdc0,0x5cdc4,0x5cdc8,0x5cdcc,0x5cdd0,0x5cdd4};
static const char* names[NS]={"changeOpenStatus","sendApkOnNotify","sendDirectCommand","sendSourceDirectCommand5","sendSourceChangeRes","sendSourceSortData","sendReqInfo","sendSourceDirectCommand4","EchoModeSet","EchoSourceSet","EchoTtsSet","EchoEcdstSet"};
static uintptr_t orig[NS];
typedef uintptr_t (*G5)(uintptr_t,uintptr_t,uintptr_t,uintptr_t,uintptr_t,uintptr_t);
static uintptr_t hook(int i,uintptr_t a0,uintptr_t a1,uintptr_t a2,uintptr_t a3,uintptr_t a4,uintptr_t a5){
    jam("SYSD %s this=%08x a=%08x,%08x,%08x,%08x,%08x",names[i],(unsigned)a0,(unsigned)a1,(unsigned)a2,(unsigned)a3,(unsigned)a4,(unsigned)a5);
    G5 f=(G5)orig[i]; return f(a0,a1,a2,a3,a4,a5);
}
#define MK(N) static uintptr_t h##N(uintptr_t a,uintptr_t b,uintptr_t c,uintptr_t d,uintptr_t e,uintptr_t f){return hook(N,a,b,c,d,e,f);}
MK(0) MK(1) MK(2) MK(3) MK(4) MK(5) MK(6) MK(7) MK(8) MK(9) MK(10) MK(11)
static uintptr_t hooks[NS]={(uintptr_t)h0,(uintptr_t)h1,(uintptr_t)h2,(uintptr_t)h3,(uintptr_t)h4,(uintptr_t)h5,(uintptr_t)h6,(uintptr_t)h7,(uintptr_t)h8,(uintptr_t)h9,(uintptr_t)h10,(uintptr_t)h11};
static uint32_t find_base(void){
    FILE* f=fopen("/proc/self/maps","r"); if(!f) return 0;
    char line[512]; uint32_t base=0;
    while(fgets(line,sizeof(line),f)){
        if(strstr(line,"/system/bin/mediamanager")){
            unsigned long s,e,off; char perms[8];
            if(sscanf(line,"%lx-%lx %7s %lx",&s,&e,perms,&off)==4 && off==0){ base=(uint32_t)s; break; }
        }
    }
    fclose(f); return base;
}
__attribute__((constructor)) void init(void){
    jam("=== l4_129 loaded pid=%d",getpid());
    uint32_t base=find_base();
    jam("base=%08x",base); if(!base) return;
    mprotect((void*)((base+0x5c000)&~0xfffUL),0x2000,PROT_READ|PROT_WRITE|PROT_EXEC);
    for(int i=0;i<NS;i++){
        uintptr_t p=base+offs[i];
        orig[i]=*(uintptr_t*)p;
        *(uintptr_t*)p=hooks[i];
    }
    jam("12 sysd hooks installed");
}
