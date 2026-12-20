#include <jni.h>
#include <dlfcn.h>
#include <errno.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

typedef jint (*JliLaunchFn)(
    int argc, char **argv,
    int jargc, const char **jargv,
    int appclassc, const char **appclassv,
    const char *fullversion, const char *dotversion,
    const char *pname, const char *lname,
    jboolean javaargs, jboolean cpwildcard, jboolean javaw,
    jint ergo
);

static int make_path(char *out, size_t capacity, const char *root, const char *relative) {
    int count = snprintf(out, capacity, "%s/%s", root, relative);
    return count > 0 && (size_t) count < capacity;
}

static int load_runtime_library(
    const char *root,
    const char *relative,
    void **handle_out
) {
    char path[PATH_MAX];
    if (!make_path(path, sizeof(path), root, relative)) {
        fprintf(stderr, "HELPER_ERROR path too long: %s\n", relative);
        return 0;
    }
    dlerror();
    void *handle = dlopen(path, RTLD_NOW | RTLD_GLOBAL);
    if (handle == NULL) {
        const char *error = dlerror();
        fprintf(stderr, "HELPER_ERROR dlopen(%s): %s\n",
                relative, error != NULL ? error : "unknown linker error");
        return 0;
    }
    *handle_out = handle;
    return 1;
}

static void build_dot_version(const char *full, char *out, size_t capacity) {
    const char *end = NULL;
    if (strncmp(full, "1.", 2) == 0) {
        end = strchr(full + 2, '.');
    } else {
        end = strpbrk(full, ".-+");
    }
    size_t length = end != NULL ? (size_t)(end - full) : strlen(full);
    if (length >= capacity) length = capacity - 1;
    memcpy(out, full, length);
    out[length] = '\0';
}

int main(int argc, char **argv) {
    if (argc < 3 || argv[1] == NULL || argv[2] == NULL) {
        fprintf(stderr, "HELPER_ERROR usage: libblocklauncher_jvm_helper.so <runtime-root> <java-version>\n");
        return 64;
    }

    const char *root = argv[1];
    const char *full_version = argv[2];
    char lib_dir[PATH_MAX];
    char server_dir[PATH_MAX];
    char jli_dir[PATH_MAX];
    char jli_path[PATH_MAX];
    char jvm_path[PATH_MAX];
    char verify_path[PATH_MAX];
    char java_path[PATH_MAX];
    char net_path[PATH_MAX];
    char nio_path[PATH_MAX];
    char library_path[PATH_MAX * 4];

    if (!make_path(lib_dir, sizeof(lib_dir), root, "lib") ||
        !make_path(server_dir, sizeof(server_dir), root, "lib/server") ||
        !make_path(jli_dir, sizeof(jli_dir), root, "lib/jli") ||
        !make_path(jli_path, sizeof(jli_path), root, "lib/libjli.so") ||
        !make_path(jvm_path, sizeof(jvm_path), root, "lib/server/libjvm.so") ||
        !make_path(verify_path, sizeof(verify_path), root, "lib/libverify.so") ||
        !make_path(java_path, sizeof(java_path), root, "lib/libjava.so") ||
        !make_path(net_path, sizeof(net_path), root, "lib/libnet.so") ||
        !make_path(nio_path, sizeof(nio_path), root, "lib/libnio.so")) {
        fprintf(stderr, "HELPER_ERROR runtime path is too long\n");
        return 65;
    }

    const char *previous = getenv("LD_LIBRARY_PATH");
    int count = snprintf(
        library_path, sizeof(library_path), "%s:%s:%s:%s%s%s",
        jli_dir, server_dir, lib_dir,
        getenv("HOME") != NULL ? getenv("HOME") : "",
        previous != NULL && previous[0] != '\0' ? ":" : "",
        previous != NULL ? previous : ""
    );
    if (count < 0 || (size_t)count >= sizeof(library_path)) {
        fprintf(stderr, "HELPER_ERROR LD_LIBRARY_PATH is too long\n");
        return 66;
    }

    if (setenv("JAVA_HOME", root, 1) != 0 ||
        setenv("JDK_HOME", root, 1) != 0 ||
        setenv("LD_LIBRARY_PATH", library_path, 1) != 0) {
        fprintf(stderr, "HELPER_ERROR setenv: %s\n", strerror(errno));
        return 67;
    }

    printf("BLOCKLAUNCHER_NATIVE_HELPER_START pid=%ld\n", (long)getpid());
    printf("BLOCKLAUNCHER_RUNTIME_ROOT=%s\n", root);
    printf("BLOCKLAUNCHER_JAVA_VERSION=%s\n", full_version);
    fflush(stdout);
    fflush(stderr);

    // Keep these libraries loaded while JLI resolves and starts HotSpot.
    void *handles[6] = {0};
    const char *libraries[] = {
        "lib/libjli.so",
        "lib/server/libjvm.so",
        "lib/libverify.so",
        "lib/libjava.so",
        "lib/libnet.so",
        "lib/libnio.so"
    };

    for (size_t index = 0; index < 6; ++index) {
        if (!load_runtime_library(root, libraries[index], &handles[index])) {
            return 68 + (int)index;
        }
    }

    dlerror();
    JliLaunchFn launch = (JliLaunchFn)dlsym(handles[0], "JLI_Launch");
    const char *symbol_error = dlerror();
    if (launch == NULL || symbol_error != NULL) {
        fprintf(stderr, "HELPER_ERROR JLI_Launch: %s\n",
                symbol_error != NULL ? symbol_error : "symbol not found");
        return 75;
    }

    char dot_version[128];
    build_dot_version(full_version, dot_version, sizeof(dot_version));
    char java_name[] = "java";
    char version_argument[] = "-version";
    char *java_argv[] = { java_name, version_argument, NULL };

    printf("BLOCKLAUNCHER_JLI_CALL_BEGIN\n");
    fflush(stdout);
    jint result = launch(
        2, java_argv,
        0, NULL,
        0, NULL,
        full_version,
        dot_version,
        "java",
        "openjdk",
        JNI_FALSE,
        JNI_TRUE,
        JNI_FALSE,
        0
    );
    fflush(stdout);
    fflush(stderr);
    printf("BLOCKLAUNCHER_JLI_CALL_END code=%d\n", (int)result);
    fflush(stdout);

    return result == 0 ? 0 : (result & 0xff);
}
