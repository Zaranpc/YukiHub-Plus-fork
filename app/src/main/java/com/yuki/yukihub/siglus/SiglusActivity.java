package com.yuki.yukihub.siglus;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Siglus 引擎（siglus_rs）宿主 Activity。
 *
 * <p>宿主模型与 {@code FvpActivity} 完全一致：Java 持有 SurfaceView 生命周期与
 * Choreographer 主循环，Rust 引擎（libsiglus.so）经 {@code siglus_android_*} C ABI
 * 被逐帧驱动；引擎跑在独立进程 {@code :siglus}，launchMode=singleInstance。
 *
 * <p>与上游官方 App 相比的几点增强（与 FVP 宿主保持一致）：
 * <ol>
 *   <li>切后台回来用 {@code setSurface} 重挂窗口，<b>不重启本局</b>；</li>
 *   <li>启动期显示加载遮罩，避免黑屏干等；</li>
 *   <li>返回键转发 Windows VK_ESCAPE 给引擎（Siglus 自己的取消/菜单键），连按两次才退出；</li>
 *   <li>接原生 messagebox 回调（存档覆盖 / 退出确认），否则引擎会一直等模态结果。</li>
 * </ol>
 *
 * <p>继承 {@link Activity} 而非 AppCompatActivity：引擎界面是纯 SurfaceView，
 * 不需要 AppCompat 控件体系（与 FvpActivity 的选择一致）。
 *
 * <p>启动参数全部来自 Intent extras（见下方 EXTRA_* 常量），由
 * {@code EmulatorLauncher.buildInternalSiglusIntent} 下发。
 */
