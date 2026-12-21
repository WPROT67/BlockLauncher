cmake_minimum_required(VERSION 3.22.1)
project(blocklauncher)

add_library(
    blocklauncher
    SHARED
    native_bridge.cpp
    native_egl_window.cpp
)

find_library(android_log log)
find_library(android_dl dl)
find_library(android_egl EGL)
find_library(android_gles GLESv3)
find_library(android_native android)

target_compile_features(blocklauncher PRIVATE cxx_std_17)
target_compile_options(blocklauncher PRIVATE -Wall -Wextra -Werror)
target_link_libraries(blocklauncher ${android_log} ${android_dl} ${android_native} ${android_egl} ${android_gles})

# Standalone PIE executable; package it under jniLibs so PackageManager extracts it
# into nativeLibraryDir where Android can execute packaged native programs.
set(JVM_HELPER_OUTPUT_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}")
file(MAKE_DIRECTORY "${JVM_HELPER_OUTPUT_DIR}")

add_executable(blocklauncher_jvm_helper jvm_helper.c)
set_target_properties(blocklauncher_jvm_helper PROPERTIES
    PREFIX ""
    OUTPUT_NAME "libblocklauncher_jvm_helper.so"
    SUFFIX ""
    RUNTIME_OUTPUT_DIRECTORY "${JVM_HELPER_OUTPUT_DIR}"
)
target_compile_options(blocklauncher_jvm_helper PRIVATE -Wall -Wextra -Werror)
target_link_libraries(blocklauncher_jvm_helper ${android_dl} ${android_egl} ${android_gles})
