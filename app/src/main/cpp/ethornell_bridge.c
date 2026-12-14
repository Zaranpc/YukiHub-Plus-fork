/*
 * Ethornell（BGI）引擎 JNI 桥。
 *
 * ethornell-rs 的 Android 端是「宿主驱动」模型（与 FVP / Siglus 一致）：
 * Rust 侧 libethornell_mobile.so 只导出 ethornell_android_* C ABI，
 * Surface 生命周期、逐帧推进、输入、暂停、弹框请求全部由 Java 宿主负责。
 * 本库就是这两者之间的胶水：
 *   dlopen libethornell_mobile.so → dlsym 取符号 → 转发 Java 侧调用。
 *
 * 上游参考：
 *   D:\ethornell-rs-main\platform\android\include\ethornell_android.h （C ABI 定义）
 *   D:\ethornell-rs-main\platform\android\include\ABI.md              （调用契约）
 *   D:\ethornell-rs-main\crates\ethornell-mobile\src\android_jni.rs  （上游 JNI shim）
 *
 * 编译（NDK clang，产物 NEEDED 仅 Android 系统库）：
 *   $NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/clang.exe \
 *       --target=aarch64-linux-android26 -shared -fPIC -O2 \
 *       -o libyukiethornell.so ethornell_bridge.c -llog -landroid -ldl -lm
 *   llvm-strip --strip-unneeded libyukiethornell.so
 *
 * 关键契约（来自 ABI.md，别踩）：
 * - create / setSurface / detachSurface / step / input / setPaused / completeRequest /
 *   requestClose / destroy 必须串行地在**同一个引擎线程**上调用；本宿主用 UI 线程
 *   （Choreographer）驱动，天然串行。
 * - ANativeWindow 是借用：JNI 侧持有引用，只有 detach/destroy 返回后才 release；
 *   surfaceDestroyed 必须先 detach 再让窗口失效。
 * - 事件通过 poll_event 拉取：kind 1=诊断 2=确认框(需 complete_request)
 *   3=已关闭 4=标题 5=输入对话框(需 request_payload + complete_request JSON)。
 * - last_error 是线程本地的，失败后必须在同一线程立即取。
 */
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <dlfcn.h>
#include <android/log.h>
#include <android/native_window_jni.h>
#include <fcntl.h>
#include <signal.h>
#include <unistd.h>
#include <ucontext.h>

