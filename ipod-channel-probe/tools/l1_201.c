/* L1-201: 在 libiap_middleware_dio.so 内 hook iapSemCreate/iapMutexCreate 的 PLT 槽，
 * 统计 iapDeviceCtrlGetCmdCtrlDataInit() 循环里到底哪次创建失败。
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
typedef int (*SemFn)(int,int,int);
typedef int (*MtxFn)(void);
static SemFn o_sem; static MtxFn o_mtx;
static int semC=0,semF=0,mtxC=0,mtxF=0;
static int my_sem(int a,int b,int c){ int r=o_sem(a,b,c); semC++; if(r==0){ semF++; if(semF<=5) jam("  sem(%d,%d,%d)=0 (fail #%d)",a,b,c,semF);} return r; }
static int my_mtx(void){ int r=o_mtx(); mtxC++; if(r==0){ mtxF++; if(mtxF<=5) jam("  mtx()=0 (fail #%d)",mtxF);} return r; }
static uint32_t find_base(const char* n){ FILE* f=fopen("/proc/self/maps","r"); if(!f) return 0; char l[512]; uint32_t b=0;
  while(fgets(l,sizeof(l),f)){ if(strstr(l,n)){ unsigned long s,e,o; char p[8]; if(sscanf(l,"%lx-%lx %7s %lx",&s,&e,p,&o)==4&&o==0){ b=(uint32_t)s; break; } } } fclose(f); return b; }
typedef int (*Fn)(void);
__attribute__((constructor)) void init(void){
    jam("=== l1_201 loaded pid=%d",getpid());
    uint32_t b=find_base("libiap_middleware_dio.so");
    jam("base=%08x",b); if(!b) return;
    uintptr_t pm=b+0x50a0c, ps=b+0x50af4;
    mprotect((void*)(pm&~0xfffUL),0x2000,PROT_READ|PROT_WRITE|PROT_EXEC);
    o_mtx=(MtxFn)*(uintptr_t*)pm; o_sem=(SemFn)*(uintptr_t*)ps;
    jam("orig mtx=%p sem=%p",o_mtx,o_sem);
    if(!o_mtx||!o_sem) return;
    *(uintptr_t*)pm=(uintptr_t)my_mtx; *(uintptr_t*)ps=(uintptr_t)my_sem;
    jam("hooks installed");
    Fn ctrl=(Fn)dlsym(RTLD_DEFAULT,"iapDeviceCtrlGetCmdCtrlDataInit");
    if(!ctrl){ void* L=dlopen("libiap_middleware_dio.so",RTLD_NOW|RTLD_NOLOAD); if(L) ctrl=(Fn)dlsym(L,"iapDeviceCtrlGetCmdCtrlDataInit"); }
    jam("ctrlInit=%p",ctrl);
    if(ctrl){ jam("ctrlInit() = %d", ctrl()); }
    jam("summary: sem calls=%d fail=%d ; mtx calls=%d fail=%d", semC,semF,mtxC,mtxF);
    jam("l1_201 done");
}
