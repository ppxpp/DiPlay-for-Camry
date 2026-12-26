#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#include <sys/mman.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef int (*ScFn)(void*,int,int,int,int);
static volatile uint32_t g_self=0;
static ScFn g_o4=0,g_o5=0;
static int h5(void* self,int a,int b,int c,int d){ g_self=(uint32_t)(uintptr_t)self; return g_o5(self,a,b,c,d); }
static int h4(void* self,int a,int b,int c,int d){ g_self=(uint32_t)(uintptr_t)self; return g_o4(self,a,b,c,d); }
static void* watch(void* a){
    uint32_t last=0;
    for(int i=0;i<40;i++){
        uint32_t s=g_self;
        if(s&&s!=last){ jam("captured SysdSender self=%08x",s); last=s; }
        usleep(500000);
    }
    jam("watch done self=%08x",(unsigned)g_self);
    return 0;
}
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
    jam("=== l4_128 loaded pid=%d",getpid());
    uint32_t base=find_base();
    jam("mediamanager base=%08x",base);
    if(!base) return;
    uintptr_t p4=base+0x5cdc4, p5=base+0x5cdb4;
    uintptr_t pg=(p4< p5?p4:p5) & ~0xfffUL;
    int mr=mprotect((void*)pg,0x2000,PROT_READ|PROT_WRITE|PROT_EXEC);
    jam("mprotect=%d",mr);
    g_o4=(ScFn)*(uintptr_t*)p4; g_o5=(ScFn)*(uintptr_t*)p5;
    jam("orig sendSourceDirectCommand4=%p 5=%p",g_o4,g_o5);
    *(uintptr_t*)p4=(uintptr_t)h4; *(uintptr_t*)p5=(uintptr_t)h5;
    jam("hooks installed");
    pthread_t t; if(pthread_create(&t,0,watch,0)==0) pthread_detach(t);
}
