package com.yuki.yukihub.siglus;

import android.content.Context;
import android.view.Surface;

/**
 * JNI 桥：驱动 Siglus 引擎（siglus_rs）的 Android 宿主接口。
 *
 * <p>siglus_rs 与 rfvp 同为「宿主驱动」引擎：Rust 侧（{@code libsiglus.so}）只导出一组
 * {@code siglus_android_*} C ABI，Surface 生命周期与逐帧推进都由 Java 宿主负责。
 * {@code libyukisiglus.so} 负责 dlopen libsiglus.so 并转发调用
 * （实现见 {@code app/src/main/cpp/siglus_bridge.c}），本类的 native 方法即宿主与引擎之间的唯一契约。
 *
 * <p>所有方法在库缺失/引擎未就绪时都安全返回（句柄 0 即无效），绝不抛异常
 * —— 与 {@code NativeRfvp} 的风格保持一致。
 */
public final class NativeSiglus {

    /** 桥库是否加载成功。JNI 库只打包了 arm64-v8a，32 位设备上会加载失败。 */
    private static final boolean sLoaded;

    static {
        boolean loaded;
        try {
            // 只加载桥；libsiglus.so 由桥 dlopen（与上游 siglus_rs / FVP 的做法一致）。
            System.loadLibrary("yukisiglus");
            loaded = true;
        } catch (Throwable t) {
            // 缺库（如 32 位设备）时不要让类初始化直接抛 ExceptionInInitializerError，
            // 由 SiglusActivity 用 isAvailable() 给出可读的失败提示。
            loaded = false;
        }
        sLoaded = loaded;
    }

    private NativeSiglus() { }

    /** 桥库 + 引擎库是否可用（arm64 + API 28+ 才有）。 */
    public static boolean isAvailable() {
        return sLoaded;
    }

    /** ndk-context 是否已初始化（音频后端在 create 时依赖它，重复调用无副作用）。 */
    private static boolean sContextInited = false;

    /**
     * 初始化 ndk-context。必须在 {@link #create} 之前调用。
     * 内部做一次性保护：重复调用直接返回。
     */
    public static synchronized void initAndroidContext(Context context) {
        if (sContextInited || context == null) return;
        try {
            nativeInitAndroidContext(context.getApplicationContext());
            sContextInited = true;
        } catch (Throwable ignored) {
            // 引擎库缺失时静默失败：create 会返回 0，由上层提示启动失败。
        }
    }

    private static native void nativeInitAndroidContext(Context appContext);

    /**
     * 创建引擎实例并绑定 Surface；失败返回 0。
     *
     * <p>桥内部会在 create 成功后立刻挂上 messagebox 回调，因此不需要额外调用
     * {@link #setNativeMessageboxCallback}；后者只是给「引擎已建、但回调丢失」
     * 的极端情况留的手动重挂入口。
     *
     * @param gameDirUtf8 游戏根目录（真实文件系统路径；siglus_rs 用 std::fs，不支持 SAF）
     */
    public static native long create(Surface surface, int widthPx, int heightPx,
                                     double nativeScaleFactor, String gameDirUtf8);

    /** 重新挂 messagebox 回调（正常流程由 create 自动完成）。 */
    public static native void setNativeMessageboxCallback(long handle);

    /** 提交 messagebox 结果（value 语义见 {@link SiglusMessageBox}）。 */
    public static native void submitMessageboxResult(long handle, long requestId, long value);

    /**
     * 步进一帧。
     *
     * @return {@code 0} 继续；{@code >0} 引擎请求退出（正常结束游戏）；
     *         {@code <0} VM 错误（宿主应停循环，保留最后一帧供排查）
     */
    public static native int step(long handle, int dtMs);

    /** Surface 尺寸变化（物理像素）。 */
    public static native void resize(long handle, int widthPx, int heightPx);

    /**
     * 重新绑定 ANativeWindow（SurfaceView 重建 / 切后台回来时使用）。
     *
     * @return 1 成功；0 失败（调用方应提示，否则会渲染到已失效的窗口）
     */
    public static native int setSurface(long handle, Surface surface, int widthPx, int heightPx);

    /** 注入单指触摸事件（坐标为 SurfaceView 物理像素）。phase 0/1/2/3 = down/move/up/cancel。 */
    public static native void touch(long handle, int phase, double xPx, double yPx);

    /** 注入按键按下（Windows VK 语义；0x1B = Escape，即引擎自己的取消/返回键）。 */
    public static native void keyDown(long handle, int keyCode);

    /** 注入按键抬起。 */
    public static native void keyUp(long handle, int keyCode);

    /** 销毁实例。 */
    public static native void destroy(long handle);
}
