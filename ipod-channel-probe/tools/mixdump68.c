#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <android/log.h>
#define TAG "MixDump68"
static void run(const char* cmd){
    __android_log_print(ANDROID_LOG_INFO,TAG,"CMD: %s",cmd);
    FILE* p=popen(cmd,"r"); if(!p){__android_log_print(ANDROID_LOG_INFO,TAG,"popen failed");return;}
    char line[512]; int n=0;
    while(fgets(line,sizeof(line),p)&&n<400){ size_t l=strlen(line); if(l&&line[l-1]=='\n')line[l-1]=0; __android_log_print(ANDROID_LOG_INFO,TAG,"%s",line); n++; }
    pclose(p); __android_log_print(ANDROID_LOG_INFO,TAG,"done lines=%d",n);
}
__attribute__((constructor)) void init(void){
    __android_log_print(ANDROID_LOG_INFO,TAG,"loaded pid=%d uid=%d gid=%d",getpid(),getuid(),getgid());
    run("tinymix -D 0 2>&1");
    run("tinymix -D 1 2>&1");
    __android_log_print(ANDROID_LOG_INFO,TAG,"exit");
}
