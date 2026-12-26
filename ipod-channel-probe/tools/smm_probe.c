#include <binder/IServiceManager.h>
#include <binder/Parcel.h>
#include <utils/RefBase.h>
#include <utils/String16.h>
#include <binder/ProcessState.h>
#include <binder/IPCThreadState.h>
#include <stdio.h>
#include <stdlib.h>

using namespace android;

int main(int argc, char **argv) {
    int code = argc > 1 ? atoi(argv[1]) : 3;
    int usbIndex = argc > 2 ? atoi(argv[2]) : 0;
    int deviceOrCard = argc > 3 ? atoi(argv[3]) : 0;
    int bAutoOn = argc > 4 ? atoi(argv[4]) : 1;

    // Initialize binder thread pool
    sp<ProcessState> proc(ProcessState::self());
    proc->startThreadPool();

    sp<IServiceManager> sm = defaultServiceManager();
    if (sm == NULL) { printf("no service manager\n"); return 1; }
    sp<IBinder> binder = sm->getService(String16("android.SmartPhoneDeviceService"));
    if (binder == NULL) { printf("service not found\n"); return 1; }
    printf("got service: %p\n", binder.get());

    Parcel data, reply;
    data.writeInterfaceToken(String16("android.SmartPhoneDeviceService"));

    switch (code) {
        case 1: // usb_connect(int usbIndex, int deviceType, String hidPath)
            data.writeInt32(usbIndex);
            data.writeInt32(deviceOrCard);
            data.writeString16(String16("ipod-test"));
            printf("calling usb_connect(usbIndex=%d, deviceType=%d, hidPath=ipod-test)\n", usbIndex, deviceOrCard);
            break;
        case 2: // usb_disconnect(int usbIndex)?
            data.writeInt32(usbIndex);
            printf("calling usb_disconnect(usbIndex=%d)\n", usbIndex);
            break;
        case 3: // usb_connect4iPod(int usbIndex, int alsaCardNo, String hidDevPath, bool bAutoOnEnable)?
            data.writeInt32(usbIndex);
            data.writeInt32(deviceOrCard);
            data.writeString16(String16("ipod-test"));
            data.writeInt32(bAutoOn);
            printf("calling usb_connect4iPod(usbIndex=%d, alsaCardNo=%d, hidPath=ipod-test, bAutoOn=%d)\n", usbIndex, deviceOrCard, bAutoOn);
            break;
        default:
            printf("unknown code %d\n", code);
            return 1;
    }

    status_t err = binder->transact(code, data, &reply);
    printf("transact(%d) = %d (%s)\n", code, err, strerror(-err));
    if (err == NO_ERROR) {
        printf("reply: %d bytes\n", (int)reply.dataSize());
    }

    IPCThreadState::self()->joinThreadPool();
    return 0;
}