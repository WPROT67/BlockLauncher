#include <jni.h>
#include <string>

namespace {
const char* device_abi() {
#if defined(__aarch64__)
    return "arm64-v8a";
#elif defined(__arm__)
    return "armeabi-v7a";
#elif defined(__x86_64__)
    return "x86_64";
#elif defined(__i386__)
    return "x86";
#else
    return "unknown";
#endif
}
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_blocklauncher_app_NativeRuntimeBridge_nativeBridgeInfo(
        JNIEnv* env,
        jobject /* thiz */) {
    const std::string info =
            std::string("JNI bridge активен • ABI: ") + device_abi() +
            " • Android API: " + std::to_string(__ANDROID_API__);
    return env->NewStringUTF(info.c_str());
}
