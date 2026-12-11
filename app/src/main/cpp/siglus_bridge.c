/*
 * Siglus 引擎（siglus_rs）JNI 桥。
 *
 * 与 FVP（rfvp）完全一致的宿主驱动模型：Rust 侧（libsiglus.so）只导出一组
 * siglus_android_* C ABI，Surface 生命周期与逐帧推进全部由 Java 侧持有。
 * 本库是这两者之间的胶水：
 *   dlopen libsiglus.so → dlsym 取符号 → 转发 Java 侧调用。
 *
 * 上游参考：
 *   D:\siglus_rs\src\crates\siglus_scene_vm\src\android_host.rs（C ABI 定义）
 *   D:\siglus_rs\src\platform\android\app\src\main\cpp\siglus_jni.cpp（上游 shim）
 *
 * 编译（使用 Android NDK 的 clang，产物 NEEDED = liblog/libandroid/libdl/libm/libc）：
 *   $NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/aarch64-linux-android28-clang \
 *       -shared -fPIC -O2 -o libyukisiglus.so siglus_bridge.c
 *   $NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-strip --strip-unneeded libyukisiglus.so
 *
 * 说明：
 * - libsiglus.so 由 APK 的 jniLibs 提供（arm64-v8a）；dlopen("libsiglus.so") 命中
 *   APK 原生库目录，与上游 siglus_rs / YukiHub 对 librfvp.so 的做法一致。
 * - 本文件按 **C** 编译（JNIEnv 走 (*env)-> 调用约定），不使用任何 C++ 运行时。
 * - messagebox 回调必须实现：siglus 的存档覆盖/退出确认会弹原生对话框，
 *   不接会一直等（卡死）。回调从引擎线程触发，这里 attach 到 JavaVM 后
 *   调 SiglusActivity.onNativeMessagebox 静态方法，由 UI 线程弹 Dialog。
 * - create/setSurface/resize/destroy 都由 Activity 主线程调用，窗口表不加锁
 *   （固定数组，避免引入 libc 的 malloc/容器）。
 */

#include <jni.h>
#include <stdint.h>
#include <dlfcn.h>
#include <android/log.h>
#include <android/native_window_jni.h>

