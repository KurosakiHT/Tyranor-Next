#include <jni.h>
#include <android/native_window_jni.h>
#include <android/log.h>
#include <dlfcn.h>

#include <atomic>
#include <cstdint>
#include <mutex>
#include <new>
#include <string>
#include <unordered_map>

#define LOG_TAG "rfvp_bridge"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

// ---------------------------------------------------------------------------
// rfvp_android_* C ABI (see rfvp: crates/rfvp/src/android_host.rs)
// ---------------------------------------------------------------------------

using init_context_fn_t = void (*)(void* java_vm_ptr, void* app_context_global_ref);
using create_fn_t = void* (*)(void* native_window_ptr,
                              uint32_t w_px,
                              uint32_t h_px,
                              double scale,
                              const char* game_dir_utf8,
                              const char* nls_utf8);
using step_fn_t = int32_t (*)(void* handle, uint32_t dt_ms);
using resize_fn_t = void (*)(void* handle, uint32_t w_px, uint32_t h_px);
using set_surface_fn_t = void (*)(void* handle, void* native_window_ptr, uint32_t w_px, uint32_t h_px);
using touch_fn_t = void (*)(void* handle, int32_t phase, double x_px, double y_px);
using set_text_hidpi_fn_t = void (*)(void* handle, int32_t enabled);
using key_fn_t = void (*)(void* handle, int32_t vk_code, int32_t phase);
using set_system_font_fn_t = void (*)(void* handle, int32_t enabled);
using add_font_fn_t = int32_t (*)(void* handle, const char* font_path_utf8);
using set_forced_font_fn_t = void (*)(void* handle, int32_t font_id);
using destroy_fn_t = void (*)(void* handle);

struct RfvpApi {
    init_context_fn_t init_context = nullptr;
    create_fn_t create = nullptr;
    step_fn_t step = nullptr;
    resize_fn_t resize = nullptr;
    set_surface_fn_t set_surface = nullptr;
    touch_fn_t touch = nullptr;
    set_text_hidpi_fn_t set_text_hidpi = nullptr;
    key_fn_t key = nullptr;
    set_system_font_fn_t set_system_font = nullptr;
    add_font_fn_t add_font = nullptr;
    set_forced_font_fn_t set_forced_font = nullptr;
    destroy_fn_t destroy = nullptr;
};

static RfvpApi g_api;
static std::mutex g_api_mu;
static std::atomic<bool> g_api_ready{false};
static void* g_lib_handle = nullptr;

// Cached GlobalRef for ndk-context; lives for the process lifetime.
static std::mutex g_context_mu;
static jobject g_android_context = nullptr;

// Absolute path of the engine library, supplied by Java before the first native call.
// Empty (legacy callers) keeps the plain soname lookup for libraries shipped in lib/.
static std::mutex g_engine_library_path_mutex;
static std::string g_engine_library_path;

static std::string engine_library_path() {
    std::lock_guard<std::mutex> lock(g_engine_library_path_mutex);
    return g_engine_library_path;
}

static void set_engine_library_path(const std::string& path) {
    std::lock_guard<std::mutex> lock(g_engine_library_path_mutex);
    if (g_engine_library_path != path && g_api_ready.load(std::memory_order_acquire)) {
        LOGW("nativeSetEngineLibraryPath: engine library already loaded; ignoring path change");
        return;
    }
    g_engine_library_path = path;
}

static std::atomic<JavaVM*> g_java_vm{nullptr};

static void* load_symbol(const char* sym) {
    dlerror();
    void* p = dlsym(g_lib_handle, sym);
    if (!p) {
        const char* err = dlerror();
        LOGE("dlsym failed: %s (%s)", sym, err ? err : "unknown");
    }
    return p;
}

