#include <sys/stat.h>
#include <stdio.h>
#include <unistd.h>
__attribute__((constructor)) void init(void){
    FILE* f=fopen("/data/iptest71.txt","w");
    if(f){ fprintf(f,"loaded pid=%d uid=%d\n",getpid(),getuid()); fclose(f); chmod("/data/iptest71.txt",0666); }
}
