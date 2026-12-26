/* L5-134: 在 mediamanager 内 hook libsourceOperation 的 GOT，
 * 捕获 SysdSender::sendSourceSortData(appoint, data[20], len) —— 即发给 MCU 的 E7 源表。
 * 用于判断：切源时是否会重发 E7；以及真实源表里 0x1F(iPod) 是否在内。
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
#define GOT_OFF 0xae70u
typedef int (*SortFn)(int appoint,const unsigned char* data,int len);
static SortFn g_orig;
static int hook(int appoint,const unsigned char* data,int len){
    char hex[128]; int n=0; hex[0]=0;
    if(data){ for(int i=0;i<len && i<20;i++) n+=snprintf(hex+n,sizeof(hex)-n,"%02x ",data[i]); }
    jam("E7 sendSourceSortData appoint=%d len=%d data=[%s]",appoint,len,hex);
    return g_orig(appoint,data,len);
}
static uint32_t find_base(const char* needle){
    FILE* f=fopen("/proc/self/maps","r"); if(!f) return 0;
    char line[512]; uint32_t base=0;
    while(fgets(line,sizeof(line),f)){
        if(strstr(line,needle)){
            unsigned long s,e,off; char perms[8];
            if(sscanf(line,"%lx-%lx %7s %lx",&s,&e,perms,&off)==4 && off==0){ base=(uint32_t)s; break; }
        }
    }
    fclose(f); return base;
}
__attribute__((constructor)) void init(void){
    jam("=== l5_134 loaded pid=%d",getpid());
    uint32_t b=find_base("libsourceOperation.so");
    jam("libsourceOperation base=%08x",b);
    if(!b) return;
    uintptr_t p=b+GOT_OFF;
    mprotect((void*)(p&~0xfffUL),0x1000,PROT_READ|PROT_WRITE|PROT_EXEC);
    g_orig=(SortFn)*(uintptr_t*)p;
    jam("orig sendSourceSortData=%p -> patch %p",g_orig,(void*)hook);
    if(!g_orig){ jam("orig null, skip"); return; }
    *(uintptr_t*)p=(uintptr_t)hook;
    jam("E7 hook installed");
}