public final class SiglusActivity extends Activity implements
        SurfaceHolder.Callback,
        Choreographer.FrameCallback,
        View.OnTouchListener {

    private static final String TAG = "SiglusActivity";

    /** 游戏根目录（真实文件系统路径；siglus_rs 用 std::fs，不支持 SAF）。 */
    public static final String EXTRA_GAME_ROOT = "siglusGameRoot";

    /** 引擎侧取消/返回键（Windows VK_ESCAPE，Siglus 脚本的 cancel 键）。 */
    private static final int VK_ESCAPE = 0x1B;

    /** 双击退出窗口：首次返回键转发 ESC 并提示，窗口内再按一次才真正退出。 */
    private static final long BACK_EXIT_WINDOW_MS = 2000L;

    /** 单帧最大步进，防止切后台回来时引擎收到一个巨大的 dt。 */
    private static final int MAX_FRAME_DT_MS = 250;

    /**
     * 引擎实例 → Activity 的弱引用表，供 messagebox 回调定位宿主。
     * 回调从引擎线程进入，可能晚于 Activity 销毁，因此不能强引用。
     */
    private static final ConcurrentHashMap<Long, WeakReference<SiglusActivity>> sActivitiesByHandle =
            new ConcurrentHashMap<>();

    private FrameLayout rootLayout;
    private SurfaceView surfaceView;
    private View loadingOverlay;

    private long handle;
    private boolean running;
    private boolean surfaceReady;
    private long lastFrameNs;
    private long lastBackMs;

    private String gameRoot;

    /**
     * 原生 messagebox 回调（引擎线程调用，见 {@code siglus_bridge.c}）。
     *
     * <p>不能假设调用线程是 UI 线程：这里统一 post 到主线程弹框；Activity 已销毁时
     * 立刻提交兜底值，否则引擎会一直等这个模态结果（表现为存档/退出卡死）。
     *
     * @param engineHandle 引擎实例句柄（C ABI 的裸指针值）
     * @param requestId    引擎侧的 messagebox 请求 id，回传结果时必须原样带回
     * @param kind         0=OK / 1=OK,Cancel / 2=Yes,No / 3=Yes,No,Cancel
     * @param title        标题（可能为 null）
     * @param message      正文（可能为 null）
     */
    public static void onNativeMessagebox(long engineHandle, long requestId, int kind,
                                          String title, String message) {
        WeakReference<SiglusActivity> ref = sActivitiesByHandle.get(engineHandle);
        SiglusActivity activity = ref != null ? ref.get() : null;
        if (activity == null) {
            NativeSiglus.submitMessageboxResult(engineHandle, requestId,
                    SiglusMessageBox.fallbackValue(kind));
            return;
        }
        activity.runOnUiThread(() ->
                activity.showNativeMessagebox(engineHandle, requestId, kind, title, message));
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);

        Intent intent = getIntent();
        gameRoot = intent == null ? null : trimOrNull(intent.getStringExtra(EXTRA_GAME_ROOT));
        if (gameRoot == null) {
            Toast.makeText(this, "Siglus 引擎启动失败：未获取到游戏目录", Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        // 运行环境：siglus_rs 的 Android 库按 API 28 编译（minSdk 28），低版本直接拒绝，
        // 给明确提示而不是在 dlopen 阶段崩掉。
        if (Build.VERSION.SDK_INT < 28) {
            Toast.makeText(this, "Siglus 引擎需要 Android 9（API 28）或更高版本", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        // 只打包了 arm64-v8a 的 libsiglus.so / libyukisiglus.so：32 位设备给可读提示，不崩溃。
        if (!NativeSiglus.isAvailable()) {
            new AlertDialog.Builder(this)
                    .setTitle("无法启动 Siglus 引擎")
                    .setMessage("当前设备架构不支持 Siglus 内置引擎。\n\n"
                            + "Siglus 引擎目前仅提供 arm64-v8a 版本，"
                            + "需要 64 位 ARM 设备（绝大多数 Android 9+ 手机）。")
                    .setPositiveButton("退出", (d, w) -> finish())
                    .setCancelable(false)
                    .show();
            return;
        }

        // 启动前校验关键文件：siglus_rs 只认标准 Scene.pck + Gameexe.*（Android 大小写敏感）。
        String problem = validateGameDir(gameRoot);
        if (problem != null) {
            new AlertDialog.Builder(this)
                    .setTitle("无法启动 Siglus 游戏")
                    .setMessage(problem)
                    .setPositiveButton("退出", (d, w) -> finish())
                    .setCancelable(false)
                    .show();
            return;
        }

        setContentView(buildContentView());

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // 全屏游戏画面延伸进刘海/挖孔区（与 KRKR/Artemis/FVP 走同一套策略）。
        com.yuki.yukihub.util.CutoutCompat.setCutoutMode(getWindow(), true);
        surfaceView.getHolder().addCallback(this);
        surfaceView.setOnTouchListener(this);
        surfaceView.setFocusable(true);
        surfaceView.setFocusableInTouchMode(true);
        surfaceView.requestFocus();
        surfaceView.setKeepScreenOn(true);

        applyImmersive();
        Log.i(TAG, "onCreate root=" + gameRoot + " sdk=" + Build.VERSION.SDK_INT
                + " density=" + getResources().getDisplayMetrics().density);
    }

    // ---------- 启动前校验 ----------

    private static @Nullable String validateGameDir(String dirPath) {
        File dir = new File(dirPath);
        if (!dir.isDirectory()) {
            return "游戏目录不存在或无法访问：\n" + dirPath
                    + "\n\nSiglus 内置引擎只支持本地真实路径（不支持 SAF 目录）。";
        }
        File scene = new File(dir, "Scene.pck");
        if (scene.isFile()) {
            return null; // 标准命名，交给引擎自己解析。
        }
        File[] children = dir.listFiles();
        // 引擎内部的布局探测是大小写不敏感的（engine-detect::find_case_insensitive），
        // 所以 scene.pck/SCENE.PCK 也能正常加载，不要误报。
        if (children != null) {
            for (File child : children) {
                String name = child.getName();
                if (name != null && name.equalsIgnoreCase("scene.pck") && child.isFile()) {
                    Log.i(TAG, "Scene.pck 实际文件名：" + name + "（引擎大小写不敏感，可加载）");
                    return null;
                }
            }
        }
        // 非标准命名的汉化/替换脚本：给可执行的改名提示，不要静默失败。
        if (children != null) {
            for (File child : children) {
                String name = child.getName();
                if (name == null) continue;
                String lower = name.toLowerCase(java.util.Locale.ROOT);
                if ("scene.chs".equals(lower) || "scene.chj".equals(lower)) {
                    return "找到的是 " + name + "（汉化/替换脚本），Siglus 引擎只认标准 Scene.pck。\n\n"
                            + "请把 " + name + " 复制并重命名为 Scene.pck 后重试。\n"
                            + "说明：.chj 是日文主文本 + 外挂字幕，不保证可用；.chs 是纯中文脚本。";
                }
            }
        }
        return "未找到 Scene.pck，这不像是标准 Siglus 游戏目录。\n\n"
                + "标准 Siglus 游戏根目录应有：\n• Scene.pck\n• Gameexe.dat（或 Gameexe.ini）\n\n"
                + "目录：" + dirPath;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // singleInstance：游戏运行中再次收到启动请求时不叠加新实例。
        Toast.makeText(this, "已有 Siglus 游戏正在运行", Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyImmersive();
        maybeStartFrameLoop();
    }

    @Override
    protected void onPause() {
        stopFrameLoop();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        stopFrameLoop();
        destroyEngine();
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyImmersive();
    }

    private void applyImmersive() {
        WindowInsetsControllerCompat controller =
                ViewCompat.getWindowInsetsController(getWindow().getDecorView());
        if (controller != null) {
            controller.hide(WindowInsetsCompat.Type.systemBars());
            controller.setSystemBarsBehavior(
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    // ---------- 布局 ----------

    private View buildContentView() {
        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.BLACK);

        surfaceView = new SurfaceView(this);
        rootLayout.addView(surfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        loadingOverlay = buildLoadingOverlay();
        rootLayout.addView(loadingOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return rootLayout;
    }

    /** 启动遮罩：黑底 + 转圈 + 文案（引擎首帧渲染出来后移除）。 */
    private View buildLoadingOverlay() {
        FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(Color.BLACK);

        ProgressBar spinner = new ProgressBar(this);
        overlay.addView(spinner, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        TextView label = new TextView(this);
        label.setText("正在启动 Siglus 引擎…");
        label.setTextColor(0xFFB0B6C4);
        label.setTextSize(14.0f);
        label.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams labelParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        labelParams.topMargin = (int) (72 * getResources().getDisplayMetrics().density);
        overlay.addView(label, labelParams);
        return overlay;
    }

    private void hideLoadingOverlay() {
        if (loadingOverlay != null && rootLayout != null) {
            try { rootLayout.removeView(loadingOverlay); } catch (Throwable ignored) { }
            loadingOverlay = null;
        }
    }

    // ---------- Surface ----------

    @Override
    public void surfaceCreated(@NonNull SurfaceHolder holder) {
        if (handle != 0L) {
            // 后台恢复：Android 换了新的 ANativeWindow，重挂窗口即可，不重启本局。
            surfaceReady = NativeSiglus.setSurface(handle, holder.getSurface(),
                    surfaceWidth(holder), surfaceHeight(holder)) != 0;
            if (!surfaceReady) {
                Toast.makeText(this, "Siglus 渲染表面恢复失败", Toast.LENGTH_LONG).show();
                return;
            }
            Log.i(TAG, "surface rebound after background");
        } else {
            ensureEngine(holder);
        }
        maybeStartFrameLoop();
    }

    @Override
    public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
        if (handle == 0L) {
            ensureEngine(holder);
        } else if (surfaceReady) {
            // SurfaceChanged 在尺寸/格式变化时频繁触发：只 resize 交换链，
            // 不重建 wgpu surface（重建由 surfaceCreated/Destroyed 负责）。
            NativeSiglus.resize(handle, Math.max(1, width), Math.max(1, height));
        }
    }

    @Override
    public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
        // ANativeWindow 即将失效，但引擎必须存活：切后台不重启游戏，onDestroy 才销毁。
        surfaceReady = false;
        stopFrameLoop();
    }

    private int surfaceWidth(SurfaceHolder holder) {
        Rect frame = holder.getSurfaceFrame();
        int width = frame != null ? frame.width() : surfaceView.getWidth();
        return Math.max(1, width);
    }

    private int surfaceHeight(SurfaceHolder holder) {
        Rect frame = holder.getSurfaceFrame();
        int height = frame != null ? frame.height() : surfaceView.getHeight();
        return Math.max(1, height);
    }

    private void ensureEngine(@NonNull SurfaceHolder holder) {
        if (handle != 0L) return;

        // 必须先初始化 ndk-context，音频后端（AAudio/OpenSL）依赖它。
        NativeSiglus.initAndroidContext(getApplicationContext());

        int width = surfaceWidth(holder);
        int height = surfaceHeight(holder);
        DisplayMetrics metrics = getResources().getDisplayMetrics();
        double scale = metrics.density;

        long created = NativeSiglus.create(holder.getSurface(), width, height, scale, gameRoot);
        if (created == 0L) {
            new AlertDialog.Builder(this)
                    .setTitle("Siglus 引擎初始化失败")
                    .setMessage("引擎库缺失、游戏目录不可读，或该设备不支持所需的图形后端（Vulkan）。\n\n"
                            + "游戏目录：" + gameRoot + "\n\n"
                            + "可用 adb logcat -s siglus_rs YukiSiglusBridge 查看详细日志。")
                    .setPositiveButton("退出", (d, w) -> finish())
                    .setCancelable(false)
                    .show();
            return;
        }
        handle = created;
        surfaceReady = true;
        sActivitiesByHandle.put(handle, new WeakReference<>(this));

        // 正常流程 create 已自动挂好回调；这里再挂一次是幂等的（容错）。
        NativeSiglus.setNativeMessageboxCallback(handle);
        Log.i(TAG, "engine created: " + width + "x" + height + " scale=" + scale);
    }

    private void destroyEngine() {
        if (handle != 0L) {
            sActivitiesByHandle.remove(handle);
            try { NativeSiglus.destroy(handle); } catch (Throwable ignored) { }
            handle = 0L;
        }
    }

    // ---------- 帧循环 ----------

    private void maybeStartFrameLoop() {
        if (!running && handle != 0L && surfaceReady) {
            running = true;
            lastFrameNs = 0L;
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    private void stopFrameLoop() {
        if (running) {
            running = false;
            lastFrameNs = 0L;
            Choreographer.getInstance().removeFrameCallback(this);
        }
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        if (!running || handle == 0L || !surfaceReady) return;
        if (lastFrameNs == 0L) lastFrameNs = frameTimeNanos;
        long dtNs = frameTimeNanos - lastFrameNs;
        lastFrameNs = frameTimeNanos;

        int dtMs = (int) (dtNs / 1_000_000L);
        if (dtMs < 0) dtMs = 0;
        if (dtMs > MAX_FRAME_DT_MS) dtMs = MAX_FRAME_DT_MS;

        int status = NativeSiglus.step(handle, dtMs);
        if (status > 0) {
            finish();
            return;
        }
        if (status < 0) {
            // VM 错误不是正常退出：停循环、保留最后一帧和 Activity 供排查，
            // 同时给用户一个明确提示（否则看起来像卡死）。
            running = false;
            Toast.makeText(this, "Siglus 脚本执行错误，已停止（详情见 logcat）", Toast.LENGTH_LONG).show();
            Log.e(TAG, "siglus step returned " + status + ", frame loop stopped");
            return;
        }
        hideLoadingOverlay();
        Choreographer.getInstance().postFrameCallback(this);
    }

    // ---------- 输入 ----------

    @Override
    public boolean onTouch(View view, MotionEvent event) {
        if (handle == 0L || event == null) return false;
        // 坐标直接用 SurfaceView 内的物理像素：siglus_android_touch 内部会做
        // aspect-fit 视口到游戏逻辑坐标的映射（与 FVP 不同，这里不需要宿主换算）。
        double x = event.getX();
        double y = event.getY();
        int phase;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                phase = 0;
                break;
            case MotionEvent.ACTION_MOVE:
                phase = 1;
                break;
            case MotionEvent.ACTION_UP:
                phase = 2;
                break;
            case MotionEvent.ACTION_CANCEL:
                phase = 3;
                break;
            default:
                return false;
        }
        NativeSiglus.touch(handle, phase, x, y);
        return true;
    }

    @Override
    public void onBackPressed() {
        long now = SystemClock.uptimeMillis();
        if (lastBackMs != 0L && now - lastBackMs <= BACK_EXIT_WINDOW_MS) {
            super.onBackPressed();
            return;
        }
        lastBackMs = now;
        // 先让游戏自己处理（等价于按 Esc）：Siglus 用它关菜单/取消选择/跳过。
        NativeSiglus.keyDown(handle, VK_ESCAPE);
        NativeSiglus.keyUp(handle, VK_ESCAPE);
        Toast.makeText(this, "再按一次返回键退出游戏", Toast.LENGTH_SHORT).show();
    }

    // ---------- messagebox ----------

    private void showNativeMessagebox(long engineHandle, long requestId, int kind,
                                      String title, String message) {
        if (isFinishing() || isDestroyed()) {
            NativeSiglus.submitMessageboxResult(engineHandle, requestId,
                    SiglusMessageBox.fallbackValue(kind));
            return;
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle((title == null || title.isEmpty()) ? "Siglus" : title);
        builder.setMessage(message == null ? "" : message);
        builder.setCancelable(true);

        switch (kind) {
            case SiglusMessageBox.KIND_OK:
                builder.setPositiveButton("确定", (dialog, which) ->
                        NativeSiglus.submitMessageboxResult(engineHandle, requestId, 0));
                builder.setOnCancelListener(dialog ->
                        NativeSiglus.submitMessageboxResult(engineHandle, requestId, 0));
                break;
            case SiglusMessageBox.KIND_OK_CANCEL:
                builder.setPositiveButton("确定", (dialog, which) ->
                        NativeSiglus.submitMessageboxResult(engineHandle, requestId, 0));
                builder.setNegativeButton("取消", (dialog, which) ->
                        NativeSiglus.submitMessageboxResult(engineHandle, requestId, 1));
                builder.setOnCancelListener(dialog ->
                        NativeSiglus.submitMessageboxResult(engineHandle, requestId, 1));
                break;
            case SiglusMessageBox.KIND_YES_NO:
                builder.setPositiveButton("是", (dialog, which) ->
                        NativeSiglus.submitMessageboxResult(engineHandle, requestId, 0));
                builder.setNegativeButton("否", (dialog, which) ->
                        NativeSiglus.submitMessageboxResult(engineHandle, requestId, 1));
                builder.setOnCancelListener(dialog ->
                        NativeSiglus.submitMessageboxResult(engineHandle, requestId, 1));
                break;
            case SiglusMessageBox.KIND_YES_NO_CANCEL:
                builder.setPositiveButton("是", (dialog, which) ->
                        NativeSiglus.submitMessageboxResult(engineHandle, requestId, 0));
                builder.setNegativeButton("否", (dialog, which) ->
                        NativeSiglus.submitMessageboxResult(engineHandle, requestId, 1));
                builder.setNeutralButton("取消", (dialog, which) ->
                        NativeSiglus.submitMessageboxResult(engineHandle, requestId, 2));
                builder.setOnCancelListener(dialog ->
                        NativeSiglus.submitMessageboxResult(engineHandle, requestId, 2));
                break;
            default:
                builder.setPositiveButton("确定", (dialog, which) ->
                        NativeSiglus.submitMessageboxResult(engineHandle, requestId, 0));
                builder.setOnCancelListener(dialog ->
                        NativeSiglus.submitMessageboxResult(engineHandle, requestId, 0));
                break;
        }
        builder.show();
    }

    // ---------- 工具 ----------

    private static String trimOrNull(String value) {
        if (value == null) return null;
        String v = value.trim();
        return v.isEmpty() ? null : v;
    }
}