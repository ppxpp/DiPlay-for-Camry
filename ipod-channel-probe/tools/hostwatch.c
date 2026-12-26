/* hostwatch: 等待 USB1(ci_hdrc.0) 进入 host 模式后，自动跑 TP49+TP50 0x1F 探针。
 * 运行: setsid nohup /data/local/tmp/hostwatch >/dev/null 2>&1 &
 */
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>
#include <time.h>
#define LOG "/data/local/tmp/hostmode_test.log"
static void say(const char* s){ FILE* f=fopen(LOG,"a"); if(f){ time_t t=time(0); fprintf(f,"[%ld] %s\n",(long)t,s); fclose(f);} }
int main(void){
    say("hostwatch start");
    system("chmod 666 " LOG " 2>/dev/null");
    for (int i=1;i<=7200;i++){
        if (access("/sys/bus/usb/devices/usb1",F_OK)==0){
            say("usb1 appeared -> run probe");
            system("ls -1 /sys/bus/usb/devices >> " LOG " 2>&1");
            system("cat /sys/class/udc/ci_hdrc.0/state >> " LOG " 2>&1");
            system("pkill -9 frida16 2>/dev/null");
            system("rm -f /data/local/tmp/mcu.log; touch /data/local/tmp/mcu.log; chmod 666 /data/local/tmp/mcu.log");
            system("setsid nohup /data/local/tmp/frida16 -p $(pidof sysd) -s /data/local/tmp/mcu_sniff3.js -R qjs >/dev/null 2>&1 &");
            sleep(3);
            system("setsid nohup /data/local/tmp/frida16 -p $(pidof SMARTPHONEPlayer) -s /data/local/tmp/ipod_native3.js -R qjs >/dev/null 2>&1 &");
            sleep(8);
            say("mcu frames:");
            system("cat /data/local/tmp/mcu.log >> " LOG " 2>&1");
            say("logcat:");
            system("logcat -b all -d 2>/dev/null | grep -E 'TP50 D0.00 D1.1F|TPD2 D0.1F|IpodLib|IOSMgr|BitDataChanged|sourceOnOff' | tail -40 >> " LOG " 2>&1");
            say("done");
            return 0;
        }
        if (i%60==0){ FILE* f=fopen(LOG,"a"); if(f){ fprintf(f,"alive %d\n",i); fclose(f);} }
        sleep(1);
    }
    say("timeout");
    return 0;
}
