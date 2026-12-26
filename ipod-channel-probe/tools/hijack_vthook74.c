#include <dlfcn.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <sys/mman.h>
#include <errno.h>
#include <android/log.h>
#define TAG "VtHook74"
#define RESULT "/data/smm_hijack74.txt"
static FILE* rf;
static void say(const char* fmt,...){char b[400];va_list ap;va_start(ap,fmt);vsnprintf(b,sizeof(b),fmt,ap);va_end(ap);__android_log_print(ANDROID_LOG_INFO,TAG,"%s",b);if(rf){fprintf(rf,"%s\n",b);fflush(rf);}}
static uint32_t g_base; static uint32_t g_orig_vt4;
typedef void*(*GetMMFn)(void);
typedef int(*Int2Fn)(void*,int);
typedef int(*Int3Fn)(void*,int,int);
typedef void(*TokFn)(void*,void*,int);
static GetMMFn g_getMM; static Int2Fn g_getStatus,g_getCur; static Int3Fn g_setStatus,g_sourceAck; static TokFn g_getTok;
static int mapof(int id){ int(*f)(void*,int)=(int(*)(void*,int))(uintptr_t)((g_base+0x190f8)|1u); return f(0,id); }
static uint32_t mapTbl(void){ return *(volatile uint32_t*)(uintptr_t)(g_base+0x5C9D8); }
static void dumpMap(void){
    uint32_t p=mapTbl(); say("MAP ptr=%08x",p); if(p<0x1000||p>0xf0000000) return;
    uintptr_t pg=((uintptr_t)p)&~0xFFFu; mprotect((void*)pg,0x3000,PROT_READ|PROT_WRITE);
    for(int i=0;i<14;i++){ unsigned char* e=(unsigned char*)(uintptr_t)(p+12*i);
        say("MAP[%02d]@%08x %08x %08x %08x b4=%d b5=%d b8=%d",
            i,(uint32_t)(uintptr_t)e,*(uint32_t*)e,*(uint32_t*)(e+4),*(uint32_t*)(e+8),e[4],e[5],e[8]);}
}
static int ensureMap(int id){
    uint32_t p=mapTbl(); if(p<0x1000||p>0xf0000000) return -1;
    for(int i=0;i<14;i++){ unsigned char* e=(unsigned char*)(uintptr_t)(p+12*i);
        if(e[5]==(unsigned char)id){ int v=*(int*)e; say("MAP existing[%d] id=%d -> %d",i,id,v); return v; } }
    uintptr_t pg=((uintptr_t)p)&~0xFFFu; mprotect((void*)pg,0x3000,PROT_READ|PROT_WRITE);
    for(int i=0;i<14;i++){ unsigned char* e=(unsigned char*)(uintptr_t)(p+12*i);
        if(*(uint32_t*)e==0 && *(uint32_t*)(e+4)==0 && *(uint32_t*)(e+8)==0){
            e[5]=(unsigned char)id; *(uint32_t*)e=(uint32_t)id;
            say("MAP filled slot %d: id=%d v=%d readb5=%d",i,id,id,(int)e[5]); return id; } }
    say("MAP no free slot"); return 0;
}

static void patch_identity(void){
    unsigned char* f=(unsigned char*)(uintptr_t)(g_base+0x190f8);
    say("patch map fn @%08x bytes0=%02x%02x%02x%02x", (uint32_t)(uintptr_t)f, f[0],f[1],f[2],f[3]);
    uintptr_t pg=((uintptr_t)g_base+0x190f8)&~0xFFFu;
    int pr=mprotect((void*)pg,0x1000,PROT_READ|PROT_WRITE|PROT_EXEC);
    if(pr){ say("map mprotect fail %d",pr); return; }
    unsigned char code[4]={0x08,0x46,0x70,0x47}; /* mov r0,r1 ; bx lr */
    memcpy(f,code,4); __builtin___clear_cache((char*)f,(char*)f+4);
    say("patched map fn bytes=%02x%02x%02x%02x map203=%d", f[0],f[1],f[2],f[3], mapof(203));
    mprotect((void*)pg,0x1000,PROT_READ|PROT_EXEC);
}


#include <pthread.h>
#include <sys/stat.h>
static void* g_sw=0;
static volatile int g_swept=0;
static void* sweep_thread(void* a){
    void* sw=g_sw; if(!sw) return 0;
    void* proxy=*(void**)((char*)sw+0x7c);
    if(!proxy){ say("SWEEP: proxy NULL"); return 0; }
    FILE* f=fopen("/data/mcusweep.txt","w"); if(!f) return 0;
    fprintf(f,"sweep start proxy=%p\n", proxy); fflush(f);
    unsigned (*mapfn)(void*,int)=(unsigned(*)(void*,int))(uintptr_t)((g_base+0x19120)|1u);
    void (*chgfn)(void*,int,int)=(void(*)(void*,int,int))(uintptr_t)((g_base+0x18a18)|1u);
    int ids[]={200,201,202,203,204,205,206,207,208,300,301,302,303};
    for(unsigned i=0;i<sizeof(ids)/sizeof(ids[0]);i++){
        unsigned c=mapfn(0,ids[i]);
        fprintf(f,"map %d -> 0x%02X\n", ids[i], c); fflush(f);
    }
    unsigned codes[]={0x00,0x18,0x19,0x1A,0x1B,0x1C,0x1D,0x1E,0x1F,0x20,0x21,0x22,0x23,0x30};
    for(unsigned i=0;i<sizeof(codes)/sizeof(codes[0]);i++){
        fprintf(f,"CHG 0x%02X\n", codes[i]); fflush(f);
        chgfn(proxy, 1, (int)codes[i]);
        usleep(1200*1000);
    }
    fprintf(f,"restore CHG 0x1B\n"); fflush(f);
    chgfn(proxy, 1, 0x1B);
    fprintf(f,"sweep done\n"); fclose(f); chmod("/data/mcusweep.txt",0666);
    return 0;
}

