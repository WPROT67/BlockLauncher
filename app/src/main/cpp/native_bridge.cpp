#include <jni.h>
#include <string>
#include <sys/stat.h>
#include <vector>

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

extern "C"
JNIEXPORT jstring JNICALL
Java_com_blocklauncher_app_NativeRuntimeBridge_nativeRuntimeFiles(
        JNIEnv* env,
        jobject /* thiz */,
        jstring runtime_directory) {
    if (runtime_directory == nullptr) {
        return env->NewStringUTF("Каталог Java Runtime не передан.");
    }
    const char* raw_path = env->GetStringUTFChars(runtime_directory, nullptr);
    if (raw_path == nullptr) {
        return env->NewStringUTF("Не удалось прочитать путь Java Runtime.");
    }
    const std::string root(raw_path);
    env->ReleaseStringUTFChars(runtime_directory, raw_path);

    const std::vector<std::string> candidates = {
        "lib/server/libjvm.so",
        "lib/aarch64/server/libjvm.so",
        "lib/arm/server/libjvm.so",
        "lib/amd64/server/libjvm.so",
        "lib/i386/server/libjvm.so",
        "lib/libjli.so",
        "lib/libjava.so"
    };
    std::string result = "Проверка файлов Android Runtime (без загрузки библиотек):";
    int found = 0;
    for (const auto& relative : candidates) {
        const std::string full_path = root + "/" + relative;
        struct stat info {};
        const bool exists = stat(full_path.c_str(), &info) == 0 && S_ISREG(info.st_mode);
        if (exists) {
            result += "\\n[OK] " + relative;
            ++found;
        }
    }
    result += "\\nНайдено файлов: " + std::to_string(found);
    result += "\\nЭто только проверка наличия; dlopen/JNI_CreateJavaVM ещё не выполнялись.";
    return env->NewStringUTF(result.c_str());
}