#ifdef __cplusplus
extern "C" {
#endif

#define LOG_TAG "YukiSiglusBridge"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN,  LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)

/* ---------------- siglus_android_* C ABI ---------------- */

typedef void (*init_context_fn_t)(void* java_vm_ptr, void* app_context_global_ref);
typedef void* (*create_fn_t)(void* native_window_ptr, uint32_t w_px, uint32_t h_px,
                             double scale, const char* game_dir_utf8);

/* 与 siglus_scene_vm::host::SiglusNativeMessageBoxCallback 精确对齐：
 *   user_data, request_id(u64), kind(i32), title_utf8, message_utf8
 * 字符串指针仅在回调期间有效。 */
typedef void (*messagebox_callback_t)(void* user_data, uint64_t request_id,
                                      int32_t kind, const char* title_utf8,
                                      const char* message_utf8);

typedef void (*set_messagebox_callback_fn_t)(void* handle, messagebox_callback_t cb, void* user_data);
typedef void (*submit_messagebox_result_fn_t)(void* handle, uint64_t request_id, int64_t value);
typedef int32_t (*step_fn_t)(void* handle, uint32_t dt_ms);
typedef void (*resize_fn_t)(void* handle, uint32_t w_px, uint32_t h_px);
typedef int32_t (*set_surface_fn_t)(void* handle, void* native_window_ptr, uint32_t w_px, uint32_t h_px);
typedef void (*touch_fn_t)(void* handle, int32_t phase, double x_px, double y_px);
typedef void (*key_fn_t)(void* handle, int32_t key_code);
typedef void (*destroy_fn_t)(void* handle);

typedef struct SiglusApiReal {
    init_context_fn_t init_context;
    create_fn_t create;
    set_messagebox_callback_fn_t set_messagebox_callback;
    submit_messagebox_result_fn_t submit_messagebox_result;
    step_fn_t step;
    resize_fn_t resize;
    set_surface_fn_t set_surface;
    touch_fn_t touch;
    key_fn_t key_down;
    key_fn_t key_up;
    destroy_fn_t destroy;
} SiglusApiReal;

static SiglusApiReal g_api;
static int g_api_loaded;         /* 0 = 未尝试，1 = 已尝试 */
static void* g_lib_handle;
static JavaVM* g_java_vm;

/* messagebox 回调要调用的 Java 静态方法 SiglusActivity.onNativeMessagebox */
static jclass g_activity_class = 0;      /* 全局引用 */
static jmethodID g_activity_on_messagebox = 0;

static void* load_symbol(const char* sym) {
    void* p = dlsym(g_lib_handle, sym);
    if (p == 0) {
        LOGE("dlsym failed: %s (%s)", sym, dlerror());
    }
    return p;
}

static void load_api_once(void) {
    if (g_api_loaded) return;
    g_api_loaded = 1;

    g_lib_handle = dlopen("libsiglus.so", RTLD_NOW);
    if (g_lib_handle == 0) {
        LOGE("dlopen libsiglus.so failed: %s", dlerror());
        return;
    }
    g_api.init_context = (init_context_fn_t) load_symbol("siglus_android_init_context");
    g_api.create = (create_fn_t) load_symbol("siglus_android_create");
    g_api.set_messagebox_callback = (set_messagebox_callback_fn_t)
            load_symbol("siglus_android_set_native_messagebox_callback");
    g_api.submit_messagebox_result = (submit_messagebox_result_fn_t)
            load_symbol("siglus_android_submit_messagebox_result");
    g_api.step = (step_fn_t) load_symbol("siglus_android_step");
    g_api.resize = (resize_fn_t) load_symbol("siglus_android_resize");
    g_api.set_surface = (set_surface_fn_t) load_symbol("siglus_android_set_surface");
    g_api.touch = (touch_fn_t) load_symbol("siglus_android_touch");
    g_api.key_down = (key_fn_t) load_symbol("siglus_android_key_down");
    g_api.key_up = (key_fn_t) load_symbol("siglus_android_key_up");
    g_api.destroy = (destroy_fn_t) load_symbol("siglus_android_destroy");

    if (g_api.create == 0 || g_api.step == 0 || g_api.resize == 0 ||
        g_api.set_surface == 0 || g_api.touch == 0 || g_api.destroy == 0 ||
        g_api.init_context == 0) {
        LOGE("missing one or more required siglus_android_* symbols");
    }
    if (g_api.set_messagebox_callback == 0 || g_api.submit_messagebox_result == 0) {
        LOGW("native messagebox callback symbols missing; save/quit confirmations may hang");
    }
    LOGI("siglus_android_* symbols resolved");
}

/* ANativeWindow 引用表：Rust 侧持有裸指针，必须保证其在引擎存活期间有效。 */
#define YK_MAX_WINDOWS 4
static jlong g_win_key[YK_MAX_WINDOWS];
static ANativeWindow* g_win_ptr[YK_MAX_WINDOWS];
static int g_win_count;

static void put_window(jlong key, ANativeWindow* win) {
    int i;
    for (i = 0; i < g_win_count; i++) {
        if (g_win_key[i] == key) {
            if (g_win_ptr[i] != 0) ANativeWindow_release(g_win_ptr[i]);
            g_win_ptr[i] = win;
            return;
        }
    }
    if (g_win_count < YK_MAX_WINDOWS) {
        g_win_key[g_win_count] = key;
        g_win_ptr[g_win_count] = win;
        g_win_count++;
    }
}

static void drop_window(jlong key) {
    int i;
    for (i = 0; i < g_win_count; i++) {
        if (g_win_key[i] == key) {
            if (g_win_ptr[i] != 0) ANativeWindow_release(g_win_ptr[i]);
            g_win_count--;
            g_win_key[i] = g_win_key[g_win_count];
            g_win_ptr[i] = g_win_ptr[g_win_count];
            g_win_key[g_win_count] = 0;
            g_win_ptr[g_win_count] = 0;
            return;
        }
    }
}

/* ---------------- messagebox 回调 ---------------- */

static int64_t fallback_messagebox_value(int32_t kind) {
    switch (kind) {
        case 0: return 0; /* OK */
        case 1: return 1; /* OK/CANCEL -> CANCEL */
        case 2: return 1; /* YES/NO -> NO */
        case 3: return 2; /* YES/NO/CANCEL -> CANCEL */
        default: return 0;
    }
}

static JNIEnv* attach_current_thread(int* did_attach) {
    JNIEnv* env = 0;
    if (did_attach) *did_attach = 0;
    if (g_java_vm == 0) return 0;
    if ((*g_java_vm)->GetEnv(g_java_vm, (void**) &env, JNI_VERSION_1_6) == JNI_OK) {
        return env;
    }
    if ((*g_java_vm)->AttachCurrentThread(g_java_vm, &env, 0) == JNI_OK) {
        if (did_attach) *did_attach = 1;
        return env;
    }
    return 0;
}

static void detach_current_thread(int did_attach) {
    if (did_attach && g_java_vm != 0) {
        (*g_java_vm)->DetachCurrentThread(g_java_vm);
    }
}

static void siglus_messagebox_callback(void* user_data, uint64_t request_id,
                                       int32_t kind, const char* title_utf8,
                                       const char* message_utf8) {
    jlong handle_key = (jlong) (intptr_t) user_data;
    int did_attach = 0;
    JNIEnv* env = attach_current_thread(&did_attach);
    if (env == 0 || g_activity_class == 0 || g_activity_on_messagebox == 0) {
        if (g_api.submit_messagebox_result != 0 && handle_key != 0) {
            g_api.submit_messagebox_result((void*) (intptr_t) handle_key, request_id,
                                           fallback_messagebox_value(kind));
        }
        detach_current_thread(did_attach);
        return;
    }
    {
        jstring title = (*env)->NewStringUTF(env, (title_utf8 != 0) ? title_utf8 : "Siglus");
        jstring message = (*env)->NewStringUTF(env, (message_utf8 != 0) ? message_utf8 : "");
        (*env)->CallStaticVoidMethod(env, g_activity_class, g_activity_on_messagebox,
                                     handle_key, (jlong) request_id, (jint) kind,
                                     title, message);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
            if (g_api.submit_messagebox_result != 0 && handle_key != 0) {
                g_api.submit_messagebox_result((void*) (intptr_t) handle_key, request_id,
                                               fallback_messagebox_value(kind));
            }
        }
        if (title != 0) (*env)->DeleteLocalRef(env, title);
        if (message != 0) (*env)->DeleteLocalRef(env, message);
    }
    detach_current_thread(did_attach);
}

