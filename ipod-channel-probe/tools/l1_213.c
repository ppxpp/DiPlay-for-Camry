/* L1-213: 真实 hidraw0（虚拟 Apple HID）在场时，走完"就绪+203可用+门控解除"，
 * 然后从外部发起 change2Source(203)，看 MCU 是否回 TPD2。 */
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <pthread.h>
#include <dlfcn.h>
#define LOGF "/data/local/tmp/smm_hijack_result.txt"
static void jam(const char* fmt,...){FILE* f=fopen(LOGF,"a");if(!f)return;va_list ap;va_start(ap,fmt);vfprintf(f,fmt,ap);va_end(ap);fputc('\n',f);fclose(f);}
typedef void** (*SelfFn)(void);
typedef int (*Conn4Fn)(void*,int,int,const char*,int);
typedef void (*SrcCreateFn)(void* out,const void* listener);
typedef int (*RegFn)(void* self,const void* item);
typedef int (*SetStsFn)(void* self,int id,int sts);
typedef void (*Str8Ctor)(void* obj,const char* s);
typedef void (*MmCreateFn)(void* out,const void* listener);
typedef int (*CautionFn)(void* self);
__attribute__((constructor)) void init(void){
    jam("=== l1_213 loaded pid=%d",getpid());
    void* S=dlopen("libSmartPhoneDeviceService.so",RTLD_NOW|RTLD_NOLOAD);
    void* M=dlopen("libmediamanager.so",RTLD_NOW|RTLD_NOLOAD);
    void* U=dlopen("libutils.so",RTLD_NOW|RTLD_NOLOAD);
    if(S){ SelfFn sf=(SelfFn)dlsym(S,"_ZN7android23SmartPhoneDeviceService4selfEv");
           Conn4Fn cf=(Conn4Fn)dlsym(S,"_ZN7android23SmartPhoneDeviceService16usb_connect4iPodEiiPKcb");
           if(sf&&cf){ void** sl=sf(); if(sl&&*sl){ void* spd=*sl; *((uint8_t*)spd+0x64)=0;
               jam("usb_connect4iPod(hidraw0)=%d", cf(spd,0,0,"/dev/hidraw0",0)); } } }
    if(M){ SrcCreateFn sc=(SrcCreateFn)dlsym(M,"_ZN7android6Source6createERKNS_2spINS_15ISourceListenerEEE");
           RegFn rg=(RegFn)dlsym(M,"_ZN7android6Source14registerSourceERKNS_12MMSourceItemE");
           SetStsFn ss=(SetStsFn)dlsym(M,"_ZN7android6Source14setMediaStatusEii");
           MmCreateFn mc=(MmCreateFn)dlsym(M,"_ZN7android12MediaManager6createERKNS_2spINS_21IMediaManagerListenerEEE");
           CautionFn ci=(CautionFn)dlsym(M,"_ZN7android12MediaManager14onUICautionEndEv");
           Str8Ctor s8=U?(Str8Ctor)dlsym(U,"_ZN7android7String8C1EPKc"):0;
           uint32_t sp=0,nul=0;
           if(sc) sc(&sp,&nul);
           if(sp&&rg&&s8){ uint32_t o[2]={0,0}; s8(o,"ipod1"); struct{uint32_t a,b,c,d;} it; it.a=0; it.b=(uint32_t)(uintptr_t)o; it.c=2; it.d=0;
               jam("registerSource=%d", rg((void*)(uintptr_t)sp,&it)); }
           if(sp&&ss) jam("setMediaStatus(203,3)=%d", ss((void*)(uintptr_t)sp,203,3));
           if(mc&&ci){ uint32_t ms=0; mc(&ms,&nul); if(ms) jam("onUICautionEnd=%d", ci((void*)(uintptr_t)ms)); }
    }
    jam("l1_213 done");
}
