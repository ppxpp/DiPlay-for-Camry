#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>
#include <string.h>
#include <sys/wait.h>
#include <sys/stat.h>
#define LOGF "/data/mmp.log"
int main(){return 0;}
__attribute__((constructor)) void init(void){
    FILE* f=fopen(LOGF,"w"); if(f){fprintf(f,"mmp103 pid=%d uid=%d\n",getpid(),getuid());fflush(f);fclose(f);}
    int r=system("id > /data/mmp_id.txt 2>&1; (tinyplay /data/t44.wav -D 1 -d 0 > /data/mmp_tp.log 2>&1 &) ; echo started >> /data/mmp.log");
    f=fopen(LOGF,"a"); if(f){fprintf(f,"system ret=%d\n",r);fclose(f);}
    chmod("/data/mmp.log",0666); chmod("/data/mmp_id.txt",0666); chmod("/data/mmp_tp.log",0666);
}
