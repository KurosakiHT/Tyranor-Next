// OCS2 NativeActivity bootstrap.
//
// The Java Activity exposes the resolved runtime-pack paths for the ocs2 engine
// (`libcs2_player_android.so`) and its matching NDK libc++ (`libc++_shared.so`).
// This loader validates the Activity handshake and the paired paths, dlopen()s
// libc++ with RTLD_GLOBAL before the engine, and forwards the single native entry
// point. Lifecycle callbacks are installed by the engine's android-activity
// runtime during ANativeActivity_onCreate; the loader must not touch
// activity->callbacks or dlclose the engine.
#include <android/log.h>
#include <android/native_activity.h>
#include <dlfcn.h>
#include <jni.h>
#include <limits.h>
#include <sys/stat.h>

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>

namespace {

constexpr const char* TAG = "Ocs2Loader";
constexpr const char* ERROR_FILE = "launch-error.txt";
constexpr const char* ENGINE_LIBRARY = "libcs2_player_android.so";
constexpr const char* CXX_LIBRARY = "libc++_shared.so";
constexpr const char* TRUSTED_OCS2_DIR = "/files/engine_runtime/ocs2/";
constexpr const char* TRUSTED_DOWNLOADED_DIR = "/files/engine_runtime/ocs2_downloaded/";
constexpr const char* TRUSTED_OCS2_PARENT_SUFFIX = "/files/engine_runtime/ocs2";
constexpr const char* TRUSTED_DOWNLOADED_PARENT_SUFFIX = "/files/engine_runtime/ocs2_downloaded";

void log_error(const char* message) {
    __android_log_print(ANDROID_LOG_ERROR, TAG, "%s", message);
}

std::string internal_data_path(ANativeActivity* activity) {
    return activity != nullptr && activity->internalDataPath != nullptr
            ? std::string(activity->internalDataPath)
            : std::string();
}

void write_error(ANativeActivity* activity, const char* code, const char* detail) {
    const std::string directory = internal_data_path(activity);
    if (directory.empty()) return;
    const std::string ocs2_directory = directory + "/ocs2";
    // Best effort: the App process correlates failures with the active launch config token by time.
    (void)mkdir(ocs2_directory.c_str(), 0700);
    const std::string path = ocs2_directory + "/" + ERROR_FILE;
    FILE* file = std::fopen(path.c_str(), "wb");
    if (file == nullptr) return;
    std::fprintf(file, "code=%s\n%s\n", code, detail != nullptr ? detail : "");
    std::fclose(file);
}

enum LoaderFailure : jint { HANDSHAKE = 1, LIBRARY = 2, ENTRYPOINT = 3 };

bool report_to_host(ANativeActivity* activity, LoaderFailure stage) {
    if (activity == nullptr || activity->env == nullptr || activity->clazz == nullptr) return false;
    JNIEnv* env = activity->env;
    jclass clazz = env->GetObjectClass(activity->clazz);
    jmethodID method = clazz != nullptr
            ? env->GetMethodID(clazz, "recordOcs2LoaderFailure", "(I)Z") : nullptr;
    jboolean handled = method != nullptr
            ? env->CallBooleanMethod(activity->clazz, method, static_cast<jint>(stage)) : JNI_FALSE;
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        handled = JNI_FALSE;
    }
    if (clazz != nullptr) env->DeleteLocalRef(clazz);
    return handled == JNI_TRUE;
}

void finish(ANativeActivity* activity) {
    if (activity != nullptr) {
        ANativeActivity_finish(activity);
    }
}

bool should_start(ANativeActivity* activity) {
    if (activity == nullptr || activity->env == nullptr || activity->clazz == nullptr) {
        return false;
    }
    JNIEnv* env = activity->env;
    jclass clazz = env->GetObjectClass(activity->clazz);
    if (clazz == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return false;
    }
    jmethodID method = env->GetMethodID(clazz, "shouldStartOcs2Native", "()Z");
    if (method == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->DeleteLocalRef(clazz);
        return false;
    }
    const jboolean allowed = env->CallBooleanMethod(activity->clazz, method);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        env->DeleteLocalRef(clazz);
        return false;
    }
    env->DeleteLocalRef(clazz);
    return allowed == JNI_TRUE;
}

std::string resolve_activity_string(ANativeActivity* activity, const char* method_name) {
    if (activity == nullptr || activity->env == nullptr || activity->clazz == nullptr) {
        return {};
    }
    JNIEnv* env = activity->env;
    jclass clazz = env->GetObjectClass(activity->clazz);
    if (clazz == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return {};
    }
    jmethodID method = env->GetMethodID(clazz, method_name, "()Ljava/lang/String;");
    if (method == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->DeleteLocalRef(clazz);
        return {};
    }
    auto path = static_cast<jstring>(env->CallObjectMethod(activity->clazz, method));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        env->DeleteLocalRef(clazz);
        return {};
    }
    if (path == nullptr) {
        env->DeleteLocalRef(clazz);
        return {};
    }
    const char* chars = env->GetStringUTFChars(path, nullptr);
    if (chars == nullptr && env->ExceptionCheck()) env->ExceptionClear();
    std::string result = chars != nullptr ? std::string(chars) : std::string();
    if (chars != nullptr) env->ReleaseStringUTFChars(path, chars);
    env->DeleteLocalRef(path);
    env->DeleteLocalRef(clazz);
    return result;
}