__attribute__((noinline)) static int my_stub(void* self,int display,int sourceId){
    say("STUB hit self=%p disp=%d src=%d",self,display,sourceId);
    if(sourceId==0){
        void* mm0=g_getMM?g_getMM():0; int cur0=(mm0&&g_getCur)?g_getCur(mm0,display):-1;
        say("src=0 request, cur=%d",cur0);
        if(cur0==203){ say("SWALLOW revert-to-0 while cur=203"); return 0; }
    }
    if(sourceId!=203){ if(g_orig_vt4) return ((Int3Fn)(uintptr_t)g_orig_vt4)(self,display,sourceId); return -1; }
    void* svc=*(void**)((char*)self+0x10); void* sw=svc?*(void**)((char*)svc+0x28):0; void* mm=g_getMM?g_getMM():0;
    say("svc=%p sw=%p mm=%p",svc,sw,mm);
    int st=mm&&g_getStatus?g_getStatus(mm,203):-2; int cur=mm&&g_getCur?g_getCur(mm,1):-2;
    say("pre status203=%d cur=%d map203=%d",st,cur,mapof(203));
    if(mm&&g_getTok){ uint32_t buf[8]; memset(buf,0xEE,sizeof(buf)); g_getTok(buf,mm,203);
        char* p=(char*)buf[0]; say("token='%s'",(p&&(uintptr_t)p>0x1000)?p:"(null)"); }
    if(sw){ say("b95=%d b96=%d b97=%d",(int)*(unsigned char*)((char*)sw+0x95),(int)*(unsigned char*)((char*)sw+0x96),(int)*(unsigned char*)((char*)sw+0x97)); }
    dumpMap();
    if(sw&&g_setStatus){ int sr=g_setStatus(sw,203,3); say("setMediaStatus(203,3)->%d now=%d",sr,mm&&g_getStatus?g_getStatus(mm,203):-2); }
    if(sw){ *(unsigned char*)((char*)sw+0x96)=1; say("force b96=1"); }
    int mv=mapof(203); say("map203 now=%d",mv);
    if(mv==0){ ensureMap(203); patch_identity(); mv=mapof(203); say("after identity patch map203=%d",mv); }
    int r=-999; if(g_orig_vt4){ r=((Int3Fn)(uintptr_t)g_orig_vt4)(self,display,203); say("orig change2Source -> %d",r); }
    if(mm) say("after orig cur=%d status=%d",g_getCur?g_getCur(mm,1):-2,g_getStatus?g_getStatus(mm,203):-2);
    if(r==0 && mv>0 && sw && g_sourceAck){ int ar=g_sourceAck(sw,display,203); say("onSourceAck -> %d",ar); }
    else say("ack skipped (r=%d mv=%d)",r,mv);
    if(mm) say("final cur=%d status=%d",g_getCur?g_getCur(mm,1):-2,g_getStatus?g_getStatus(mm,203):-2);
    return r;
}
__attribute__((constructor)) void init(void){
    rf=fopen(RESULT,"w"); say("vthook74 loaded pid=%d uid=%d",getpid(),getuid());
    uint32_t base=0; FILE* m=fopen("/proc/self/maps","r"); char line[512];
    while(m&&fgets(line,sizeof(line),m)){ if(strstr(line,"/system/bin/mediamanager")&&strstr(line,"r-xp")){ sscanf(line,"%x",&base); break; } }
    if(m)fclose(m); g_base=base; say("mmbase=%08x",base); if(!base)goto out;
    uint32_t vt4=base+0x58FC0; uint32_t orig=base+0xFFC1u; say("vt4slot=%08x cur=%08x use_real=%08x",vt4,*(volatile uint32_t*)vt4,orig);
    if(!orig){say("vt4==0");goto out;} g_orig_vt4=orig;
    g_getMM=(GetMMFn)((base+0x1958c)|1u); g_getStatus=(Int2Fn)((base+0x19ae4)|1u); g_getCur=(Int2Fn)((base+0x1971c)|1u);
    g_setStatus=(Int3Fn)((base+0x15afc)|1u); g_sourceAck=(Int3Fn)((base+0x16860)|1u); g_getTok=(TokFn)((base+0x19c54)|1u);
    uintptr_t pg=((uintptr_t)vt4)&~0xFFFu; int pr=mprotect((void*)pg,0x2000,PROT_READ|PROT_WRITE|PROT_EXEC); say("mprotect=%d",pr);
    if(pr){goto out;} *(volatile uint32_t*)vt4=(uint32_t)(uintptr_t)&my_stub;
    say("patched vt4=%08x readback=%08x",(uint32_t)(uintptr_t)&my_stub,*(volatile uint32_t*)vt4); mprotect((void*)pg,0x2000,PROT_READ);
    say("HOOK74 INSTALLED");
out: if(0){}
}