#ifdef __cplusplus
extern "C" {
#endif

#define LOG_TAG "YukiEthornellBridge"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN,  LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)

#define ETHORNELL_ANDROID_ABI_VERSION 1u

/* ---------------- C ABI 结构体（与 ethornell-mobile/src/lib.rs 的 #[repr(C)] 对齐） ---------------- */

typedef struct {
    const uint8_t* ptr;
    uint32_t len;
    uint32_t reserved;
} EthornellStringV1;

typedef struct {
    uint32_t struct_size;
    uint32_t abi_version;
    EthornellStringV1 resource_root;
    EthornellStringV1 user_root;
    EthornellStringV1 font_path;
    uint32_t text_encoding;  /* 0 = CP932/SJIS, 1 = CP936/GBK */
    uint32_t font_face_index;
    uint32_t backend;        /* 0 = Vulkan then GLES */
    uint32_t flags;
    uint32_t reserved[4];
} EthornellConfigV1;

typedef struct {
    uint32_t struct_size;
    uint32_t kind;           /* 1 move, 2 button-down, 3 button-up, 4 key-down, 5 key-up, 6 wheel, 7 cancel */
    float x;
    float y;
    int32_t code;            /* button: Windows descriptor 1/2/4/5/6; key: Windows VK */
    float value;             /* signed wheel delta */
    uint32_t reserved[2];
} EthornellInputV1;

typedef struct {
    uint32_t struct_size;
    uint32_t kind;           /* 1 diag, 2 confirmation, 3 closed, 4 title, 5 dialog */
    uint64_t request_id;
    int32_t code;
    uint32_t text_len;
    uint8_t text[2048];
} EthornellEventV1;

typedef struct {
    uint32_t struct_size;
    int32_t result;
    EthornellStringV1 text;
} EthornellResponseV1;

/* ---------------- 函数表 ---------------- */

typedef uint32_t (*abi_version_fn)(void);
typedef int32_t (*build_info_fn)(char*, uint32_t);
typedef int32_t (*phase_fn)(char*, uint32_t);
typedef uint32_t (*phase_raw_fn)(char*, uint32_t);
typedef uint32_t (*last_native_raw_fn)(void);
typedef int32_t (*watch_fn)(char*, uint32_t);
typedef int32_t (*last_error_fn)(char*, uint32_t);
typedef int32_t (*init_context_fn)(void*, void*);
typedef int32_t (*create_fn)(const EthornellConfigV1*, uint64_t*);
typedef int32_t (*set_surface_fn)(uint64_t, void*, uint32_t, uint32_t, uint64_t);
typedef int32_t (*detach_surface_fn)(uint64_t, uint64_t);
typedef int32_t (*step_fn)(uint64_t, uint64_t);
typedef int32_t (*input_fn)(uint64_t, const EthornellInputV1*);
typedef int32_t (*set_paused_fn)(uint64_t, uint32_t);
typedef int32_t (*request_close_fn)(uint64_t);
typedef int32_t (*poll_event_fn)(uint64_t, EthornellEventV1*);
typedef int32_t (*complete_request_fn)(uint64_t, uint64_t, const EthornellResponseV1*);
typedef int32_t (*request_payload_fn)(uint64_t, uint64_t, char*, uint32_t);
typedef int32_t (*destroy_fn)(uint64_t);

typedef struct {
    abi_version_fn abi_version;
    build_info_fn build_info;
    phase_fn phase;
    watch_fn watch;
    phase_raw_fn phase_raw;
    last_native_raw_fn last_native_raw;
    last_error_fn last_error;
    init_context_fn init_context;
    create_fn create;
    set_surface_fn set_surface;
    detach_surface_fn detach_surface;
    step_fn step;
    input_fn input;
    set_paused_fn set_paused;
    request_close_fn request_close;
    poll_event_fn poll_event;
    complete_request_fn complete_request;
    request_payload_fn request_payload;
    destroy_fn destroy;
} EthornellApi;

static EthornellApi g_api;
static int g_api_loaded;
static void* g_lib;
static JavaVM* g_vm;

/* ---------------- native crash diagnostics ----------------
 * Writes a compact record (signal, fault address, pc, engine phase and last
 * native opcode) to <user_root>/native-crash.log before re-raising, so an
 * Android-only SIGSEGV/SIGBUS leaves a retrievable trace without adb.
 */
static int g_crash_fd = -1;
static char g_crash_path[4096];
static char g_sigstack[64 * 1024];

static void crash_append(const char* text, size_t len) {
    if (g_crash_fd >= 0 && text != 0 && len != 0) {
        ssize_t ignored = write(g_crash_fd, text, len);
        (void) ignored;
        fsync(g_crash_fd);
    }
}

static size_t crash_put_hex(char* out, uint64_t value) {
    static const char digits[] = "0123456789abcdef";
    char reversed[16];
    size_t count = 0, index = 0;
    do {
        reversed[count++] = digits[value & 0xF];
        value >>= 4;
    } while (value != 0 && count < sizeof(reversed));
    while (count > 0) out[index++] = reversed[--count];
    return index;
}

static void crash_handler(int sig, siginfo_t* info, void* context) {
    char line[320];
    size_t n;
    uint64_t pc = 0;
    uint64_t addr = (uint64_t) (info == 0 ? 0 : (uintptr_t) info->si_addr);
    if (context != 0) {
        const ucontext_t* uc = (const ucontext_t*) context;
        pc = (uint64_t) uc->uc_mcontext.pc;
    }
    memcpy(line, "NATIVE-CRASH signal=", 20);
    n = 20;
    n += crash_put_hex(line + n, (uint64_t) sig);
    memcpy(line + n, " pc=0x", 6); n += 6;
    n += crash_put_hex(line + n, pc);
    memcpy(line + n, " addr=0x", 8); n += 8;
    n += crash_put_hex(line + n, addr);
    if (g_api.phase_raw != 0) {
        char phase[40];
        uint32_t len = g_api.phase_raw(phase, (uint32_t) sizeof(phase));
        if (len > 0 && len <= sizeof(phase)) {
            memcpy(line + n, " phase=", 7); n += 7;
            memcpy(line + n, phase, len); n += len;
        }
    }
    if (g_api.last_native_raw != 0) {
        uint32_t opcode = g_api.last_native_raw();
        memcpy(line + n, " native=0x", 10); n += 10;
        n += crash_put_hex(line + n, (uint64_t) opcode);
    }
    line[n++] = '\n';
    crash_append(line, n);
    signal(sig, SIG_DFL);
    raise(sig);
}

static void crash_install(void) {
    static int installed = 0;
    stack_t stack;
    struct sigaction action;
    if (installed) return;
    installed = 1;
    memset(&stack, 0, sizeof(stack));
    stack.ss_sp = g_sigstack;
    stack.ss_size = sizeof(g_sigstack);
    if (sigaltstack(&stack, 0) != 0) {
        LOGW("sigaltstack failed");
    }
    memset(&action, 0, sizeof(action));
    action.sa_sigaction = crash_handler;
    action.sa_flags = SA_SIGINFO | SA_ONSTACK;
    sigemptyset(&action.sa_mask);
    sigaction(SIGSEGV, &action, 0);
    sigaction(SIGBUS, &action, 0);
    sigaction(SIGABRT, &action, 0);
    sigaction(SIGILL, &action, 0);
    sigaction(SIGFPE, &action, 0);
}

static void crash_open(const char* user_root) {
    int fd;
    if (user_root == 0 || user_root[0] == 0) return;
    snprintf(g_crash_path, sizeof(g_crash_path), "%s/native-crash.log", user_root);
    fd = open(g_crash_path, O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0600);
    if (fd < 0) {
        LOGW("native crash log unavailable: %s", g_crash_path);
        return;
    }
    g_crash_fd = fd;
    crash_append("--- session start ---\n", 23);
}


static void* load_symbol(const char* sym) {
    void* p = dlsym(g_lib, sym);
    if (p == 0) {
        LOGE("dlsym failed: %s (%s)", sym, dlerror());
    }
    return p;
}

static void load_api_once(void) {
    if (g_api_loaded) return;
    g_api_loaded = 1;

    g_lib = dlopen("libethornell_mobile.so", RTLD_NOW);
    if (g_lib == 0) {
        LOGE("dlopen libethornell_mobile.so failed: %s", dlerror());
        return;
    }
    g_api.abi_version = (abi_version_fn) load_symbol("ethornell_android_abi_version");
    g_api.build_info = (build_info_fn) load_symbol("ethornell_android_build_info");
    g_api.phase = (phase_fn) load_symbol("ethornell_android_phase");
    g_api.watch = (watch_fn) load_symbol("ethornell_android_watch");
    g_api.phase_raw = (phase_raw_fn) load_symbol("ethornell_android_phase_raw");
    g_api.last_native_raw = (last_native_raw_fn) load_symbol("ethornell_android_last_native_raw");
    g_api.last_error = (last_error_fn) load_symbol("ethornell_android_last_error");
    g_api.init_context = (init_context_fn) load_symbol("ethornell_android_init_context");
    g_api.create = (create_fn) load_symbol("ethornell_android_create");
    g_api.set_surface = (set_surface_fn) load_symbol("ethornell_android_set_surface");
    g_api.detach_surface = (detach_surface_fn) load_symbol("ethornell_android_detach_surface");
    g_api.step = (step_fn) load_symbol("ethornell_android_step");
    g_api.input = (input_fn) load_symbol("ethornell_android_input");
    g_api.set_paused = (set_paused_fn) load_symbol("ethornell_android_set_paused");
    g_api.request_close = (request_close_fn) load_symbol("ethornell_android_request_close");
    g_api.poll_event = (poll_event_fn) load_symbol("ethornell_android_poll_event");
    g_api.complete_request = (complete_request_fn) load_symbol("ethornell_android_complete_request");
    g_api.request_payload = (request_payload_fn) load_symbol("ethornell_android_request_payload");
    g_api.destroy = (destroy_fn) load_symbol("ethornell_android_destroy");

    if (g_api.init_context == 0 || g_api.create == 0 || g_api.set_surface == 0 ||
        g_api.detach_surface == 0 || g_api.step == 0 || g_api.input == 0 ||
        g_api.set_paused == 0 || g_api.poll_event == 0 ||
        g_api.complete_request == 0 || g_api.request_payload == 0 ||
        g_api.destroy == 0) {
        LOGE("missing one or more required ethornell_android_* symbols");
        return;
    }
    if (g_api.abi_version != 0) {
        uint32_t version = g_api.abi_version();
        LOGI("ethornell android ABI version=%u", version);
        if (version != ETHORNELL_ANDROID_ABI_VERSION) {
            LOGE("unexpected ethornell ABI version %u (want %u)", version, ETHORNELL_ANDROID_ABI_VERSION);
        }
    }
    LOGI("ethornell_android_* symbols resolved");
}

/* ANativeWindow 借用表：每个 engine handle 一个窗口，detach/destroy 返回后才 release。 */
#define YK_MAX_WINDOWS 4
static uint64_t g_win_handle[YK_MAX_WINDOWS];
static uint64_t g_win_generation[YK_MAX_WINDOWS];
static ANativeWindow* g_win_ptr[YK_MAX_WINDOWS];
static int g_win_count;

static void store_window(uint64_t handle, uint64_t generation, ANativeWindow* win) {
    int i;
    for (i = 0; i < g_win_count; i++) {
        if (g_win_handle[i] == handle) {
            if (g_win_ptr[i] != 0) ANativeWindow_release(g_win_ptr[i]);
            g_win_ptr[i] = win;
            g_win_generation[i] = generation;
            return;
        }
    }
    if (g_win_count < YK_MAX_WINDOWS) {
        g_win_handle[g_win_count] = handle;
        g_win_generation[g_win_count] = generation;
        g_win_ptr[g_win_count] = win;
        g_win_count++;
    } else {
        LOGE("window table full, releasing new window");
        ANativeWindow_release(win);
    }
}

static void release_window(uint64_t handle, int any_generation, uint64_t generation) {
    int i;
    for (i = 0; i < g_win_count; i++) {
        if (g_win_handle[i] != handle) continue;
        if (!any_generation && g_win_generation[i] != generation) continue;
        if (g_win_ptr[i] != 0) ANativeWindow_release(g_win_ptr[i]);
        g_win_count--;
        g_win_handle[i] = g_win_handle[g_win_count];
        g_win_generation[i] = g_win_generation[g_win_count];
        g_win_ptr[i] = g_win_ptr[g_win_count];
        g_win_handle[g_win_count] = 0;
        g_win_generation[g_win_count] = 0;
        g_win_ptr[g_win_count] = 0;
        return;
    }
}

/* ------------------------------- JNI helpers ------------------------------- */

static jstring take_error_string(JNIEnv* env) {
    int32_t needed;
    char* buffer;
    jstring out;
    if (g_api.last_error == 0) return 0;
    needed = g_api.last_error(0, 0);
    if (needed <= 1) return 0;
    buffer = (char*) malloc((size_t) needed);
    if (buffer == 0) return 0;
    if (g_api.last_error(buffer, (uint32_t) needed) != needed) {
        free(buffer);
        return 0;
    }
    out = (*env)->NewStringUTF(env, buffer);
    free(buffer);
    return out;
}

static jstring take_utf8(JNIEnv* env, const uint8_t* bytes, uint32_t len) {
    char stack[2049];
    char* buffer = stack;
    jstring out;
    if (len > 2048) len = 2048;
    memcpy(buffer, bytes, len);
    buffer[len] = 0;
    out = (*env)->NewStringUTF(env, buffer);
    return out;
}

/* ---------------------------------- JNI ----------------------------------- */

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) {
    JNIEnv* env = 0;
    (void) reserved;
    g_vm = vm;
    if ((*vm)->GetEnv(vm, (void**) &env, JNI_VERSION_1_6) != JNI_OK || env == 0) {
        return JNI_ERR;
    }
    return JNI_VERSION_1_6;
}

