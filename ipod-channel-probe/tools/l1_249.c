#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <time.h>
#define LOGF "/data/local/tmp/l1_249.log"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
static void* run_thread(void* a){
    sleep(1);
    FILE* m=fopen("/proc/self/maps","r"); if(!m){jam("no maps");return 0;}
    char l[512]; int inIpod=0;
    while(fgets(l,sizeof l,m)){
        if(strstr(l,"libipod.so")||strstr(l,"libipod_testmode")){ jam("MAP %s",l); inIpod=1; continue; }
        if(inIpod){ jam("NEXT %s",l); inIpod=0; }
    }
    fclose(m);
    jam("done");
    return 0;
}
__attribute__((constructor)) void init(void){
    jam("=== l1_249 loaded pid=%d",getpid());
    pthread_t t; pthread_create(&t,0,run_thread,0);
}
