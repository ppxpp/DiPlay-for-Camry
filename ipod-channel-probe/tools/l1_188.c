/* L1-188: 定位 iapTaskLibInit() 返回 -1 的具体原因：
 * 测 sched_get_priority_max/min 各策略值，以及 pthread_mutex_init。
 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <sched.h>
#include <pthread.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
__attribute__((constructor)) void init(void){
    jam("=== l1_188 loaded pid=%d tid=%d",getpid(),gettid());
    for(int pol=0;pol<=2;pol++) jam("sched_get_priority_max(%d)=%d  min=%d",pol,sched_get_priority_max(pol),sched_get_priority_min(pol));
    pthread_mutex_t m; int r=pthread_mutex_init(&m,0);
    jam("pthread_mutex_init = %d", r);
    if(r==0) pthread_mutex_destroy(&m);
    jam("l1_188 done");
}
