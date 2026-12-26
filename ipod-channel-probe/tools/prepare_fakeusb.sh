#!/bin/bash
# 在车机上准备 /data/local/tmp/fakeusb/ ，用于 hook 2-1.1 sysfs 属性读取。
set -u
S=${1:-220739d4f21e56b6}
adb -s "$S" get-state >/dev/null 2>&1 || { echo "device not ready"; exit 1; }
adb -s "$S" shell 'mkdir -p /data/local/tmp/fakeusb && cd /data/local/tmp/fakeusb && \
 printf "05ac\n" > idVendor && \
 printf "12a8\n" > idProduct && \
 printf "Apple Inc.\n" > manufacturer && \
 printf "iPod\n" > product && \
 printf "FAKEIPOD0000001\n" > serial && \
 printf "00\n" > bDeviceClass && \
 printf "00\n" > bDeviceSubClass && \
 printf "00\n" > bDeviceProtocol && \
 printf "01\n" > bNumConfigurations && \
 printf "01\n" > bNumInterfaces && \
 printf "1\n"  > bConfigurationValue && \
 printf "480\n" > speed && \
 printf "2.00\n" > version && \
 printf "2\n" > devnum && \
 printf "2\n" > busnum && \
 printf "1\n" > authorized && \
 printf "unknown\n" > removable && \
 printf "0\n" > maxchild && \
 chmod 644 * && ls -la'
