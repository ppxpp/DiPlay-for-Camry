#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <sys/stat.h>
static int readstate(const char* f,char* out,int n){
    FILE* p=fopen(f,"r"); if(!p){snprintf(out,n,"open_err");return -1;}
    char l[128]; int st=0;
    if(fgets(l,sizeof l,p)){ char* nl=strchr(l,'\n'); if(nl)*nl=0; snprintf(out,n,"%s",l); st=strstr(l,"RUNNING")?1:0; }
    fclose(p); return st;
}
static void* thr(void* a){
    FILE* f=fopen("/data/pcmtrace.txt","w"); if(!f) return 0;
    fprintf(f,"start pid=%d ui=%d\n",getpid(),getuid()); fflush(f);
    char s0[128],s1[128],s2[128],s3[128],prev[700]="";
    char h1[300]="";
    for(int i=0;i<1200;i++){
        readstate("/proc/asound/card0/pcm0p/sub0/status",s0,sizeof s0);
        readstate("/proc/asound/card1/pcm0p/sub0/status",s1,sizeof s1);
        readstate("/proc/asound/card2/pcm0p/sub0/status",s2,sizeof s2);
        readstate("/proc/asound/card3/pcm0p/sub0/status",s3,sizeof s3);
        char cur[700];
        snprintf(cur,sizeof cur,"%d c0[%s] c1[%s] c2[%s] c3p[%s] %s",i,s0,s1,s2,s3,h1);
        if(strcmp(cur,prev)){ fprintf(f,"%s\n",cur); fflush(f); strcpy(prev,cur);
            if(strstr(s1,"RUNNING")){
                FILE* p=fopen("/proc/asound/card1/pcm0p/sub0/hw_params","r");
                if(p){ char b[256]; size_t k=fread(b,1,sizeof b-1,p); b[k]=0; fclose(p);
                    for(size_t j=0;j<k;j++) if(b[j]=='\n') b[j]=' ';
                    snprintf(h1,sizeof h1,"hw1[%s]",b); }
            } else h1[0]=0;
        }
        usleep(200000);
    }
    fprintf(f,"end\n"); fclose(f); chmod("/data/pcmtrace.txt",0666);
    return 0;
}
__attribute__((constructor)) void init(void){
    FILE* f=fopen("/data/pcmtrace_boot.txt","w");
    if(f){ fprintf(f,"loaded pid=%d uid=%d\n",getpid(),getuid()); fclose(f); chmod("/data/pcmtrace_boot.txt",0666); }
    pthread_t t; if(pthread_create(&t,0,thr,0)==0) pthread_detach(t);
}
