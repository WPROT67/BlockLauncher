#include <jni.h>
#include <cstdint>
#include <fstream>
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

bool compatible_elf(const std::string& path) {
    std::ifstream input(path, std::ios::binary);
    unsigned char header[20] = {};
    if (!input.read(reinterpret_cast<char*>(header), sizeof(header))) return false;
    if (header[0] != 0x7f || header[1] != 'E' || header[2] != 'L' || header[3] != 'F') return false;
    if (header[5] != 1) return false; // Android runtime packages are little-endian.
#if defined(__aarch64__)
    return header[4] == 2 && header[18] == 183 && header[19] == 0;
#elif defined(__arm__)
    return header[4] == 1 && header[18] == 40 && header[19] == 0;
#elif defined(__x86_64__)
    return header[4] == 2 && header[18] == 62 && header[19] == 0;
#elif defined(__i386__)
    return header[4] == 1 && header[18] == 3 && header[19] == 0;
#else
    return false;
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

    struct RuntimeLibrary {
        const char* name;
        std::vector<std::string> paths;
        bool required;
    };
    const std::vector<RuntimeLibrary> libraries = {
        {"libjli.so", {"lib/libjli.so"}, true},
        {"libjvm.so", {"lib/server/libjvm.so", "lib/aarch64/server/libjvm.so",
                       "lib/arm/server/libjvm.so", "lib/amd64/server/libjvm.so",
                       "lib/i386/server/libjvm.so"}, true},
        {"libjava.so", {"lib/libjava.so"}, true},
        {"libverify.so", {"lib/libverify.so"}, true},
        {"libnet.so", {"lib/libnet.so"}, true},
        {"libnio.so", {"lib/libnio.so"}, true},
        {"libawt_headless.so", {"lib/libawt_headless.so"}, false},
        {"libfontmanager.so", {"lib/libfontmanager.so"}, false}
    };

    std::string result = std::string("Предварительная проверка Android JVM • ABI: ") + device_abi() + "\n";
    int present = 0;
    int missingRequired = 0;
    for (const auto& library : libraries) {
        bool found = false;
        bool validElf = false;
        std::string foundPath;
        for (const auto& relative : library.paths) {
            const std::string fullPath = root + "/" + relative;
            struct stat info {};
            if (stat(fullPath.c_str(), &info) == 0 && S_ISREG(info.st_mode)) {
                found = true;
                foundPath = relative;
                validElf = compatible_elf(fullPath);
                break;
            }
        }
        if (found && validElf) {
            result += "[OK] ";
            result += library.name;
            result += " • ";
            result += foundPath;
            result += "\n";
            ++present;
        } else {
            result += library.required ? "[НЕТ/ОШИБКА ELF] " : "[необязательно] ";
            result += library.name;
            result += "\n";
            if (library.required) ++missingRequired;
        }
    }
    result += "Проверено: " + std::to_string(present) + "/" +
              std::to_string(libraries.size()) + " библиотек с совместимым ELF.\n";
    result += "Обязательных проблем: " + std::to_string(missingRequired) + ".\n";
    result += "Это статическая проверка файлов. Библиотеки не загружались; JVM не запускалась.";
    return env->NewStringUTF(result.c_str());
}