static bool load_api_once() {
    if (g_api_ready.load(std::memory_order_acquire)) {
        return true;
    }
    std::lock_guard<std::mutex> lock(g_api_mu);
    if (g_api_ready.load(std::memory_order_relaxed)) {
        return true;
    }
    std::string configured;
    try {
        configured = engine_library_path();
    } catch (const std::bad_alloc&) {
        LOGE("load_api_once: out of memory copying library path");
        return false;
    }
    const char* library = configured.empty() ? "librfvp.so" : configured.c_str();
    dlerror();
    g_lib_handle = dlopen(library, RTLD_NOW);
    if (!g_lib_handle) {
        const char* err = dlerror();
        LOGE("dlopen %s failed: %s", library, err ? err : "unknown");
        return false;
    }
    RfvpApi api;
    api.init_context = reinterpret_cast<init_context_fn_t>(load_symbol("rfvp_android_init_context"));
    api.create = reinterpret_cast<create_fn_t>(load_symbol("rfvp_android_create"));
    api.step = reinterpret_cast<step_fn_t>(load_symbol("rfvp_android_step"));
    api.resize = reinterpret_cast<resize_fn_t>(load_symbol("rfvp_android_resize"));
    api.set_surface = reinterpret_cast<set_surface_fn_t>(load_symbol("rfvp_android_set_surface"));
    api.touch = reinterpret_cast<touch_fn_t>(load_symbol("rfvp_android_touch"));
    api.set_text_hidpi = reinterpret_cast<set_text_hidpi_fn_t>(load_symbol("rfvp_android_set_text_hidpi"));
    api.key = reinterpret_cast<key_fn_t>(load_symbol("rfvp_android_key"));
    api.set_system_font = reinterpret_cast<set_system_font_fn_t>(load_symbol("rfvp_android_set_system_font"));
    api.add_font = reinterpret_cast<add_font_fn_t>(load_symbol("rfvp_android_add_font"));
    api.set_forced_font = reinterpret_cast<set_forced_font_fn_t>(load_symbol("rfvp_android_set_forced_font"));
    api.destroy = reinterpret_cast<destroy_fn_t>(load_symbol("rfvp_android_destroy"));

    const bool core_ok = api.init_context && api.create && api.step && api.resize &&
                         api.set_surface && api.touch && api.destroy;
    if (!core_ok) {
        LOGE("missing one or more required rfvp_android_* symbols");
        dlclose(g_lib_handle);
        g_lib_handle = nullptr;
        g_api = RfvpApi{};
        return false;
    }
    if (!api.key || !api.set_system_font) {
        LOGW("rfvp_android_key/set_system_font missing; back key and system font fallback stay disabled");
    }
    if (!api.add_font || !api.set_forced_font) {
        LOGW("rfvp_android_add_font/set_forced_font missing; custom font stays disabled");
    }
    g_api = api;
    g_api_ready.store(true, std::memory_order_release);
    LOGI("rfvp_android_* symbols resolved (core=1)");
    return true;
}

static bool append_utf8(std::string& out, uint32_t code_point) {
    if (code_point <= 0x7Fu) {
        out.push_back(static_cast<char>(code_point));
    } else if (code_point <= 0x7FFu) {
        out.push_back(static_cast<char>(0xC0u | (code_point >> 6)));
        out.push_back(static_cast<char>(0x80u | (code_point & 0x3Fu)));
    } else if (code_point <= 0xFFFFu) {
        out.push_back(static_cast<char>(0xE0u | (code_point >> 12)));
        out.push_back(static_cast<char>(0x80u | ((code_point >> 6) & 0x3Fu)));
        out.push_back(static_cast<char>(0x80u | (code_point & 0x3Fu)));
    } else if (code_point <= 0x10FFFFu) {
        out.push_back(static_cast<char>(0xF0u | (code_point >> 18)));
        out.push_back(static_cast<char>(0x80u | ((code_point >> 12) & 0x3Fu)));
        out.push_back(static_cast<char>(0x80u | ((code_point >> 6) & 0x3Fu)));
        out.push_back(static_cast<char>(0x80u | (code_point & 0x3Fu)));
    } else {
        return false;
    }
    return true;
}

