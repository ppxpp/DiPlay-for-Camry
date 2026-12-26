cmake_minimum_required(VERSION 3.10.2)
project(ipod_probe C)

add_library(ipod_probe SHARED ipod_probe_jni.c)

find_library(log-lib log)
find_library(dl-lib dl)

target_link_libraries(ipod_probe ${log-lib} ${dl-lib})