JNIEXPORT jint JNICALL
Java_com_yuki_yukihub_ethornell_NativeEthornell_nativeInit(JNIEnv* env, jclass clazz,
                                                           jobject app_context) {
    jobject global;
    JavaVM* vm = 0;
    (void) clazz;
    load_api_once();
    if (g_api.init_context == 0) return -1;
    if (app_context == 0) {
        LOGW("nativeInit: null context");
        return -1;
    }
    if ((*env)->GetJavaVM(env, &vm) != JNI_OK || vm == 0) {
        LOGE("nativeInit: GetJavaVM failed");
        return -1;
    }
    global = (*env)->NewGlobalRef(env, app_context);
    if (global == 0) {
        LOGE("nativeInit: NewGlobalRef failed");
        return -1;
    }
    g_vm = vm;
    /* Application GlobalRef 在进程生命周期内保留（ABI v1 没有 shutdown 接口）。 */
    return g_api.init_context((void*) vm, (void*) global) == 0 ? 0 : -1;
}

JNIEXPORT jlong JNICALL
Java_com_yuki_yukihub_ethornell_NativeEthornell_nativeCreate(
        JNIEnv* env, jclass clazz, jstring resource_root, jstring user_root,
        jstring font_path, jint text_encoding, jint flags) {
    const char* root;
    const char* user;
    const char* font = "";
    EthornellConfigV1 config;
    uint64_t handle = 0;
    int32_t status;
    (void) clazz;
    load_api_once();
    if (g_api.create == 0) return 0;
    if (resource_root == 0 || user_root == 0) return 0;
    root = (*env)->GetStringUTFChars(env, resource_root, 0);
    user = (*env)->GetStringUTFChars(env, user_root, 0);
    if (font_path != 0) {
        font = (*env)->GetStringUTFChars(env, font_path, 0);
        if (font == 0) font = "";
    }
    crash_install();
    if (root != 0 && user != 0) crash_open(user);
    if (root == 0 || user == 0) {
        if (root != 0) (*env)->ReleaseStringUTFChars(env, resource_root, root);
        if (user != 0) (*env)->ReleaseStringUTFChars(env, user_root, user);
        if (font_path != 0 && font != 0 && font[0] != 0) {
            (*env)->ReleaseStringUTFChars(env, font_path, font);
        }
        return 0;
    }
    memset(&config, 0, sizeof(config));
    config.struct_size = (uint32_t) sizeof(config);
    config.abi_version = ETHORNELL_ANDROID_ABI_VERSION;
    config.resource_root.ptr = (const uint8_t*) root;
    config.resource_root.len = (uint32_t) strlen(root);
    config.user_root.ptr = (const uint8_t*) user;
    config.user_root.len = (uint32_t) strlen(user);
    config.font_path.ptr = (const uint8_t*) font;
    config.font_path.len = (uint32_t) strlen(font);
    config.text_encoding = (uint32_t) (text_encoding < 0 ? 0 : text_encoding);
    config.font_face_index = 0;
    config.backend = 0;
    config.flags = (uint32_t) flags;

    status = g_api.create(&config, &handle);

    (*env)->ReleaseStringUTFChars(env, resource_root, root);
    (*env)->ReleaseStringUTFChars(env, user_root, user);
    if (font_path != 0 && font != 0 && font[0] != 0) {
        (*env)->ReleaseStringUTFChars(env, font_path, font);
    }
    if (status != 0 || handle == 0) {
        char reason[256];
        jstring error = take_error_string(env);
        const char* text = error != 0 ? (*env)->GetStringUTFChars(env, error, 0) : 0;
        LOGE("nativeCreate failed status=%d: %s", status, text != 0 ? text : "?");
        if (error != 0) {
            if (text != 0) (*env)->ReleaseStringUTFChars(env, error, text);
            (*env)->DeleteLocalRef(env, error);
        }
        (void) reason;
        return 0;
    }
    return (jlong) handle;
}