static bool jstring_to_utf8(JNIEnv* env, jstring value, std::string& out) {
    out.clear();
    if (value == nullptr) {
        return true;
    }
    if (env->ExceptionCheck()) {
        return false;
    }
    const jsize len = env->GetStringLength(value);
    if (len < 0) {
        return false;
    }
    if (len == 0) {
        return true;
    }
    const jchar* chars = env->GetStringChars(value, nullptr);
    if (chars == nullptr) {
        if (env->ExceptionCheck()) {
            LOGE("jstring_to_utf8: GetStringChars failed with pending exception");
        } else {
            LOGE("jstring_to_utf8: GetStringChars returned null");
        }
        return false;
    }
    bool ok = true;
    try {
        out.reserve(static_cast<size_t>(len));
        for (jsize i = 0; i < len; ++i) {
            const uint32_t unit = chars[i];
            if (unit == 0u) {
                LOGE("jstring_to_utf8: embedded NUL character");
                ok = false;
                break;
            }
            if (unit >= 0xD800u && unit <= 0xDBFFu) {
                if (i + 1 >= len) {
                    LOGE("jstring_to_utf8: trailing high surrogate");
                    ok = false;
                    break;
                }
                const uint32_t low = chars[i + 1];
                if (low < 0xDC00u || low > 0xDFFFu) {
                    LOGE("jstring_to_utf8: invalid surrogate pair");
                    ok = false;
                    break;
                }
                const uint32_t code_point =
                    0x10000u + (((unit - 0xD800u) << 10) | (low - 0xDC00u));
                if (!append_utf8(out, code_point)) {
                    ok = false;
                    break;
                }
                ++i;
            } else if (unit >= 0xDC00u && unit <= 0xDFFFu) {
                LOGE("jstring_to_utf8: unpaired low surrogate");
                ok = false;
                break;
            } else {
                if (!append_utf8(out, unit)) {
                    ok = false;
                    break;
                }
            }
        }
    } catch (const std::bad_alloc&) {
        LOGE("jstring_to_utf8: out of memory");
        ok = false;
    }
    env->ReleaseStringChars(value, chars);
    if (!ok) {
        out.clear();
    }
    return ok;
}

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    g_java_vm.store(vm, std::memory_order_release);
    return JNI_VERSION_1_6;
}

