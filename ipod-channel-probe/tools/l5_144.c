/* L5-144: 在 system_server 中扫描 SourceOperation 实例（vtable = libsourceOperation+0xa508），
 * 找到后调用 initialize()（会重建/重发源表），配合已安装的 E7 hook 观察是否重发 E7。
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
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
typedef int (*InitFn)(void*);
__attribute__((constructor)) void init(void){
    jam("=== l5_144 loaded pid=%d",getpid());
    uint32_t b=find_base("libsourceOperation.so");
    jam("base=%08x vt=%08x",b,b?b+0xa508:0);
    if(!b) return;
    uint32_t vptr=b+0xa508, hits[8]; int nh=0;
    FILE* m=fopen("/proc/self/maps","r"); char line[512];
    while(fgets(line,sizeof(line),m) && nh<8){
        unsigned long s,e; char perms[8];
        if(sscanf(line,"%lx-%lx %7s",&s,&e,perms)!=3) continue;
        if(perms[0]!='r') continue;
        if(strstr(line,"/system/")||strstr(line,"/dev/")) continue;
        if(s<0x10000000UL||s>0xf0000000UL) continue;
        for(uintptr_t p=(uintptr_t)s; p+8<e && nh<8; p+=4){
            if(*(uint32_t*)p==vptr){ hits[nh++]=(uint32_t)p; }
        }
    }
    fclose(m);
    jam("vtable hits=%d",nh);
    for(int i=0;i<nh;i++) jam("  obj[%d]=%08x  +4=%08x +8=%08x +0x104=%08x",i,hits[i],
        *(uint32_t*)(uintptr_t)(hits[i]+4),*(uint32_t*)(uintptr_t)(hits[i]+8),*(uint32_t*)(uintptr_t)(hits[i]+0x104));
    if(nh==1){
        void* f=(void*)(uintptr_t)*(uint32_t*)(uintptr_t)(hits[0]+0x104);
        jam("calling [obj+0x104]=%p with this=%08x",f,hits[0]);
        if(f){ int r=((InitFn)f)((void*)(uintptr_t)hits[0]); jam("call returned %d",r); }
    } else jam("skip call (hits!=1)");
    jam("l5_144 done");
}
