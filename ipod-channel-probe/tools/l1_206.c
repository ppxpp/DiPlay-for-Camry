/* L1-206: 只读诊断 —— 确认 libiosmgr 基址/GOT 槽读数是否正确 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
static uint32_t find_base(const char* n){ FILE* f=fopen("/proc/self/maps","r"); if(!f) return 0; char l[512]; uint32_t b=0;
  while(fgets(l,sizeof(l),f)){ if(strstr(l,n)){ unsigned long s,e,o; char p[8]; if(sscanf(l,"%lx-%lx %7s %lx",&s,&e,p,&o)==4&&o==0){ b=(uint32_t)s; break; } } } fclose(f); return b; }
__attribute__((constructor)) void init(void){
    jam("=== l1_206 loaded pid=%d",getpid());
    uint32_t b=find_base("libiosmgr.so");
    jam("base=%08x",b); if(!b) return;
    jam("text[0]=%08x got_first=%08x got_open_slot=%08x", *(uint32_t*)(uintptr_t)b, *(uint32_t*)(uintptr_t)(b+0x5dc0c), *(uint32_t*)(uintptr_t)(b+0x5e254));
    jam("slot ioctl=%08x close=%08x", *(uint32_t*)(uintptr_t)(b+0x5e258), *(uint32_t*)(uintptr_t)(b+0x5e25c));
    /* 用 dlopen 的句柄对照 */
    void* h=dlopen("libiosmgr.so",RTLD_NOW|RTLD_NOLOAD);
    jam("dlopen handle=%p",h);
    jam("l1_206 done");
}