/* ---------------- JNI 入口（C 调用约定） ---------------- */

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) {
    JNIEnv* env = 0;
    (void) reserved;
    g_java_vm = vm;
    if ((*vm)->GetEnv(vm, (void**) &env, JNI_VERSION_1_6) != JNI_OK || env == 0) {
        return JNI_ERR;
    }
    {
        jclass local = (*env)->FindClass(env, "com/yuki/yukihub/siglus/SiglusActivity");
        if (local != 0) {
            g_activity_class = (jclass) (*env)->NewGlobalRef(env, local);
            (*env)->DeleteLocalRef(env, local);
            if (g_activity_class != 0) {
                g_activity_on_messagebox = (*env)->GetStaticMethodID(
                        env, g_activity_class, "onNativeMessagebox",
                        "(JJILjava/lang/String;Ljava/lang/String;)V");
            }
        }
        /* FindClass/GetStaticMethodID 失败会留下 pending 异常；必须清掉，
         * 否则 System.loadLibrary 返回时会把异常抛给 Java 侧导致启动崩溃。 */
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
        }
    }
    if (g_activity_class == 0 || g_activity_on_messagebox == 0) {
        LOGW("failed to resolve SiglusActivity.onNativeMessagebox");
    }
    return JNI_VERSION_1_6;
}

