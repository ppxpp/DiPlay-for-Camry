/* L1-204: iapDeviceManagerStart 在 0x27D82 有个 cbz r0 的提前返回分支。
 * 把它改成 nop（跳过该检查），看 iapStart 能否继续往下走。
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <dlfcn.h>
#include <sys/mman.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
static uint32_t find_base(const char* n){ FILE* f=fopen("/proc/self/maps","r"); if(!f) return 0; char l[512]; uint32_t b=0;
  while(fgets(l,sizeof(l),f)){ if(strstr(l,n)){ unsigned long s,e,o; char p[8]; if(sscanf(l,"%lx-%lx %7s %lx",&s,&e,p,&o)==4&&o==0){ b=(uint32_t)s; break; } } } fclose(f); return b; }
typedef int (*Fn)(void);
__attribute__((constructor)) void init(void){
    jam("=== l1_204 loaded pid=%d",getpid());
    uint32_t b=find_base("libiap_middleware_dio.so");
    jam("base=%08x",b); if(!b) return;
    /* 先跑完整的 LibInit 链，确保 mutex 池 */
    void* L=(void*)dlopen("libiap_middleware_dio.so",RTLD_NOW|RTLD_NOLOAD);
    if(!L) L=dlopen("/system/lib/libiap_middleware_dio.so",RTLD_NOW);
    const char* order[]={"iaplogInit","iapMsgBufLibInit","iapModuleStartCtrlInfoInit","iapTaskLibInit","iapMutexLibInit","iapCondLibInit","iapSemLibInit"};
    for(int i=0;i<7;i++){ Fn f=(Fn)dlsym(L,order[i]); if(f) jam("%s=%d",order[i],f()); }
    Fn ctrl=(Fn)dlsym(L,"iapDeviceCtrlGetCmdCtrlDataInit"); if(ctrl) jam("ctrlInit=%d",ctrl());
    uintptr_t p=b+0x27d82;
    mprotect((void*)(p&~0xfffUL),0x1000,PROT_READ|PROT_WRITE|PROT_EXEC);
    uint16_t old=*(uint16_t*)p;
    jam("patch @%08x old=%04x",(unsigned)p,old);
    *(uint16_t*)p=0xbf00;                 /* nop */
    jam("patched -> %04x",*(uint16_t*)p);
    Fn st=(Fn)dlsym(L,"iapStart");
    if(st) jam("iapStart() = %d", st());
    Fn ini=(Fn)dlsym(L,"iapInit"); if(ini) jam("iapInit(2,const)=%d",((int(*)(int,int))ini)(2,0x1340));
    if(st) jam("iapStart() again = %d", st());
    jam("l1_204 done");
}