/** Absolute path of librfvp.so (extracted runtime pack); must precede any other native call. */
extern "C" JNIEXPORT void JNICALL
Java_com_core_fvp_NativeRfvp_nativeSetEngineLibraryPath(JNIEnv* env, jclass, jstring path) {
    std::string value;
    if (!jstring_to_utf8(env, path, value)) {
        LOGE("nativeSetEngineLibraryPath: failed to convert path");
        return;
    }
    try {
        set_engine_library_path(value);
    } catch (const std::bad_alloc&) {
        LOGE("nativeSetEngineLibraryPath: out of memory");
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_core_fvp_NativeRfvp_nativeInitAndroidContext(JNIEnv* env, jclass, jobject app_context) {
    if (!load_api_once() || g_api.init_context == nullptr) {
        return;
    }
    if (app_context == nullptr) {
        LOGW("nativeInitAndroidContext: null context");
        return;
    }
    std::lock_guard<std::mutex> lock(g_context_mu);
    if (g_android_context != nullptr) {
        return;
    }
    JavaVM* vm = g_java_vm.load(std::memory_order_acquire);
    if (vm == nullptr) {
        if (env->GetJavaVM(&vm) != JNI_OK || vm == nullptr) {
            LOGE("nativeInitAndroidContext: GetJavaVM failed");
            return;
        }
        g_java_vm.store(vm, std::memory_order_release);
    }
    // ndk-context expects a GlobalRef that stays valid for the process lifetime.
    jobject global = env->NewGlobalRef(app_context);
    if (global == nullptr) {
        LOGE("nativeInitAndroidContext: NewGlobalRef failed");
        return;
    }
    g_android_context = global;
    g_api.init_context(reinterpret_cast<void*>(vm), reinterpret_cast<void*>(global));
    LOGI("ndk-context initialized");
}

// Keep one ANativeWindow ref per engine handle so the pointer stays valid while Rust uses it.
static std::mutex g_window_mu;
static std::unordered_map<jlong, ANativeWindow*> g_windows;

static void release_window_locked(jlong key) {
    auto it = g_windows.find(key);
    if (it != g_windows.end()) {
        if (it->second != nullptr) {
            ANativeWindow_release(it->second);
        }
        g_windows.erase(it);
    }
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_core_fvp_NativeRfvp_create(JNIEnv* env, jclass, jobject surface, jint width_px,
                                    jint height_px, jdouble native_scale, jstring game_dir,
                                    jstring nls) {
    if (!load_api_once()) {
        LOGE("create: engine symbols unavailable");
        return 0;
    }
    if (surface == nullptr) {
        LOGE("create: surface is null");
        return 0;
    }
    ANativeWindow* window = ANativeWindow_fromSurface(env, surface);
    if (window == nullptr) {
        LOGE("create: ANativeWindow_fromSurface failed");
        return 0;
    }
    void* handle = nullptr;
    try {
        std::string dir;
        if (!jstring_to_utf8(env, game_dir, dir) || dir.empty()) {
            LOGE("create: invalid or empty game dir");
            ANativeWindow_release(window);
            return 0;
        }
        std::string nls_value;
        if (!jstring_to_utf8(env, nls, nls_value)) {
            LOGE("create: invalid nls string");
            ANativeWindow_release(window);
            return 0;
        }
        handle = g_api.create(window, static_cast<uint32_t>(width_px > 0 ? width_px : 1),
                              static_cast<uint32_t>(height_px > 0 ? height_px : 1),
                              native_scale, dir.c_str(),
                              nls_value.empty() ? nullptr : nls_value.c_str());
        if (handle == nullptr) {
            LOGE("create: engine returned null handle");
            ANativeWindow_release(window);
            return 0;
        }
        const jlong key = reinterpret_cast<jlong>(handle);
        {
            std::lock_guard<std::mutex> lock(g_window_mu);
            release_window_locked(key);
            g_windows.emplace(key, window);
        }
        return key;
    } catch (const std::bad_alloc&) {
        LOGE("create: out of memory");
        if (handle != nullptr) {
            g_api.destroy(handle);
        }
        ANativeWindow_release(window);
        return 0;
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_core_fvp_NativeRfvp_step(JNIEnv*, jclass, jlong handle, jint dt_ms) {
    if (!g_api_ready.load(std::memory_order_acquire) || g_api.step == nullptr || handle == 0) {
        return 1;
    }
    return g_api.step(reinterpret_cast<void*>(handle),
                      static_cast<uint32_t>(dt_ms > 0 ? dt_ms : 0));
}

extern "C" JNIEXPORT void JNICALL
Java_com_core_fvp_NativeRfvp_resize(JNIEnv*, jclass, jlong handle, jint width_px, jint height_px) {
    if (!g_api_ready.load(std::memory_order_acquire) || g_api.resize == nullptr || handle == 0) {
        return;
    }
    g_api.resize(reinterpret_cast<void*>(handle),
                 static_cast<uint32_t>(width_px > 0 ? width_px : 1),
                 static_cast<uint32_t>(height_px > 0 ? height_px : 1));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_core_fvp_NativeRfvp_setSurface(JNIEnv* env, jclass, jlong handle, jobject surface,
                                        jint width_px, jint height_px) {
    if (!g_api_ready.load(std::memory_order_acquire) || g_api.set_surface == nullptr ||
        handle == 0) {
        return JNI_FALSE;
    }
    if (surface == nullptr) {
        LOGW("setSurface: surface is null (ignored)");
        return JNI_FALSE;
    }
    ANativeWindow* window = ANativeWindow_fromSurface(env, surface);
    if (window == nullptr) {
        LOGE("setSurface: ANativeWindow_fromSurface failed");
        return JNI_FALSE;
    }
    // Rust's rfvp_android_set_surface (host_set_surface_android) acquires and releases its own
    // ANativeWindow ref count independently: on surface creation failure it releases the new ref
    // and keeps the old wgpu::Surface; on success it replaces the old wgpu::Surface and releases
    // the old ref. Releasing the bridge's previous ref below therefore cannot cause a UAF, and
    // JNI_TRUE only means the window pointer was delivered (the void C ABI does not report
    // whether surface creation succeeded).
    g_api.set_surface(reinterpret_cast<void*>(handle), window,
                      static_cast<uint32_t>(width_px > 0 ? width_px : 1),
                      static_cast<uint32_t>(height_px > 0 ? height_px : 1));
    try {
        std::lock_guard<std::mutex> lock(g_window_mu);
        auto it = g_windows.find(handle);
        if (it != g_windows.end()) {
            if (it->second != nullptr) {
                ANativeWindow_release(it->second);
            }
            it->second = window;
        } else {
            g_windows.emplace(handle, window);
        }
    } catch (const std::bad_alloc&) {
        LOGE("setSurface: out of memory tracking window ref");
        ANativeWindow_release(window);
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_core_fvp_NativeRfvp_touch(JNIEnv*, jclass, jlong handle, jint phase, jdouble x_px,
                                   jdouble y_px) {
    if (!g_api_ready.load(std::memory_order_acquire) || g_api.touch == nullptr || handle == 0) {
        return;
    }
    g_api.touch(reinterpret_cast<void*>(handle), phase, x_px, y_px);
}

extern "C" JNIEXPORT void JNICALL
Java_com_core_fvp_NativeRfvp_setTextHidpi(JNIEnv*, jclass, jlong handle, jboolean enabled) {
    if (!g_api_ready.load(std::memory_order_acquire) || g_api.set_text_hidpi == nullptr ||
        handle == 0) {
        return;
    }
    g_api.set_text_hidpi(reinterpret_cast<void*>(handle), enabled == JNI_TRUE ? 1 : 0);
}

extern "C" JNIEXPORT void JNICALL
Java_com_core_fvp_NativeRfvp_keyEvent(JNIEnv*, jclass, jlong handle, jint vk_code, jint phase) {
    if (!g_api_ready.load(std::memory_order_acquire) || g_api.key == nullptr || handle == 0) {
        return;
    }
    g_api.key(reinterpret_cast<void*>(handle), vk_code, phase);
}

extern "C" JNIEXPORT void JNICALL
Java_com_core_fvp_NativeRfvp_setSystemFont(JNIEnv*, jclass, jlong handle, jboolean enabled) {
    if (!g_api_ready.load(std::memory_order_acquire) || g_api.set_system_font == nullptr ||
        handle == 0) {
        return;
    }
    g_api.set_system_font(reinterpret_cast<void*>(handle), enabled == JNI_TRUE ? 1 : 0);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_core_fvp_NativeRfvp_addFont(JNIEnv* env, jclass, jlong handle, jstring path) {
    if (!g_api_ready.load(std::memory_order_acquire) || g_api.add_font == nullptr || handle == 0) {
        return -1;
    }
    std::string value;
    if (!jstring_to_utf8(env, path, value) || value.empty()) {
        return -1;
    }
    return static_cast<jint>(g_api.add_font(reinterpret_cast<void*>(handle), value.c_str()));
}

extern "C" JNIEXPORT void JNICALL
Java_com_core_fvp_NativeRfvp_setForcedFont(JNIEnv*, jclass, jlong handle, jint font_id) {
    if (!g_api_ready.load(std::memory_order_acquire) || g_api.set_forced_font == nullptr ||
        handle == 0) {
        return;
    }
    g_api.set_forced_font(reinterpret_cast<void*>(handle), font_id);
}

extern "C" JNIEXPORT void JNICALL
Java_com_core_fvp_NativeRfvp_destroy(JNIEnv*, jclass, jlong handle) {
    if (!g_api_ready.load(std::memory_order_acquire) || g_api.destroy == nullptr || handle == 0) {
        return;
    }
    g_api.destroy(reinterpret_cast<void*>(handle));
    {
        std::lock_guard<std::mutex> lock(g_window_mu);
        release_window_locked(handle);
    }
}