JNIEXPORT void JNICALL
Java_com_yuki_yukihub_siglus_NativeSiglus_nativeInitAndroidContext(JNIEnv* env, jclass clazz,
                                                                  jobject app_context) {
    jobject global;
    (void) clazz;
    load_api_once();
    if (g_api.init_context == 0) return;
    if (app_context == 0) {
        LOGW("nativeInitAndroidContext: null context");
        return;
    }
    /* ndk-context 需要进程级存活的 GlobalRef（音频后端在 create 时消费它）。 */
    global = (*env)->NewGlobalRef(env, app_context);
    if (global == 0) {
        LOGE("nativeInitAndroidContext: NewGlobalRef failed");
        return;
    }
    g_api.init_context((void*) g_java_vm, (void*) global);
    LOGI("ndk-context initialized");
}

JNIEXPORT jlong JNICALL
Java_com_yuki_yukihub_siglus_NativeSiglus_create(JNIEnv* env, jclass clazz, jobject surface,
                                                 jint width_px, jint height_px,
                                                 jdouble native_scale, jstring game_dir) {
    ANativeWindow* window;
    const char* dir;
    void* handle;
    jlong key;
    (void) clazz;
    load_api_once();
    if (g_api.create == 0) {
        LOGE("create: engine symbols unavailable");
        return 0;
    }
    if (surface == 0) {
        LOGE("create: surface is null");
        return 0;
    }
    window = ANativeWindow_fromSurface(env, surface);
    if (window == 0) {
        LOGE("create: ANativeWindow_fromSurface failed");
        return 0;
    }
    dir = (game_dir == 0) ? 0 : (*env)->GetStringUTFChars(env, game_dir, 0);
    if (dir == 0 || dir[0] == 0) {
        LOGE("create: empty game dir");
        if (dir != 0) (*env)->ReleaseStringUTFChars(env, game_dir, dir);
        ANativeWindow_release(window);
        return 0;
    }
    handle = g_api.create(window,
                          (uint32_t) (width_px > 0 ? width_px : 1),
                          (uint32_t) (height_px > 0 ? height_px : 1),
                          native_scale, dir);
    (*env)->ReleaseStringUTFChars(env, game_dir, dir);
    if (handle == 0) {
        LOGE("create: engine returned null handle");
        ANativeWindow_release(window);
        return 0;
    }
    key = (jlong) (intptr_t) handle;
    put_window(key, window);

    /* 关键：立刻挂上 messagebox 回调（存档覆盖/退出确认会弹框）。 */
    if (g_api.set_messagebox_callback != 0) {
        g_api.set_messagebox_callback(handle, siglus_messagebox_callback, (void*) (intptr_t) key);
    }
    return key;
}

JNIEXPORT void JNICALL
Java_com_yuki_yukihub_siglus_NativeSiglus_setNativeMessageboxCallback(JNIEnv* env, jclass clazz,
                                                                     jlong handle) {
    (void) env; (void) clazz;
    if (g_api.set_messagebox_callback == 0 || handle == 0) return;
    g_api.set_messagebox_callback((void*) (intptr_t) handle, siglus_messagebox_callback,
                                  (void*) (intptr_t) handle);
}

JNIEXPORT void JNICALL
Java_com_yuki_yukihub_siglus_NativeSiglus_submitMessageboxResult(JNIEnv* env, jclass clazz,
                                                                jlong handle, jlong request_id,
                                                                jlong value) {
    (void) env; (void) clazz;
    if (g_api.submit_messagebox_result == 0 || handle == 0) return;
    g_api.submit_messagebox_result((void*) (intptr_t) handle, (uint64_t) request_id,
                                   (int64_t) value);
}

