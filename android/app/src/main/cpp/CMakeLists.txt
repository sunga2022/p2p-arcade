cmake_minimum_required(VERSION 3.22.1)
project("p2parcade_libretro")

add_library(
    p2parcade_libretro
    SHARED
    libretro_jni.cpp
)

find_library(log-lib log)

target_link_libraries(
    p2parcade_libretro
    ${log-lib}
    dl
)
