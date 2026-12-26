#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/mman.h>
#include <errno.h>
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static FILE* rf;
static void say(const char* fmt,...){char b[256];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("unhook61 pid=%d",getpid());
    uint32_t base=0; FILE* m=fopen("/proc/self/maps","r"); char line[512];
    while(fgets(line,sizeof(line),m)){ if(strstr(line,"/system/bin/mediamanager")&&strstr(line,"r-xp")){ sscanf(line,"%x",&base); break; } }
    fclose(m); say("base=%08x",base); if(!base)goto out;
    uint32_t vt4slot=base+0x58FC0; uint32_t cur=*(volatile uint32_t*)vt4slot; say("cur vt[4]=%08x",cur);
    uintptr_t page=((uintptr_t)vt4slot)&~0xFFFu;
    int pr=mprotect((void*)page,0x2000,PROT_READ|PROT_WRITE|PROT_EXEC); say("mprotect=%d",pr);
    if(pr) { say("mpfail errno=%d",errno); goto out; }
    uint32_t real=base+0xEFC0; *(volatile uint32_t*)(vt4slot)=real|1u; /* thumb */ 
    say("restored vt[4]=%08x",*(volatile uint32_t*)vt4slot);
    mprotect((void*)page,0x2000,PROT_READ);
    say("unhook done");
out: if(rf){fclose(rf);rf=NULL;}
}
