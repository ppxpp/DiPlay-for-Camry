/* L1-220: 在 connectmanager 内 hook fopen/open/openat，把 .../usb2/2-1/2-1.1/<attr>
 * 重定向到 /data/local/tmp/fakeusb/<attr>，从而"伪造"一台 Apple USB 设备。 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <sys/mman.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef FILE* (*FopenFn)(const char*,const char*);
typedef int (*OpenFn)(const char*,int,...);
typedef int (*OpenatFn)(int,const char*,int,...);
static FopenFn o_fopen; static OpenFn o_open; static OpenatFn o_openat;
static char* remap(const char* p,char* buf,size_t n){
    const char* k=strstr(p,"/2-1.1/");
    if(!k) return 0;
    const char* a=k+strlen("/2-1.1/");
    snprintf(buf,n,"/data/local/tmp/fakeusb/%s",a);
    return buf;
}
static FILE* my_fopen(const char* p,const char* m){
    char b[256]; char* r=remap(p,b,sizeof(b));
    if(r){ FILE* f=o_fopen(r,m); jam("HOOK fopen(%s) -> %s = %p",p,r,f); return f; }
    return o_fopen(p,m);
}
static int my_open(const char* p,int fl,...){ mode_t md=0; va_list ap; va_start(ap,fl); md=va_arg(ap,int); va_end(ap);
    char b[256]; char* r=remap(p,b,sizeof(b));
    if(r){ int fd=o_open(r,fl,md); jam("HOOK open(%s) -> %s = %d",p,r,fd); return fd; }
    return o_open(p,fl,md);
}
static int my_openat(int d,const char* p,int fl,...){ mode_t md=0; va_list ap; va_start(ap,fl); md=va_arg(ap,int); va_end(ap);
    char b[256]; char* r=remap(p,b,sizeof(b));
    if(r){ int fd=o_openat(d,r,fl,md); jam("HOOK openat(%s) -> %s = %d",p,r,fd); return fd; }
    return o_openat(d,p,fl,md);
}
static uint32_t find_base(const char* n){ FILE* f=fopen("/proc/self/maps","r"); if(!f) return 0; char l[512]; uint32_t bb=0;
  while(fgets(l,sizeof(l),f)){ if(strstr(l,n)){ unsigned long s,e,o; char p[8]; if(sscanf(l,"%lx-%lx %7s %lx",&s,&e,p,&o)==4&&o==0){ bb=(uint32_t)s; break; } } } fclose(f); return bb; }
__attribute__((constructor)) void init(void){
    jam("=== l1_220 loaded pid=%d",getpid());
    uint32_t b=find_base("/system/bin/connectmanager");
    jam("base=%08x",b); if(!b) return;
    uintptr_t pf=b+0x30e78, po=b+0x30f80, pa=b+0x30eb8;
    mprotect((void*)(pf&~0xfffUL),0x2000,PROT_READ|PROT_WRITE|PROT_EXEC);
    o_fopen=(FopenFn)*(uintptr_t*)pf; o_open=(OpenFn)*(uintptr_t*)po; o_openat=(OpenatFn)*(uintptr_t*)pa;
    jam("orig fopen=%p open=%p openat=%p",o_fopen,o_open,o_openat);
    if(!o_fopen||!o_open||!o_openat){ jam("orig null, abort"); return; }
    *(uintptr_t*)pf=(uintptr_t)my_fopen; *(uintptr_t*)po=(uintptr_t)my_open; *(uintptr_t*)pa=(uintptr_t)my_openat;
    jam("hooks installed");
}
