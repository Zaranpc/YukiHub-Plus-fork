package com.yuki.yukihub.ethornell;

import android.content.Context;
import android.view.Surface;

/**
 * JNI 桥：驱动 Ethornell / BGI 引擎（ethornell-rs）的 Android 宿主接口。
 *
 * <p>与 FVP / Siglus 一样是「宿主驱动」引擎：Rust 侧（{@code libethornell_mobile.so}）
 * 只导出 {@code ethornell_android_*} C ABI，Surface 生命周期、逐帧推进、输入、
 * 暂停与弹框请求全部由 Java 宿主负责。{@code libyukiethornell.so} 负责 dlopen
 * 引擎并转发调用（实现见 {@code app/src/main/cpp/ethornell_bridge.c}）。
 *
 * <p><b>线程契约</b>（来自上游 {@code platform/android/include/ABI.md}）：
 * 除 {@link #nativeInit} / {@link #nativeLastError} / {@link #nativeBuildInfo} 外，
 * 所有调用必须串行地在**同一个引擎线程**上执行。本宿主用 UI 线程（Choreographer）
 * 驱动，天然满足该约束。
 *
 * <p>所有方法在库缺失时安全返回（句柄 0 即无效），不抛异常。
 */
public final class NativeEthornell {

    private static final boolean sLoaded;

    static {
        boolean loaded;
        try {
            // 只加载桥；libethornell_mobile.so 由桥 dlopen。
            System.loadLibrary("yukiethornell");
            loaded = true;
        } catch (Throwable t) {
            loaded = false;
        }
        sLoaded = loaded;
    }

    private NativeEthornell() { }

    /** 桥库是否加载成功（目前只打包 arm64-v8a）。 */
    public static boolean isAvailable() {
        return sLoaded;
    }

    // 输入种类（EthornellInputV1.kind）。
    public static final int INPUT_MOVE = 1;
    public static final int INPUT_BUTTON_DOWN = 2;
    public static final int INPUT_BUTTON_UP = 3;
    public static final int INPUT_KEY_DOWN = 4;
    public static final int INPUT_KEY_UP = 5;
    public static final int INPUT_WHEEL = 6;
    public static final int INPUT_CANCEL = 7;

    // Windows 鼠标按钮描述符。
    public static final int BUTTON_LEFT = 1;
    public static final int BUTTON_RIGHT = 2;

    // 事件种类（EthornellEventV1.kind）。
    public static final int EVENT_DIAGNOSTIC = 1;
    public static final int EVENT_CONFIRMATION = 2;
    public static final int EVENT_CLOSED = 3;
    public static final int EVENT_TITLE = 4;
    public static final int EVENT_DIALOG = 5;

    // 暂停原因位（可叠加）。
    public static final int PAUSE_ACTIVITY = 1;
    public static final int PAUSE_FOCUS = 2;

    // 文本编码（EthornellConfigV1.text_encoding）。
    public static final int ENCODING_SJIS = 0;
    public static final int ENCODING_GBK = 1;

    /**
     * YukiHub 扩展：要求引擎返回未脱敏的原始错误文本（bit3）。
     * 上游 ABI v1 的 flags 只定义了 bit0..bit2；本工程在 ethornell-mobile 里
     * 放宽了校验并实现了该位，上游宿主不会设置它，不影响兼容性。
     */
    public static final int FLAG_UNREDACTED_DIAGNOSTICS = 8;

    /** 初始化 ndk-context（必须早于 create；进程内重复调用由引擎容忍）。 */
    public static native int nativeInit(Context application);

    /** 创建引擎实例；失败返回 0（原因见 {@link #nativeLastError}）。 */
    public static native long nativeCreate(String resourceRoot, String userRoot,
                                           String fontPath, int textEncoding, int flags);

    /** 绑定/替换 Surface；generation 必须递增。 */
    public static native int nativeSetSurface(long handle, Surface surface,
                                              int widthPx, int heightPx, long generation);

    /** 解除 Surface 借用（返回后宿主才能安全丢弃窗口）。 */
    public static native int nativeDetachSurface(long handle, long generation);

    /** 步进一帧（monotonic 纳秒，即 System.nanoTime()）。 */
    public static native int nativeStep(long handle, long monotonicTimeNs);

    /** 注入输入。 */
    public static native int nativeInput(long handle, int kind, float x, float y,
                                         int code, float value);

    /** 设置暂停原因掩码（0 = 运行）。 */
    public static native int nativeSetPaused(long handle, int reasonMask);

    /** 请求引擎正常关闭（游戏内退出）。 */
    public static native int nativeRequestClose(long handle);

    /** 取下一个事件文本；无事件返回 null，meta 收到 kind / requestId / code。 */
    public static native String nativePollEvent(long handle, long[] meta);

    /** 完成确认框事件（kind=2）。 */
    public static native int nativeCompleteRequest(long handle, long requestId, int result);

    /** 取输入对话框事件（kind=5）的 JSON 描述；无则返回 null。 */
    public static native String nativeRequestPayload(long handle, long requestId);

    /** 用 JSON 回答输入对话框。 */
    public static native int nativeCompleteDialog(long handle, long requestId, String answer);

    /** 销毁实例。 */
    public static native int nativeDestroy(long handle);

    /** 最近一次失败的原因（线程本地）。 */
    public static native String nativeLastError();

    /** 引擎构建信息（诊断用）。 */
    public static native String nativeBuildInfo();
    /**
     * YukiHub 扩展：引擎当前所处的宿主阶段（create.* / step.* / idle）。
     * 引擎线程卡死时该值停在最后进入的阶段，用于定位卡死位置。
     */
    public static native String nativePhase();
    /** YukiHub 扩展：返回 "phase|group|id"，用于卡死时定位最后执行的 native。 */
    public static native String nativeWatch();
}