bool ends_with(const std::string& value, const char* suffix) {
    const size_t length = std::strlen(suffix);
    if (value.size() < length) return false;
    return value.compare(value.size() - length, length, suffix) == 0;
}

std::string path_basename(const std::string& path) {
    const size_t separator = path.find_last_of('/');
    if (separator == std::string::npos || separator + 1 >= path.size()) return {};
    return path.substr(separator + 1);
}

std::string path_dirname(const std::string& path) {
    const size_t separator = path.find_last_of('/');
    if (separator == std::string::npos) return {};
    if (separator == 0) return "/";
    return path.substr(0, separator);
}

bool contains_parent_escape(const std::string& path) {
    return path.find("/../") != std::string::npos || ends_with(path, "/..");
}

bool contains_trusted_runtime_directory(const std::string& path) {
    return path.find(TRUSTED_OCS2_DIR) != std::string::npos ||
           path.find(TRUSTED_DOWNLOADED_DIR) != std::string::npos;
}

bool is_trusted_parent_directory(const std::string& parent) {
    return ends_with(parent, TRUSTED_OCS2_PARENT_SUFFIX) ||
           ends_with(parent, TRUSTED_DOWNLOADED_PARENT_SUFFIX);
}

bool validate_library_path(const std::string& raw,
        const char* expected_name,
        std::string* canonical_out,
        std::string* parent_out) {
    if (raw.empty() || raw.front() != '/') return false;
    if (contains_parent_escape(raw)) return false;
    if (path_basename(raw) != expected_name) return false;
    if (!contains_trusted_runtime_directory(raw)) return false;
    char resolved[PATH_MAX];
    if (realpath(raw.c_str(), resolved) == nullptr) return false;
    const std::string canonical(resolved);
    if (canonical.empty() || canonical.front() != '/') return false;
    if (contains_parent_escape(canonical)) return false;
    if (path_basename(canonical) != expected_name) return false;
    const std::string parent = path_dirname(canonical);
    if (!is_trusted_parent_directory(parent)) return false;
    *canonical_out = canonical;
    *parent_out = parent;
    return true;
}

bool validate_library_pair(const std::string& engine_raw,
        const std::string& cxx_raw,
        std::string* engine_canonical,
        std::string* cxx_canonical) {
    std::string engine_parent;
    std::string cxx_parent;
    if (!validate_library_path(engine_raw, ENGINE_LIBRARY, engine_canonical, &engine_parent)) {
        return false;
    }
    if (!validate_library_path(cxx_raw, CXX_LIBRARY, cxx_canonical, &cxx_parent)) {
        return false;
    }
    // Both libraries must come from the same runtime pack (bundled or downloaded), never mixed.
    return engine_parent == cxx_parent;
}

using OnCreateFn = void (*)(ANativeActivity*, void*, size_t);

}  // namespace

extern "C" JNIEXPORT void JNICALL
ANativeActivity_onCreate(ANativeActivity* activity, void* savedState, size_t savedStateSize) {
    if (!should_start(activity)) {
        log_error("Activity preflight rejected native startup");
        if (!report_to_host(activity, HANDSHAKE)) {
            write_error(activity, "preflight", "Activity preflight rejected engine startup");
        }
        finish(activity);
        return;
    }

    const std::string engine_raw = resolve_activity_string(activity, "resolveOcs2EngineLibraryPath");
    const std::string cxx_raw = resolve_activity_string(activity, "resolveOcs2CxxLibraryPath");
    std::string engine_path;
    std::string cxx_path;
    if (!validate_library_pair(engine_raw, cxx_raw, &engine_path, &cxx_path)) {
        log_error("invalid or mismatched OCS2 runtime library paths");
        if (!report_to_host(activity, LIBRARY)) {
            write_error(activity, "library", "OCS2 engine runtime is unavailable");
        }
        finish(activity);
        return;
    }

    void* cxx_handle = dlopen(cxx_path.c_str(), RTLD_NOW | RTLD_GLOBAL);
    if (cxx_handle == nullptr) {
        const char* error = dlerror();
        log_error(error != nullptr ? error : "dlopen libc++_shared.so failed");
        if (!report_to_host(activity, LIBRARY)) {
            write_error(activity, "library", "libc++_shared.so load failed");
        }
        finish(activity);
        return;
    }

    void* engine_handle = dlopen(engine_path.c_str(), RTLD_NOW);
    if (engine_handle == nullptr) {
        const char* error = dlerror();
        log_error(error != nullptr ? error : "dlopen engine library failed");
        if (!report_to_host(activity, LIBRARY)) {
            write_error(activity, "library", "engine library load failed");
        }
        finish(activity);
        return;
    }

    auto onCreate = reinterpret_cast<OnCreateFn>(dlsym(engine_handle, "ANativeActivity_onCreate"));
    if (onCreate == nullptr) {
        const char* error = dlerror();
        log_error(error != nullptr ? error : "ANativeActivity_onCreate missing");
        if (!report_to_host(activity, ENTRYPOINT)) {
            write_error(activity, "entrypoint", "engine entry point missing");
        }
        finish(activity);
        return;
    }

    // The engine installs activity->callbacks inside this call. Do not forward
    // individual lifecycle callbacks; NativeActivity will invoke the engine's
    // callbacks directly after this returns.
    onCreate(activity, savedState, savedStateSize);
}
