#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <pthread.h>
#include <android/log.h>
#define TAG "PCMTrace70"
static int readstate(const char* f,char* out,int n){
    FILE* p=fopen(f,"r"); if(!p){snprintf(out,n,"open_err");return -1;}
    char l[128]; int st=0;
    if(fgets(l,sizeof l,p)){ char* nl=strchr(l,'\n'); if(nl)*nl=0; snprintf(out,n,"%s",l); st=strstr(l,"RUNNING")?1:0; }
    fclose(p); return st;
}
static void* thr(void* a){
    char s0[128],s1[128],s2[128],s3[128],prev[600]="";
    char h1[256]="";
    for(int i=0;i<900;i++){
        readstate("/proc/asound/card0/pcm0p/sub0/status",s0,sizeof s0);
        readstate("/proc/asound/card1/pcm0p/sub0/status",s1,sizeof s1);
        readstate("/proc/asound/card2/pcm0p/sub0/status",s2,sizeof s2);
        readstate("/proc/asound/card3/pcm0p/sub0/status",s3,sizeof s3);
        char cur[600];
        snprintf(cur,sizeof cur,"c0[%s] c1[%s] c2[%s] c3p[%s] %s",s0,s1,s2,s3,h1);
        if(strcmp(cur,prev)){
            __android_log_print(ANDROID_LOG_INFO,TAG,"t%d %s",i,cur);
            strcpy(prev,cur);
            if(strstr(s1,"RUNNING")){
                FILE* p=fopen("/proc/asound/card1/pcm0p/sub0/hw_params","r");
                if(p){ char b[256]; size_t k=fread(b,1,sizeof b-1,p); b[k]=0; fclose(p);
                    for(size_t j=0;j<k;j++) if(b[j]=='\n') b[j]=' ';
                    snprintf(h1,sizeof h1,"hw1[%s]",b); }
            } else h1[0]=0;
        }
        usleep(200000);
    }
    return 0;
}
__attribute__((constructor)) void init(void){
    __android_log_print(ANDROID_LOG_INFO,TAG,"loaded pid=%d",getpid());
    pthread_t t; if(pthread_create(&t,0,thr,0)==0) pthread_detach(t);
}
