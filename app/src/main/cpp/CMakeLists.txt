cmake_minimum_required(VERSION 3.22.1)
project(blocklauncher)

add_library(
    blocklauncher
    SHARED
    native_bridge.cpp
)

find_library(android_log log)
find_library(android_dl dl)

target_compile_features(blocklauncher PRIVATE cxx_std_17)
target_compile_options(blocklauncher PRIVATE -Wall -Wextra -Werror)
target_link_libraries(blocklauncher ${android_log} ${android_dl})
