#include <stdio.h>
#include <string.h>
#include <dirent.h>
#include <unistd.h>
#define RESULT "/data/local/tmp/smm_hijack_result.txt"
static char* rd1(const char*path,char*o,int n){FILE*f=fopen(path,"r");if(!f){o[0]=0;return o;}if(!fgets(o,n,f))o[0]=0;fclose(f);return o;}
__attribute__((constructor)) void init(void){
    FILE* rf=fopen(RESULT,"w"); if(!rf)return; fprintf(rf,"threads pid=%d\n",getpid()); fflush(rf);
    DIR* d=opendir("/proc/self/task"); if(!d){fclose(rf);return;}
    struct dirent* de; char p[128],comm[64],wc[128],stat[256];
    while((de=readdir(d))){ if(de->d_name[0]=='.')continue;
        snprintf(p,sizeof(p),"/proc/self/task/%s/comm",de->d_name); rd1(p,comm,sizeof(comm)); comm[strcspn(comm,"\n")]=0;
        snprintf(p,sizeof(p),"/proc/self/task/%s/wchan",de->d_name); rd1(p,wc,sizeof(wc)); wc[strcspn(wc,"\n")]=0;
        snprintf(p,sizeof(p),"/proc/self/task/%s/stat",de->d_name); rd1(p,stat,sizeof(stat));
        char stt='?'; char* rp=strrchr(stat,')'); if(rp&&rp[1]==' ')stt=rp[2];
        fprintf(rf,"%s st=%c wchan=%s\n",comm,stt,wc); fflush(rf);
    }
    closedir(d); fclose(rf);
}