JNIEXPORT jint JNICALL
Java_com_yuki_yukihub_ethornell_NativeEthornell_nativeSetSurface(
        JNIEnv* env, jclass clazz, jlong handle, jobject surface,
        jint width_px, jint height_px, jlong generation) {
    ANativeWindow* window;
    int32_t status;
    (void) clazz;
    if (g_api.set_surface == 0 || handle == 0) return -1;
    if (surface == 0) {
        LOGW("nativeSetSurface: surface is null");
        return -1;
    }
    window = ANativeWindow_fromSurface(env, surface);
    if (window == 0) {
        LOGE("nativeSetSurface: ANativeWindow_fromSurface failed");
        return -1;
    }
    status = g_api.set_surface((uint64_t) handle, (void*) window,
                               (uint32_t) (width_px > 0 ? width_px : 1),
                               (uint32_t) (height_px > 0 ? height_px : 1),
                               (uint64_t) generation);
    if (status != 0) {
        ANativeWindow_release(window);
        LOGE("nativeSetSurface rejected status=%d", status);
        return status;
    }
    store_window((uint64_t) handle, (uint64_t) generation, window);
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_yuki_yukihub_ethornell_NativeEthornell_nativeDetachSurface(
        JNIEnv* env, jclass clazz, jlong handle, jlong generation) {
    int32_t status;
    (void) env; (void) clazz;
    if (g_api.detach_surface == 0 || handle == 0) return -1;
    status = g_api.detach_surface((uint64_t) handle, (uint64_t) generation);
    if (status == 0) release_window((uint64_t) handle, 0, (uint64_t) generation);
    return status;
}

JNIEXPORT jint JNICALL
Java_com_yuki_yukihub_ethornell_NativeEthornell_nativeStep(
        JNIEnv* env, jclass clazz, jlong handle, jlong monotonic_time_ns) {
    (void) env; (void) clazz;
    if (g_api.step == 0 || handle == 0) return -1;
    return g_api.step((uint64_t) handle, (uint64_t) monotonic_time_ns);
}

JNIEXPORT jint JNICALL
Java_com_yuki_yukihub_ethornell_NativeEthornell_nativeInput(
        JNIEnv* env, jclass clazz, jlong handle, jint kind, jfloat x, jfloat y,
        jint code, jfloat value) {
    EthornellInputV1 input;
    (void) env; (void) clazz;
    if (g_api.input == 0 || handle == 0) return -1;
    memset(&input, 0, sizeof(input));
    input.struct_size = (uint32_t) sizeof(input);
    input.kind = (uint32_t) kind;
    input.x = x;
    input.y = y;
    input.code = code;
    input.value = value;
    return g_api.input((uint64_t) handle, &input);
}

JNIEXPORT jint JNICALL
Java_com_yuki_yukihub_ethornell_NativeEthornell_nativeSetPaused(
        JNIEnv* env, jclass clazz, jlong handle, jint reason_mask) {
    (void) env; (void) clazz;
    if (g_api.set_paused == 0 || handle == 0) return -1;
    return g_api.set_paused((uint64_t) handle, (uint32_t) reason_mask);
}

JNIEXPORT jint JNICALL
Java_com_yuki_yukihub_ethornell_NativeEthornell_nativeRequestClose(
        JNIEnv* env, jclass clazz, jlong handle) {
    (void) env; (void) clazz;
    if (g_api.request_close == 0 || handle == 0) return -1;
    return g_api.request_close((uint64_t) handle);
}

JNIEXPORT jstring JNICALL
Java_com_yuki_yukihub_ethornell_NativeEthornell_nativePollEvent(
        JNIEnv* env, jclass clazz, jlong handle, jlongArray meta) {
    EthornellEventV1 event;
    jlong fields[3];
    int32_t status;
    (void) clazz;
    if (g_api.poll_event == 0 || handle == 0 || meta == 0) return 0;
    memset(&event, 0, sizeof(event));
    event.struct_size = (uint32_t) sizeof(event);
    status = g_api.poll_event((uint64_t) handle, &event);
    if (status != 0) return 0; /* 1 = 队列为空；负数是错误，由 step 报 */
    fields[0] = (jlong) event.kind;
    fields[1] = (jlong) event.request_id;
    fields[2] = (jlong) event.code;
    (*env)->SetLongArrayRegion(env, meta, 0, 3, fields);
    return take_utf8(env, event.text, event.text_len);
}

JNIEXPORT jint JNICALL
Java_com_yuki_yukihub_ethornell_NativeEthornell_nativeCompleteRequest(
        JNIEnv* env, jclass clazz, jlong handle, jlong request_id, jint result) {
    EthornellResponseV1 response;
    (void) env; (void) clazz;
    if (g_api.complete_request == 0 || handle == 0) return -1;
    memset(&response, 0, sizeof(response));
    response.struct_size = (uint32_t) sizeof(response);
    response.result = result;
    return g_api.complete_request((uint64_t) handle, (uint64_t) request_id, &response);
}

JNIEXPORT jstring JNICALL
Java_com_yuki_yukihub_ethornell_NativeEthornell_nativeRequestPayload(
        JNIEnv* env, jclass clazz, jlong handle, jlong request_id) {
    int32_t size;
    char* buffer;
    jstring out;
    (void) clazz;
    if (g_api.request_payload == 0 || handle == 0) return 0;
    size = g_api.request_payload((uint64_t) handle, (uint64_t) request_id, 0, 0);
    if (size <= 1) return 0;
    buffer = (char*) malloc((size_t) size);
    if (buffer == 0) return 0;
    if (g_api.request_payload((uint64_t) handle, (uint64_t) request_id, buffer,
                              (uint32_t) size) != size) {
        free(buffer);
        return 0;
    }
    out = (*env)->NewStringUTF(env, buffer);
    free(buffer);
    return out;
}

JNIEXPORT jint JNICALL
Java_com_yuki_yukihub_ethornell_NativeEthornell_nativeCompleteDialog(
        JNIEnv* env, jclass clazz, jlong handle, jlong request_id, jstring answer) {
    EthornellResponseV1 response;
    const char* text;
    int32_t status;
    (void) clazz;
    if (g_api.complete_request == 0 || handle == 0) return -1;
    if (answer == 0) {
        LOGW("nativeCompleteDialog: null answer");
        return -1;
    }
    text = (*env)->GetStringUTFChars(env, answer, 0);
    if (text == 0) return -1;
    memset(&response, 0, sizeof(response));
    response.struct_size = (uint32_t) sizeof(response);
    response.result = 0;
    response.text.ptr = (const uint8_t*) text;
    response.text.len = (uint32_t) strlen(text);
    status = g_api.complete_request((uint64_t) handle, (uint64_t) request_id, &response);
    (*env)->ReleaseStringUTFChars(env, answer, text);
    return status;
}

JNIEXPORT jint JNICALL
Java_com_yuki_yukihub_ethornell_NativeEthornell_nativeDestroy(
        JNIEnv* env, jclass clazz, jlong handle) {
    int32_t status;
    (void) env; (void) clazz;
    if (g_api.destroy == 0 || handle == 0) return -1;
    crash_append("--- session clean exit ---\n", 30);
    if (g_crash_fd >= 0) {
        close(g_crash_fd);
        g_crash_fd = -1;
    }
    status = g_api.destroy((uint64_t) handle);
    release_window((uint64_t) handle, 1, 0);
    return status;
}

JNIEXPORT jstring JNICALL
Java_com_yuki_yukihub_ethornell_NativeEthornell_nativeLastError(
        JNIEnv* env, jclass clazz) {
    (void) clazz;
    load_api_once();
    return take_error_string(env);
}

JNIEXPORT jstring JNICALL
Java_com_yuki_yukihub_ethornell_NativeEthornell_nativeWatch(
        JNIEnv* env, jclass clazz) {
    char buffer[512];
    (void) clazz;
    load_api_once();
    if (g_api.watch == 0) return 0;
    buffer[0] = 0;
    if (g_api.watch(buffer, (uint32_t) sizeof(buffer)) < 0) return 0;
    buffer[sizeof(buffer) - 1] = 0;
    return (*env)->NewStringUTF(env, buffer);
}
JNIEXPORT jstring JNICALL
Java_com_yuki_yukihub_ethornell_NativeEthornell_nativePhase(
        JNIEnv* env, jclass clazz) {
    char buffer[64];
    (void) clazz;
    load_api_once();
    if (g_api.phase == 0) return 0;
    buffer[0] = 0;
    if (g_api.phase(buffer, (uint32_t) sizeof(buffer)) < 0) return 0;
    buffer[sizeof(buffer) - 1] = 0;
    return (*env)->NewStringUTF(env, buffer);
}
JNIEXPORT jstring JNICALL
Java_com_yuki_yukihub_ethornell_NativeEthornell_nativeBuildInfo(
        JNIEnv* env, jclass clazz) {
    int32_t size;
    char* buffer;
    jstring out;
    (void) clazz;
    load_api_once();
    if (g_api.build_info == 0) return 0;
    size = g_api.build_info(0, 0);
    if (size <= 1) return 0;
    buffer = (char*) malloc((size_t) size);
    if (buffer == 0) return 0;
    if (g_api.build_info(buffer, (uint32_t) size) != size) {
        free(buffer);
        return 0;
    }
    out = (*env)->NewStringUTF(env, buffer);
    free(buffer);
    return out;
}

#ifdef __cplusplus
}
#endif
