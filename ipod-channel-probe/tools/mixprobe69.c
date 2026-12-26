#include <stdio.h>
#include <unistd.h>
#include <android/log.h>
__attribute__((constructor)) void init(void){
    __android_log_print(ANDROID_LOG_INFO,"MixProbe69","loaded pid=%d uid=%d gid=%d",getpid(),getuid(),getgid());
}
