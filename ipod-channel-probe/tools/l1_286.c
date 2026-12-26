#include <stdio.h>
#include <unistd.h>
__attribute__((constructor)) void init(void){
    FILE* f=fopen("/data/local/tmp/probe286.log","a");
    if(f){ fprintf(f,"hello pid=%d\n",getpid()); fclose(f); }
}
