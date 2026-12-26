#include <stdio.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#define LOGF "/data/local/tmp/token98.log"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
__attribute__((constructor)) void init(void){
    uint32_t base=0; FILE* m=fopen("/proc/self/maps","r"); char line[512];
    while(m&&fgets(line,sizeof line,m)){ if(strstr(line,"/system/bin/mediamanager")&&strstr(line,"r-xp")){ sscanf(line,"%x",&base); break; } }
    if(m)fclose(m);
    jam("=== readtoken100 pid=%d base=%08x",getpid(),base);
    if(!base) return;
    void*(*getMM)(void)=(void*(*)(void))(uintptr_t)((base+0x1958c)|1u);
    void* mm=getMM?getMM():0;
    jam("mm=%p",mm);
    if(!mm) return;
    char* p=*(char**)((char*)mm+0x50);
    jam("mainToken ptr=%p val=%s", p, p?p:"(null)");
    char* mix=*(char**)((char*)mm+0x44);
    jam("mixToken  ptr=%p val=%s", mix, mix?mix:"(null)");
}