JNIEXPORT jint JNICALL
Java_com_yuki_yukihub_siglus_NativeSiglus_step(JNIEnv* env, jclass clazz, jlong handle,
                                               jint dt_ms) {
    (void) env; (void) clazz;
    if (g_api.step == 0 || handle == 0) return 1;
    return g_api.step((void*) (intptr_t) handle, (uint32_t) (dt_ms > 0 ? dt_ms : 0));
}

JNIEXPORT void JNICALL
Java_com_yuki_yukihub_siglus_NativeSiglus_resize(JNIEnv* env, jclass clazz, jlong handle,
                                                 jint width_px, jint height_px) {
    (void) env; (void) clazz;
    if (g_api.resize == 0 || handle == 0) return;
    g_api.resize((void*) (intptr_t) handle,
                 (uint32_t) (width_px > 0 ? width_px : 1),
                 (uint32_t) (height_px > 0 ? height_px : 1));
}

JNIEXPORT jint JNICALL
Java_com_yuki_yukihub_siglus_NativeSiglus_setSurface(JNIEnv* env, jclass clazz, jlong handle,
                                                     jobject surface, jint width_px,
                                                     jint height_px) {
    ANativeWindow* window;
    int32_t ok;
    (void) clazz;
    if (g_api.set_surface == 0 || handle == 0) return 0;
    if (surface == 0) {
        LOGW("setSurface: surface is null (ignored)");
        return 0;
    }
    window = ANativeWindow_fromSurface(env, surface);
    if (window == 0) {
        LOGE("setSurface: ANativeWindow_fromSurface failed");
        return 0;
    }
    ok = g_api.set_surface((void*) (intptr_t) handle, window,
                           (uint32_t) (width_px > 0 ? width_px : 1),
                           (uint32_t) (height_px > 0 ? height_px : 1));
    if (ok == 0) {
        ANativeWindow_release(window);
        LOGE("setSurface: engine rejected replacement surface");
        return 0;
    }
    put_window(handle, window);
    return 1;
}

JNIEXPORT void JNICALL
Java_com_yuki_yukihub_siglus_NativeSiglus_touch(JNIEnv* env, jclass clazz, jlong handle,
                                                jint phase, jdouble x_px, jdouble y_px) {
    (void) env; (void) clazz;
    if (g_api.touch == 0 || handle == 0) return;
    g_api.touch((void*) (intptr_t) handle, phase, x_px, y_px);
}

JNIEXPORT void JNICALL
Java_com_yuki_yukihub_siglus_NativeSiglus_keyDown(JNIEnv* env, jclass clazz, jlong handle,
                                                  jint key_code) {
    (void) env; (void) clazz;
    if (g_api.key_down == 0 || handle == 0) return;
    g_api.key_down((void*) (intptr_t) handle, key_code);
}

JNIEXPORT void JNICALL
Java_com_yuki_yukihub_siglus_NativeSiglus_keyUp(JNIEnv* env, jclass clazz, jlong handle,
                                                jint key_code) {
    (void) env; (void) clazz;
    if (g_api.key_up == 0 || handle == 0) return;
    g_api.key_up((void*) (intptr_t) handle, key_code);
}

JNIEXPORT void JNICALL
Java_com_yuki_yukihub_siglus_NativeSiglus_destroy(JNIEnv* env, jclass clazz, jlong handle) {
    (void) env; (void) clazz;
    if (g_api.destroy == 0 || handle == 0) return;
    if (g_api.set_messagebox_callback != 0) {
        g_api.set_messagebox_callback((void*) (intptr_t) handle, 0, 0);
    }
    g_api.destroy((void*) (intptr_t) handle);
    drop_window(handle);
}

#ifdef __cplusplus
}
#endif
