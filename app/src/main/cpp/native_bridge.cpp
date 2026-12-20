#include <jni.h>
#include <cstdint>
#include <cstring>
#include <dlfcn.h>
#include <dirent.h>
#include <iterator>
#include <fstream>
#include <string>
#include <sys/stat.h>
#include <vector>
#include <utility>

namespace {
std::string find_jvm_library(const std::string& root) {
    const std::vector<std::string> known = {
        root + "/lib/server/libjvm.so",
        root + "/lib/aarch64/server/libjvm.so",
        root + "/lib/arm/server/libjvm.so",
        root + "/lib/amd64/server/libjvm.so",
        root + "/lib/i386/server/libjvm.so"
    };
    for (const auto& path : known) {
        struct stat info {};
        if (stat(path.c_str(), &info) == 0 && S_ISREG(info.st_mode)) return path;
    }

    // Some Android JRE archives nest the server directory differently.
    // Walk real directories only (do not follow symlinked directories), with
    // bounded depth and entry count to keep this diagnostic predictable.
    std::vector<std::pair<std::string, int>> pending = {{root, 0}};
    size_t visited = 0;
    while (!pending.empty() && visited < 10000) {
        auto current = pending.back();
        pending.pop_back();
        DIR* directory = opendir(current.first.c_str());
        if (directory == nullptr) continue;
        while (dirent* entry = readdir(directory)) {
            if (++visited >= 10000) break;
            const std::string name(entry->d_name);
            if (name == "." || name == "..") continue;
            const std::string path = current.first + "/" + name;
            struct stat info {};
            if (lstat(path.c_str(), &info) != 0) continue;
            if (S_ISREG(info.st_mode) && name == "libjvm.so") {
                closedir(directory);
                return path;
            }
            if (S_ISDIR(info.st_mode) && current.second < 8) {
                pending.emplace_back(path, current.second + 1);
            }
        }
        closedir(directory);
    }
    return {};
}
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
uint64_t read_le(const std::vector<unsigned char>& d, size_t o, size_t n) { if(n>8||o>d.size()||n>d.size()-o)return UINT64_MAX; uint64_t v=0; for(size_t i=0;i<n;++i)v|=static_cast<uint64_t>(d[o+i])<<(i*8); return v; }
bool has_exported_symbol(const std::string& path, const std::string& wanted) {
 std::ifstream in(path, std::ios::binary); if(!in)return false;
 std::vector<unsigned char> d((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
 if(d.size()<64||d[0]!=0x7f||d[1]!='E'||d[2]!='L'||d[3]!='F'||d[5]!=1)return false;
 bool is64=d[4]==2; if(!is64&&d[4]!=1)return false;
 uint64_t off=read_le(d,is64?40:32,is64?8:4), ent=read_le(d,is64?58:46,2), count=read_le(d,is64?60:48,2);
 if(off==UINT64_MAX||ent==0||count==0||off>d.size()||count>(d.size()-off)/ent)return false;
 for(uint64_t i=0;i<count;++i){ uint64_t s=off+i*ent; if(read_le(d,s+4,4)!=11)continue;
 uint64_t so=read_le(d,s+(is64?24:16),is64?8:4), ss=read_le(d,s+(is64?32:20),is64?8:4), link=read_le(d,s+(is64?40:24),4), se=read_le(d,s+(is64?56:36),is64?8:4);
 if(link>=count||se<(is64?24U:16U)||so>d.size()||ss>d.size()-so)continue;
 uint64_t ts=off+link*ent, to=read_le(d,ts+(is64?24:16),is64?8:4), tz=read_le(d,ts+(is64?32:20),is64?8:4); if(to>d.size()||tz>d.size()-to)continue;
 for(uint64_t p=0;p+se<=ss;p+=se){ uint64_t y=so+p, no=read_le(d,y,4), inf=read_le(d,y+(is64?4:12),1); if(no>=tz||(inf>>4)==0)continue;
 const char* name=reinterpret_cast<const char*>(d.data()+to+no); size_t rem=static_cast<size_t>(tz-no); const void* end=std::memchr(name,0,rem);
 if(end&&std::string(name,static_cast<const char*>(end)-name)==wanted)return true; }} return false;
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
        std::vector<std::string> candidatePaths = library.paths;
        if (std::string(library.name) == "libjvm.so") {
            // Match the recursive discovery used by the runtime linker probe.
            // Some Android JRE archives place libjvm.so below a nested server directory.
            candidatePaths.clear();
            const std::string discovered = find_jvm_library(root);
            if (!discovered.empty() && discovered.size() > root.size() + 1 &&
                discovered.compare(0, root.size(), root) == 0 &&
                discovered[root.size()] == '/') {
                candidatePaths.push_back(discovered.substr(root.size() + 1));
            }
        }
        for (const auto& relative : candidatePaths) {
            const std::string fullPath = root + "/" + relative;
            struct stat info {};
            if (stat(fullPath.c_str(), &info) == 0 && S_ISREG(info.st_mode)) {
                found = true;
                foundPath = relative;
                validElf = compatible_elf(fullPath);
                break;
            }
        }
        const bool jliEntryPoint = found && validElf && std::string(library.name) == "libjli.so" ? has_exported_symbol(root + "/" + foundPath, "JLI_Launch") : true;
        if (found && validElf && jliEntryPoint) {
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

extern "C"
JNIEXPORT jstring JNICALL
Java_com_blocklauncher_app_NativeRuntimeBridge_nativeProbeJli(
        JNIEnv* env,
        jobject /* thiz */,
        jstring runtime_directory) {
    if (runtime_directory == nullptr) {
        return env->NewStringUTF("Каталог Runtime не передан.");
    }
    const char* raw_path = env->GetStringUTFChars(runtime_directory, nullptr);
    if (raw_path == nullptr) {
        return env->NewStringUTF("Не удалось прочитать путь Runtime.");
    }
    const std::string library_path = std::string(raw_path) + "/lib/libjli.so";
    env->ReleaseStringUTFChars(runtime_directory, raw_path);

    dlerror();
    void* handle = dlopen(library_path.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (handle == nullptr) {
        const char* error = dlerror();
        const std::string message = std::string("Android linker не смог загрузить libjli.so: ") +
                (error != nullptr ? error : "неизвестная ошибка");
        return env->NewStringUTF(message.c_str());
    }

    dlerror();
    void* entry = dlsym(handle, "JLI_Launch");
    const char* symbol_error = dlerror();
    const bool found = entry != nullptr && symbol_error == nullptr;
    dlclose(handle);

    if (!found) {
        return env->NewStringUTF("libjli.so загрузилась, но JLI_Launch не удалось разрешить.");
    }
    return env->NewStringUTF(
            "УСПЕХ: Android linker загрузил libjli.so и разрешил JLI_Launch. "
            "Библиотека закрыта; JVM и Minecraft не запускались.");
}


extern "C"
JNIEXPORT jstring JNICALL
Java_com_blocklauncher_app_NativeRuntimeBridge_nativeProbeJvm(
        JNIEnv* env,
        jobject /* thiz */,
        jstring runtime_directory) {
    if (runtime_directory == nullptr) {
        return env->NewStringUTF("Каталог Runtime не передан.");
    }
    const char* raw_path = env->GetStringUTFChars(runtime_directory, nullptr);
    if (raw_path == nullptr) {
        return env->NewStringUTF("Не удалось прочитать путь Runtime.");
    }
    const std::string root(raw_path);
    env->ReleaseStringUTFChars(runtime_directory, raw_path);

    // Follow the Android OpenJDK bootstrap order: JLI, JVM, then core
    // runtime libraries. Keep every handle alive until symbol resolution ends.
    std::vector<void*> handles;
    auto close_handles = [&handles]() {
        for (auto it = handles.rbegin(); it != handles.rend(); ++it) {
            if (*it != nullptr) dlclose(*it);
        }
        handles.clear();
    };
    auto load_library = [&root, &handles](const std::string& relative,
                                          const std::string& label) -> std::string {
        const std::string full_path = root + "/" + relative;
        dlerror();
        void* handle = dlopen(full_path.c_str(), RTLD_NOW | RTLD_GLOBAL);
        if (handle == nullptr) {
            const char* error = dlerror();
            return "Не удалось загрузить " + label + " (" + relative + "): " +
                    (error != nullptr ? error : "неизвестная ошибка");
        }
        handles.push_back(handle);
        return {};
    };

    std::string error = load_library("lib/libjli.so", "libjli.so");
    if (!error.empty()) return env->NewStringUTF(error.c_str());

    const std::string jvm_path = find_jvm_library(root);
    if (jvm_path.empty()) {
        close_handles();
        return env->NewStringUTF("libjli.so загружена, но libjvm.so не найдена.");
    }
    const std::string relative_jvm = jvm_path.compare(0, root.size() + 1, root + "/") == 0
            ? jvm_path.substr(root.size() + 1) : jvm_path;
    error = load_library(relative_jvm, "libjvm.so");
    if (!error.empty()) {
        close_handles();
        return env->NewStringUTF(error.c_str());
    }

    const std::vector<std::pair<std::string, std::string>> support_libraries = {
        {"lib/libverify.so", "libverify.so"},
        {"lib/libjava.so", "libjava.so"},
        {"lib/libnet.so", "libnet.so"},
        {"lib/libnio.so", "libnio.so"}
    };
    for (const auto& library : support_libraries) {
        error = load_library(library.first, library.second);
        if (!error.empty()) {
            close_handles();
            return env->NewStringUTF(error.c_str());
        }
    }

    auto has_symbol = [](void* handle, const char* name) -> bool {
        if (handle == nullptr) return false;
        dlerror();
        void* symbol = dlsym(handle, name);
        const char* error = dlerror();
        return symbol != nullptr && error == nullptr;
    };

    const bool jli_launch = has_symbol(handles[0], "JLI_Launch");
    const bool create_vm = has_symbol(handles[1], "JNI_CreateJavaVM");
    const bool default_args = has_symbol(handles[1], "JNI_GetDefaultJavaVMInitArgs");
    const bool created_vms = has_symbol(handles[1], "JNI_GetCreatedJavaVMs");
    close_handles();

    if (!jli_launch || !create_vm || !default_args || !created_vms) {
        std::string missing = "Не найдены точки входа:";
        if (!jli_launch) missing += " JLI_Launch";
        if (!create_vm) missing += " JNI_CreateJavaVM";
        if (!default_args) missing += " JNI_GetDefaultJavaVMInitArgs";
        if (!created_vms) missing += " JNI_GetCreatedJavaVMs";
        return env->NewStringUTF(missing.c_str());
    }
    return env->NewStringUTF(
            "УСПЕХ: загружены libjli.so, libjvm.so, libverify.so, libjava.so, libnet.so и libnio.so; "
            "найдены JLI_Launch и все три JNI Invocation API функции "
            "(JNI_CreateJavaVM, JNI_GetDefaultJavaVMInitArgs, JNI_GetCreatedJavaVMs). "
            "Библиотеки закрыты; JLI_Launch не вызывалась, JVM и Minecraft не запускались.");
}


#include <algorithm>
#include <cstdio>
#include <fcntl.h>
#include <cstdlib>
#include <cerrno>
#include <unistd.h>
#include <signal.h>

namespace {
using JliLaunch = int (*)(int, char**, int, const char**, int, const char**,
                          const char*, const char*, const char*, const char*,
                          unsigned char, unsigned char, unsigned char, int);

std::string read_fd_output(int fd) {
    if (fd < 0 || lseek(fd, 0, SEEK_SET) < 0) return {};
    std::string output;
    char buffer[1024];
    ssize_t count;
    while ((count = read(fd, buffer, sizeof(buffer))) > 0) {
        if (output.size() < 16 * 1024) {
            output.append(buffer, std::min(static_cast<size_t>(count),
                                           16 * 1024 - output.size()));
        }
    }
    return output;
}
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_blocklauncher_app_NativeRuntimeBridge_nativeLaunchJavaVersion(
        JNIEnv* env, jobject /* thiz */, jstring runtime_directory, jstring java_version,
        jstring output_file_path) {
    if (runtime_directory == nullptr || java_version == nullptr || output_file_path == nullptr) {
        return env->NewStringUTF("ОШИБКА • Не передан путь Runtime или версия Java.");
    }

    const char* raw_root = env->GetStringUTFChars(runtime_directory, nullptr);
    const char* raw_version = env->GetStringUTFChars(java_version, nullptr);
    const char* raw_output = env->GetStringUTFChars(output_file_path, nullptr);
    if (raw_root == nullptr || raw_version == nullptr || raw_output == nullptr) {
        if (raw_root != nullptr) env->ReleaseStringUTFChars(runtime_directory, raw_root);
        if (raw_version != nullptr) env->ReleaseStringUTFChars(java_version, raw_version);
        if (raw_output != nullptr) env->ReleaseStringUTFChars(output_file_path, raw_output);
        return env->NewStringUTF("ОШИБКА • Не удалось прочитать параметры запуска.");
    }

    const std::string root(raw_root);
    const std::string version(raw_version);
    const std::string output_path(raw_output);
    env->ReleaseStringUTFChars(runtime_directory, raw_root);
    env->ReleaseStringUTFChars(java_version, raw_version);
    env->ReleaseStringUTFChars(output_file_path, raw_output);

    // JLI, rather than execve(bin/java), is the Android-compatible entry point.
    // Configure the runtime search paths and prime the app linker namespace with
    // the Android OpenJDK libraries before handing control to JLI.
    const std::string lib_dir = root + "/lib";
    const std::string jli_dir = root + "/lib/jli";
    const std::string jvm_dir = root + "/lib/server";
    const std::string old_library_path = std::getenv("LD_LIBRARY_PATH") != nullptr
            ? std::getenv("LD_LIBRARY_PATH") : "";
    const std::string library_path = jli_dir + ":" + lib_dir + ":" + jvm_dir +
            (old_library_path.empty() ? "" : ":" + old_library_path);
    const std::string old_path = std::getenv("PATH") != nullptr ? std::getenv("PATH") : "";
    const std::string binary_path = root + "/bin" +
            (old_path.empty() ? "" : ":" + old_path);

    if (setenv("JAVA_HOME", root.c_str(), 1) != 0 ||
        setenv("JDK_HOME", root.c_str(), 1) != 0 ||
        setenv("LD_LIBRARY_PATH", library_path.c_str(), 1) != 0 ||
        setenv("PATH", binary_path.c_str(), 1) != 0) {
        return env->NewStringUTF("ОШИБКА • Не удалось настроить переменные окружения Android Runtime.");
    }

    const std::string jli_path = lib_dir + "/libjli.so";
    const std::string jvm_path = find_jvm_library(root);
    if (jvm_path.empty()) {
        return env->NewStringUTF("ОШИБКА • В Java Runtime не найдена libjvm.so.");
    }

    // Prime the app's Android linker namespace with the OpenJDK libraries
    // before JLI performs its own VM discovery. All handles stay alive for
    // the lifetime of this short-lived diagnostic service process.
    std::vector<std::string> runtime_libraries = {
        jli_path,
        jvm_path,
        lib_dir + "/libverify.so",
        lib_dir + "/libjava.so",
        lib_dir + "/libnet.so",
        lib_dir + "/libnio.so"
    };
    std::vector<void*> runtime_handles;
    for (const auto& library_path_entry : runtime_libraries) {
        dlerror();
        void* handle = dlopen(library_path_entry.c_str(), RTLD_NOW | RTLD_GLOBAL);
        if (handle == nullptr) {
            const char* error = dlerror();
            const std::string message = "ОШИБКА • Не удалось подготовить " + library_path_entry + ": " +
                    (error != nullptr ? error : "неизвестная ошибка");
            for (auto it = runtime_handles.rbegin(); it != runtime_handles.rend(); ++it) {
                dlclose(*it);
            }
            return env->NewStringUTF(message.c_str());
        }
        runtime_handles.push_back(handle);
    }

    // Optional desktop compatibility libraries are loaded only when present;
    // Java -version does not depend on AWT or font rendering.
    const std::vector<std::string> optional_libraries = {
        lib_dir + "/libawt_headless.so",
        lib_dir + "/libfontmanager.so"
    };
    for (const auto& optional_path : optional_libraries) {
        if (access(optional_path.c_str(), R_OK) == 0) {
            dlerror();
            void* optional_handle = dlopen(optional_path.c_str(), RTLD_LAZY | RTLD_GLOBAL);
            if (optional_handle != nullptr) runtime_handles.push_back(optional_handle);
        }
    }

    dlerror();
    auto launch = reinterpret_cast<JliLaunch>(dlsym(runtime_handles.front(), "JLI_Launch"));
    const char* symbol_error = dlerror();
    if (launch == nullptr || symbol_error != nullptr) {
        const std::string message = std::string("ОШИБКА • Не удалось разрешить JLI_Launch: ") +
                (symbol_error != nullptr ? symbol_error : "символ не найден");
        for (auto it = runtime_handles.rbegin(); it != runtime_handles.rend(); ++it) {
            dlclose(*it);
        }
        return env->NewStringUTF(message.c_str());
    }

    const int capture_fd = open(output_path.c_str(),
                                O_CREAT | O_TRUNC | O_RDWR | O_CLOEXEC, 0600);
    if (capture_fd < 0) {
        const std::string message = std::string("ОШИБКА • Не удалось открыть файл вывода JLI: ") +
                std::strerror(errno);
        return env->NewStringUTF(message.c_str());
    }

    std::string dot_version;
    if (version.rfind("1.", 0) == 0) {
        const size_t second_dot = version.find('.', 2);
        dot_version = second_dot == std::string::npos ? version : version.substr(0, second_dot);
    } else {
        const size_t separator = version.find_first_of(".-+");
        dot_version = separator == std::string::npos ? version : version.substr(0, separator);
    }
    if (dot_version.empty()) dot_version = version;

    const std::string executable = root + "/bin/java";
    std::vector<char> executable_arg(executable.begin(), executable.end());
    executable_arg.push_back('\0');
    char version_argument[] = "-version";
    char* argv[] = {executable_arg.data(), version_argument, nullptr};

    fflush(stdout);
    fflush(stderr);
    const int saved_out = dup(STDOUT_FILENO);
    const int saved_err = dup(STDERR_FILENO);
    const bool out_redirected = saved_out >= 0 && dup2(capture_fd, STDOUT_FILENO) >= 0;
    const bool err_redirected = saved_err >= 0 && dup2(capture_fd, STDERR_FILENO) >= 0;
    const bool redirected = out_redirected && err_redirected;

    int result = -1;
    std::vector<std::pair<int, struct sigaction>> previous_actions;
    if (redirected) {
        // HotSpot/JLI installs its own signal handlers. Do this only in the
        // dedicated service process, while saving ART's previous dispositions.
        struct sigaction action {};
        sigemptyset(&action.sa_mask);
        action.sa_flags = 0;
        for (int signal_number = 1; signal_number < NSIG; ++signal_number) {
            if (signal_number == SIGKILL || signal_number == SIGSTOP) continue;
            struct sigaction previous {};
            if (sigaction(signal_number, nullptr, &previous) != 0) continue;
            action.sa_handler = (signal_number == SIGSEGV) ? SIG_IGN : SIG_DFL;
            if (sigaction(signal_number, &action, nullptr) == 0) {
                previous_actions.emplace_back(signal_number, previous);
            }
        }

        result = launch(2, argv, 0, nullptr, 0, nullptr,
                        version.c_str(), dot_version.c_str(),
                        "java", "openjdk", JNI_FALSE, JNI_TRUE, JNI_FALSE, 0);
        fflush(stdout);
        fflush(stderr);

        // A -version launch should return after VM shutdown. Restore Android
        // ART's original signal dispositions before the service handles Binder again.
        for (auto it = previous_actions.rbegin(); it != previous_actions.rend(); ++it) {
            sigaction(it->first, &it->second, nullptr);
        }
    }

    if (out_redirected) dup2(saved_out, STDOUT_FILENO);
    if (err_redirected) dup2(saved_err, STDERR_FILENO);
    if (saved_out >= 0) close(saved_out);
    if (saved_err >= 0) close(saved_err);

    const std::string output = redirected ? read_fd_output(capture_fd) : "";
    close(capture_fd);
    unlink(output_path.c_str());

    // Keep runtime library handles alive until this dedicated service process exits.
    std::string response;
    if (!redirected) {
        response = "ОШИБКА • Не удалось перенаправить вывод JLI.";
        dlclose(jli_handle);
    } else {
        response = "JLI_Launch завершилась с кодом " + std::to_string(result) + ".";
        if (!output.empty()) response += "\n" + output;
        if (result == 0 && output.find("version") != std::string::npos) {
            response = "УСПЕХ • Java launcher выполнил -version через JLI.\n" + response;
        }
    }
    return env->NewStringUTF(response.c_str());
}
