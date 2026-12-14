package com.yuki.yukihub.ethornell;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.InputType;
import android.util.Log;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Ethornell / BGI 引擎（ethornell-rs）宿主 Activity。
 *
 * <p>宿主模型与 FVP / Siglus 一致：Java 持有 SurfaceView 生命周期与 Choreographer
 * 主循环，Rust 引擎（libethornell_mobile.so）经 {@code ethornell_android_*} C ABI
 * 被逐帧驱动。引擎跑在独立进程 {@code :ethornell}，launchMode=singleInstance。
 *
 * <p>交互映射沿用上游 Android 宿主：
 * <ul>
 *   <li>单指拖动 = 鼠标左键；</li>
 *   <li>双指轻点 / 返回键 = 鼠标右键（游戏菜单）；</li>
 *   <li>双指上下拖动 = 滚轮（回看）；</li>
 *   <li>实体键盘/手柄按键按 Windows VK 语义转给引擎。</li>
 * </ul>
 * 返回键做了 YukiHub 化的增强：第一次 → 右键（开菜单），2 秒内再按 → 退出。
 *
 * <p>存档写在应用私有目录（user_root），不污染游戏目录；游戏目录只读访问。
 */
public final class EthornellActivity extends Activity implements
        SurfaceHolder.Callback,
        Choreographer.FrameCallback,
        View.OnTouchListener {

    private static final String TAG = "EthornellActivity";

    /** 与 MainActivity 共用：扫描根目录列表（换行分隔）。 */
    private static final String PREFS_NAME = "yukihub_prefs";
    private static final String KEY_SCAN_ROOT_URIS = "scan_root_uris";
    private static final String LOG_FILE_NAME = "yukihub_ethornell.log";
    private static final int MAX_ENGINE_LOG_LINES = 4000;

    /** 游戏根目录（本地真实路径；引擎用 std::fs 读取，SAF/content:// 不支持）。 */
    public static final String EXTRA_GAME_ROOT = "ethornellGameRoot";
    /** 文本编码：0 = CP932/SJIS（原版日文），1 = CP936/GBK（简体汉化）。 */
    public static final String EXTRA_TEXT_ENCODING = "ethornellTextEncoding";

    private static final long BACK_EXIT_WINDOW_MS = 2000L;

    private FrameLayout rootLayout;
    private SurfaceView surfaceView;
    private View loadingOverlay;

    /** 引擎句柄；0 = 未创建/已销毁。所有引擎调用都在 UI 线程。 */
    private long handle;
    private long generation;
    private boolean running;
    private boolean resumed;
    private boolean windowFocused;
    private boolean destroyed;
    private boolean surfaceAttached;

    private final long[] eventMeta = new long[3];
    private long lastBackMs;
    /** 心跳统计：长时间无日志时也能判断引擎是否还在出帧。 */
    private long frameCount;
    /** 引擎内部日志已镜像到公开日志的字节偏移（watchdog 线程维护）。 */
    private long engineLogOffset;

    /** 独立线程看门狗：引擎卡住时仍能持续记录阶段。 */
    private java.util.concurrent.ScheduledExecutorService watchdog;

    /** Crash diagnostics: filled once the session paths are known. */
    private static volatile File crashPublicLog;
    private static volatile File crashPrivateLog;
    private static boolean crashHandlerInstalled;

    private String gameRoot;
    private String userRoot;
    /** 追加式日志文件：优先扫描根目录，其次公共下载目录。 */
    private File logFile;

    // 触摸手势状态（UI 线程）。
    private boolean leftDown;
    private boolean twoFinger;
    private boolean twoFingerMoved;
    private float twoFingerY;
    private float wheelTravel;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        installCrashHandler();

        Intent intent = getIntent();
        gameRoot = intent == null ? null : trimOrNull(intent.getStringExtra(EXTRA_GAME_ROOT));
        if (gameRoot == null) {
            Toast.makeText(this, "Ethornell 引擎启动失败：未获取到游戏目录", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        int encoding = intent == null ? NativeEthornell.ENCODING_SJIS
                : intent.getIntExtra(EXTRA_TEXT_ENCODING, NativeEthornell.ENCODING_SJIS);

        if (!NativeEthornell.isAvailable()) {
            new AlertDialog.Builder(this)
                    .setTitle("无法启动 Ethornell 引擎")
                    .setMessage("当前设备架构不支持 Ethornell 内置引擎。\n\n"
                            + "该引擎目前仅提供 arm64-v8a 版本，需要 64 位 ARM 设备。")
                    .setPositiveButton("退出", (d, w) -> finish())
                    .setCancelable(false)
                    .show();
            return;
        }
        setContentView(buildContentView());
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        com.yuki.yukihub.util.CutoutCompat.setCutoutMode(getWindow(), true);
        surfaceView.getHolder().addCallback(this);
        surfaceView.setOnTouchListener(this);
        surfaceView.setFocusable(true);
        surfaceView.setFocusableInTouchMode(true);
        surfaceView.requestFocus();
        surfaceView.setKeepScreenOn(true);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        applyImmersive();

        String problem = validateGameDir(gameRoot);
        if (problem != null) {
            fail(problem);
            return;
        }
        userRoot = buildUserRoot(gameRoot);
        crashPrivateLog = new File(userRoot, "java-crash.log");

        // 上一次会话的引擎内部日志与崩溃记录先并入公开日志，再让 native 截断它。
        appendEngineLog("previous session");
        exportPreviousCrashFiles();

        File source = new File(gameRoot, "BGI.gdb");
        File local = new File(userRoot, "BGI.gdb");
        android.content.SharedPreferences prefs = getSharedPreferences("bgi_imports", MODE_PRIVATE);
        String key = new File(userRoot).getName();
        if (source.isFile() && source.canRead() && source.length() > 32
                && !prefs.contains(key) && !java.nio.file.Files.isSymbolicLink(source.toPath())) {
            new AlertDialog.Builder(this)
                    .setTitle("使用游戏目录的全局存档？")
                    .setMessage("BGI.gdb 包含 CG 鉴赏、已读记录和设置。导入会替换当前全局记录，不会合并。原手机全局记录会备份，普通存档槽和游戏目录不变。")
                    .setPositiveButton("导入并启动", (d, w) -> {
                        try {
                            importGlobal(source, local);
                            prefs.edit().putBoolean(key, true).apply();
                            appendLog("INFO", "Imported BGI global data");
                            startEngine(encoding);
                        } catch (java.io.IOException e) {
                            fail("全局存档导入失败，未启动游戏：" + e.getMessage());
                        }
                    })
                    .setNegativeButton("沿用手机存档", (d, w) -> {
                        prefs.edit().putBoolean(key, false).apply();
                        startEngine(encoding);
                    })
                    .setNeutralButton("仅本次跳过", (d, w) -> startEngine(encoding))
                    .setCancelable(false).show();
            return;
        }
        startEngine(encoding);
    }

    private static void importGlobal(File source, File local) throws java.io.IOException {
        java.nio.file.Path target = local.toPath();
        java.nio.file.Path tmp = java.nio.file.Files.createTempFile(target.getParent(), "gdb-", ".tmp");
        try {
            try (java.io.DataInputStream input = new java.io.DataInputStream(
                    java.nio.file.Files.newInputStream(source.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS));
                 java.io.FileOutputStream out = new java.io.FileOutputStream(tmp.toFile())) {
                byte[] header = new byte[24];
                input.readFully(header);
                // SDC stores the compressed payload length, excluding its 32-byte header.
                int size = 32 + java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(20);
                if (!new String(header, 0, 16, java.nio.charset.StandardCharsets.US_ASCII).equals("SDC FORMAT 1.00\0")
                        || size != source.length() || size <= 32 || size > 16777216) {
                    throw new java.io.IOException("不支持或不完整的 BGI.gdb");
                }
                out.write(header);
                byte[] buffer = new byte[16384];
                for (int left = size - header.length; left > 0;) {
                    int count = Math.min(left, buffer.length);
                    input.readFully(buffer, 0, count);
                    out.write(buffer, 0, count);
                    left -= count;
                }
                out.getFD().sync();
            }
            if (local.isFile()) {
                java.nio.file.Files.copy(target, target.resolveSibling("BGI.gdb.before-" + System.currentTimeMillis()));
            }
            java.nio.file.Files.move(tmp, target, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } finally {
            java.nio.file.Files.deleteIfExists(tmp);
        }
    }

    private void startEngine(int encoding) {
        if (destroyed || isFinishing() || handle != 0L) return;
        // ndk-context 必须在 create 之前初始化（音频后端依赖它）。
        NativeEthornell.nativeInit(getApplicationContext());
        long created = NativeEthornell.nativeCreate(gameRoot, userRoot, "", encoding,
                NativeEthornell.FLAG_UNREDACTED_DIAGNOSTICS);
        if (created == 0L) {
            String error = NativeEthornell.nativeLastError();
            new AlertDialog.Builder(this)
                    .setTitle("Ethornell 引擎初始化失败")
                    .setMessage("引擎库缺失、游戏目录不可读，或该设备不支持所需图形后端。\n\n"
                            + (error == null || error.isEmpty() ? "" : error + "\n\n")
                            + "游戏目录：" + gameRoot)
                    .setPositiveButton("退出", (d, w) -> finish())
                    .setCancelable(false)
                    .show();
            return;
        }
        handle = created;
        running = true;
        engineLogOffset = 0;
        appendLog("SESSION", "engine started");
        appendLog("INFO", "engine created root=" + gameRoot + " userRoot=" + userRoot
                + " encoding=" + encoding + " build=" + NativeEthornell.nativeBuildInfo());
        startWatchdog();
        publishPause();
        attachSurfaceIfPossible();
        maybeStartFrameLoop();
    }

    // ---------------- 启动前校验 ----------------

    private static @Nullable String validateGameDir(String dirPath) {
        File dir = new File(dirPath);
        if (!dir.isDirectory()) {
            return "游戏目录不存在或无法访问：\n" + dirPath
                    + "\n\nBGI/Ethornell 内置引擎只支持本地真实路径（不支持 SAF 目录）。";
        }
        File[] children = dir.listFiles();
        boolean hasArc = false;
        boolean hasMarker = false;
        if (children != null) {
            for (File child : children) {
                String name = child.getName();
                if (name == null) continue;
                String lower = name.toLowerCase(java.util.Locale.ROOT);
                if (lower.endsWith(".arc")) hasArc = true;
                if (lower.equals("bgi.gdb") || lower.equals("bgi.hvl")) hasMarker = true;
            }
        }
        if (hasArc || hasMarker) return null;
        return "该目录里既没有 .arc 资源包，也没有 BGI.gdb / BGI.hvl，"
                + "不像是 BGI/Ethornell 游戏。\n\n目录：" + dirPath;
    }

    /** 存档/全局数据写在应用私有目录，按游戏路径隔离，不写游戏目录。 */
    private String buildUserRoot(String root) {
        File base = new File(getFilesDir(), "ethornell_saves");
        String name = "game_" + Integer.toHexString(root.hashCode());
        File dir = new File(base, name);
        if (!dir.exists() && !dir.mkdirs()) {
            Log.w(TAG, "user root mkdirs failed: " + dir);
        }
        return dir.getAbsolutePath();
    }

    // ---------------- 布局 ----------------

    private View buildContentView() {
        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.BLACK);
        surfaceView = new SurfaceView(this);
        rootLayout.addView(surfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(Color.BLACK);
        ProgressBar spinner = new ProgressBar(this);
        overlay.addView(spinner, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        TextView label = new TextView(this);
        label.setText("正在启动 Ethornell 引擎…");
        label.setTextColor(0xFFB0B6C4);
        label.setTextSize(14.0f);
        label.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        lp.topMargin = (int) (72 * getResources().getDisplayMetrics().density);
        overlay.addView(label, lp);
        loadingOverlay = overlay;
        rootLayout.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return rootLayout;
    }

    private void hideLoadingOverlay() {
        if (loadingOverlay != null && rootLayout != null) {
            try { rootLayout.removeView(loadingOverlay); } catch (Throwable ignored) { }
            loadingOverlay = null;
        }
    }

    // ---------------- 生命周期 ----------------

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        applyImmersive();
        publishPause();
        maybeStartFrameLoop();
    }

    @Override
    protected void onPause() {
        resumed = false;
        stopFrameLoop();
        publishPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        running = false;
        stopFrameLoop();
        stopWatchdog();
        if (handle != 0L) {
            try { NativeEthornell.nativeDestroy(handle); } catch (Throwable ignored) { }
            handle = 0L;
        }
        surfaceAttached = false;
        appendLog("SESSION", "clean exit");
        appendEngineLog("destroy");
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        windowFocused = hasFocus;
        if (hasFocus) {
            applyImmersive();
        } else {
            leftDown = false;
            twoFinger = false;
        }
        publishPause();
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

    private void publishPause() {
        if (handle == 0L) return;
        int mask = (resumed ? 0 : NativeEthornell.PAUSE_ACTIVITY)
                | (windowFocused ? 0 : NativeEthornell.PAUSE_FOCUS);
        int status = NativeEthornell.nativeSetPaused(handle, mask);
        if (status != 0) {
            Log.w(TAG, "setPaused failed status=" + status);
        }
    }

    // ---------------- Surface ----------------

    @Override
    public void surfaceCreated(@NonNull SurfaceHolder holder) {
        // 等 surfaceChanged 拿到尺寸后统一绑定。
    }

    @Override
    public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
        if (handle == 0L || destroyed) return;
        attachSurface(holder.getSurface(), width, height);
        maybeStartFrameLoop();
    }

    @Override
    public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
        stopFrameLoop();
        detachSurface();
    }

    /** 同步绑定窗口；ANativeWindow 由 bridge 借用，detach 返回后才能释放。 */
    private void attachSurface(Surface surface, int width, int height) {
        if (surface == null || !surface.isValid()) return;
        if (surfaceAttached) detachSurface();
        generation++;
        int status = NativeEthornell.nativeSetSurface(handle, surface,
                Math.max(1, width), Math.max(1, height), generation);
        surfaceAttached = status == 0;
        if (status != 0) {
            Log.w(TAG, "setSurface failed status=" + status);
        }
    }

    /** 同步 detach：返回后宿主才能安全丢弃 ANativeWindow。 */
    private void detachSurface() {
        if (handle == 0L || !surfaceAttached) return;
        surfaceAttached = false;
        try {
            int status = NativeEthornell.nativeDetachSurface(handle, generation);
            if (status != 0) Log.w(TAG, "detachSurface failed status=" + status);
        } catch (Throwable t) {
            Log.w(TAG, "detachSurface failed", t);
        }
    }

    private void attachSurfaceIfPossible() {
        SurfaceHolder holder = surfaceView == null ? null : surfaceView.getHolder();
        if (holder == null) return;
        Surface surface = holder.getSurface();
        if (surface == null || !surface.isValid()) return;
        attachSurface(surface, surfaceView.getWidth(), surfaceView.getHeight());
    }

    // ---------------- 帧循环 ----------------

    private void maybeStartFrameLoop() {
        if (running && resumed && !destroyed && surfaceAttached) {
            Choreographer.getInstance().removeFrameCallback(this);
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    private void stopFrameLoop() {
        Choreographer.getInstance().removeFrameCallback(this);
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        if (!running || handle == 0L || destroyed) return;
        long stepStart = System.nanoTime();
        int status = NativeEthornell.nativeStep(handle, stepStart);
        long elapsedMs = (System.nanoTime() - stepStart) / 1_000_000L;
        if (elapsedMs >= 500L) {
            appendLog("PERF", "nativeStep frame=" + (frameCount + 1) + " elapsedMs=" + elapsedMs);
        }
        if (status < 0) {
            fail(NativeEthornell.nativeLastError());
            return;
        }
        frameCount++;
        hideLoadingOverlay();
        drainEvents();
        if (running && !destroyed) {
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    private void drainEvents() {
        String text;
        while (running && (text = NativeEthornell.nativePollEvent(handle, eventMeta)) != null) {
            int kind = (int) eventMeta[0];
            long requestId = eventMeta[1];
            int code = (int) eventMeta[2];
            switch (kind) {
                case NativeEthornell.EVENT_DIAGNOSTIC:
                    appendLog("DIAG", text);
                    break;
                case NativeEthornell.EVENT_CONFIRMATION:
                    appendLog("INFO", "confirmation: " + text);
                    showConfirmation(requestId, code, text);
                    break;
                case NativeEthornell.EVENT_CLOSED:
                    appendLog("INFO", "engine closed");
                    running = false;
                    finish();
                    return;
                case NativeEthornell.EVENT_TITLE:
                    appendLog("INFO", "title: " + text);
                    break;
                case NativeEthornell.EVENT_DIALOG:
                    appendLog("INFO", "dialog: " + NativeEthornell.nativeRequestPayload(handle, requestId));
                    showInputDialog(requestId, NativeEthornell.nativeRequestPayload(handle, requestId));
                    break;
                default:
                    break;
            }
        }
    }

    private void fail(String message) {
        running = false;
        stopFrameLoop();
        if (message == null || message.isEmpty()) {
            message = "未知错误（详情见 logcat）";
        }
        Log.e(TAG, "engine stopped: " + message);
        appendLog("ERROR", message);
        appendEngineLog("error");
        File target = resolveLogFile();
        String shown = message + (target == null ? ""
                : "\n\n日志已追加到：\n" + target.getAbsolutePath());
        if (isFinishing() || destroyed) return;
        new AlertDialog.Builder(this)
                .setTitle("Ethornell 引擎错误")
                .setMessage(shown)
                .setPositiveButton("退出", (d, w) -> finish())
                .setCancelable(false)
                .show();
    }

    // ---------------- 追加式日志 ----------------

    /**
     * 以「追加」方式写日志，每行都带时间戳。日志放在**扫描根目录**下
     * （例如 /storage/emulated/0/Galgame/），而不是具体游戏目录；扫描根不可写
     * 时退回公共 Download 目录。多次复现/重启的历史都会保留。
     */
    private synchronized void appendLog(String level, String message) {
        if (message == null) message = "";
        String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
                .format(new Date());
        StringBuilder lines = new StringBuilder();
        for (String line : message.split("\n", -1)) {
            lines.append(stamp).append(" [").append(level).append("] ").append(line).append('\n');
        }
        File target = resolveLogFile();
        if (target == null) return;
        try {
            FileWriter writer = new FileWriter(target, true);
            writer.write(lines.toString());
            writer.close();
        } catch (Throwable t) {
            Log.w(TAG, "append log failed: " + target, t);
        }
    }

    /** 优先扫描根目录（包含该游戏的最长前缀），其次 Download；都不可写时返回 null。 */
    private File resolveLogFile() {
        if (logFile != null) {
            crashPublicLog = logFile;
            return logFile;
        }
        for (String root : scanRootsFor(gameRoot)) {
            File dir = new File(root);
            if (!dir.isDirectory()) continue;
            File candidate = new File(dir, LOG_FILE_NAME);
            if (canAppend(candidate)) {
                logFile = candidate;
                crashPublicLog = candidate;
                return logFile;
            }
        }
        File downloads = android.os.Environment.getExternalStoragePublicDirectory(
                android.os.Environment.DIRECTORY_DOWNLOADS);
        if (downloads != null) {
            if (!downloads.exists()) downloads.mkdirs();
            File candidate = new File(downloads, LOG_FILE_NAME);
            if (canAppend(candidate)) {
                logFile = candidate;
                crashPublicLog = candidate;
                return logFile;
            }
        }
        return null;
    }

    /** 从设置里取出包含该游戏的扫描根目录，最长（最具体）的优先。 */
    private List<String> scanRootsFor(String gamePath) {
        List<String> matches = new ArrayList<>();
        String game = normalizeLogPath(gamePath);
        if (game == null) return matches;
        String joined;
        try {
            joined = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                    .getString(KEY_SCAN_ROOT_URIS, "");
        } catch (Throwable t) {
            return matches;
        }
        if (joined == null || joined.trim().isEmpty()) return matches;
        String lowerGame = game.toLowerCase(Locale.ROOT);
        for (String part : joined.split("\n")) {
            String root = normalizeLogPath(part);
            if (root == null) continue;
            String lowerRoot = root.toLowerCase(Locale.ROOT);
            if (lowerGame.equals(lowerRoot)
                    || lowerGame.startsWith(lowerRoot + "/")) {
                matches.add(root);
            }
        }
        matches.sort((a, b) -> b.length() - a.length());
        return matches;
    }

    /** 扫描根可能是纯路径或 file:// URI；content:// 无法直接写，返回 null。 */
    private static String normalizeLogPath(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) return null;
        if (value.startsWith("content://")) return null;
        if (value.startsWith("file://")) {
            try {
                value = android.net.Uri.parse(value).getPath();
            } catch (Throwable t) {
                return null;
            }
        }
        if (value == null) return null;
        value = value.replace('\\', '/');
        while (value.length() > 1 && value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value.isEmpty() ? null : value;
    }

    private static boolean canAppend(File file) {
        try {
            FileWriter writer = new FileWriter(file, true);
            writer.close();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 增量镜像引擎日志：watchdog 每 5 秒把 engine.log 新增部分写进公开日志，
     * 这样即使 App 被直接杀掉，用户手上的日志也包含完整的引擎细节。
     */
    private void mirrorEngineLog() {
        if (userRoot == null) return;
        File source = new File(userRoot, "engine.log");
        if (!source.isFile()) return;
        long size = source.length();
        if (size < engineLogOffset) {
            engineLogOffset = 0;
        }
        long remaining = size - engineLogOffset;
        if (remaining <= 0) return;
        long budget = Math.min(remaining, 256L * 1024L);
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(source, "r")) {
            raf.seek(engineLogOffset);
            byte[] buffer = new byte[(int) budget];
            raf.readFully(buffer);
            String text = new String(buffer, java.nio.charset.StandardCharsets.UTF_8);
            if (!text.isEmpty()) {
                appendLog("ENGINE", text);
            }
            engineLogOffset += buffer.length;
        } catch (Throwable t) {
            Log.w(TAG, "mirror engine log failed", t);
        }
    }

    /**
     * 把引擎自己的 tracing 日志（userRoot/engine.log，由 Rust 侧写）并入公开日志。
     * 视频解码、脚本、渲染等内部细节都在里面，无需 adb logcat。
     */
    private void appendEngineLog(String reason) {
        if (userRoot == null) return;
        File source = new File(userRoot, "engine.log");
        if (!source.isFile()) return;
        File target = resolveLogFile();
        if (target == null) return;
        String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
                .format(new Date());
        try (BufferedReader reader = new BufferedReader(new FileReader(source));
             FileWriter writer = new FileWriter(target, true)) {
            writer.write(stamp + " [ENGINE] --- engine.log reason=" + reason
                    + " size=" + source.length() + " ---\n");
            String line;
            int count = 0;
            while ((line = reader.readLine()) != null && count < MAX_ENGINE_LOG_LINES) {
                writer.write(stamp + " [ENGINE] " + line + '\n');
                count++;
            }
            if (count >= MAX_ENGINE_LOG_LINES) {
                writer.write(stamp + " [ENGINE] ...(truncated)\n");
            }
            engineLogOffset = source.length();
        } catch (Throwable t) {
            Log.w(TAG, "export engine log failed: " + source, t);
        }
    }

    /** 上一次会话的 Java/native 崩溃记录并入公开日志后删除，只保留一次。 */
    private void exportPreviousCrashFiles() {
        if (userRoot == null) return;
        for (String name : new String[]{"java-crash.log", "native-crash.log"}) {
            File file = new File(userRoot, name);
            if (!file.isFile()) continue;
            try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
                appendLog("CRASH", "--- previous " + name + " ---");
                String line;
                int count = 0;
                while ((line = reader.readLine()) != null && count < MAX_ENGINE_LOG_LINES) {
                    appendLog("CRASH", line);
                    count++;
                }
            } catch (Throwable t) {
                Log.w(TAG, "export crash log failed: " + file, t);
            }
            if (!file.delete()) Log.w(TAG, "could not delete " + file);
        }
    }

    private static void installCrashHandler() {
        if (crashHandlerInstalled) return;
        crashHandlerInstalled = true;
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            java.io.StringWriter text = new java.io.StringWriter();
            throwable.printStackTrace(new java.io.PrintWriter(text));
            String record = "JAVA-CRASH thread=" + thread.getName() + "\n" + text + "\n";
            writeCrashRecord(crashPrivateLog, record);
            writeCrashRecord(crashPublicLog, record);
            if (previous != null) previous.uncaughtException(thread, throwable);
        });
    }

    private static void writeCrashRecord(File file, String text) {
        if (file == null || text == null) return;
        try {
            java.io.FileOutputStream out = new java.io.FileOutputStream(file, true);
            out.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.flush();
            out.getFD().sync();
            out.close();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 独立线程看门狗：引擎卡死时，每 5 秒把引擎当前阶段写进日志，
     * 下次启动即可看到最后停在 create / step 的哪一步。
     */
    private void startWatchdog() {
        if (watchdog != null) return;
        watchdog = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "ethornell-watchdog");
            thread.setDaemon(true);
            return thread;
        });
        watchdog.scheduleAtFixedRate(() -> {
            try {
                mirrorEngineLog();
                String watch = NativeEthornell.nativeWatch();
                appendLog("WATCH", "watch=" + (watch == null ? "?" : watch)
                        + " frames=" + frameCount + " running=" + running);
            } catch (Throwable t) {
                Log.w(TAG, "watchdog failed", t);
            }
        }, 5, 5, java.util.concurrent.TimeUnit.SECONDS);
    }

    private void stopWatchdog() {
        if (watchdog != null) {
            watchdog.shutdownNow();
            watchdog = null;
        }
    }

    // ---------------- 弹框 ----------------

    /** kind=2：确认框。code/outputs 非 0 表示需要 Yes/No，否则只有 OK。 */
    private void showConfirmation(long requestId, int outputs, String text) {
        if (isFinishing() || destroyed) return;
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setMessage(text == null ? "" : text)
                .setCancelable(false);
        if (outputs != 0) {
            builder.setPositiveButton("是", (d, w) -> completeRequest(requestId, 1))
                    .setNegativeButton("否", (d, w) -> completeRequest(requestId, 0));
        } else {
            builder.setPositiveButton("确定", (d, w) -> completeRequest(requestId, 0));
        }
        builder.show();
    }

    private void completeRequest(long requestId, int result) {
        if (handle != 0L && !destroyed) {
            NativeEthornell.nativeCompleteRequest(handle, requestId, result);
        }
    }

    private void completeDialog(long requestId, JSONObject answer) {
        if (handle == 0L || destroyed) return;
        String json;
        try {
            JSONObject object = answer == null ? new JSONObject() : answer;
            object.put("accepted", answer != null);
            json = object.toString();
        } catch (JSONException e) {
            return;
        }
        NativeEthornell.nativeCompleteDialog(handle, requestId, json);
    }

    /** kind=5：输入对话框（input / segmented / select / date），JSON 协议见 ABI.md。 */
    private void showInputDialog(long requestId, String payload) {
        if (isFinishing() || destroyed) return;
        JSONObject request;
        try {
            request = new JSONObject(payload == null ? "" : payload);
        } catch (JSONException e) {
            completeDialog(requestId, null);
            return;
        }
        String type = request.optString("type");
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(request.optString("title", null))
                .setCancelable(false)
                .setNegativeButton("取消", (d, w) -> completeDialog(requestId, null));
        String prompt = request.optString("prompt", "");
        List<EditText> fields = new ArrayList<>();
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (16 * getResources().getDisplayMetrics().density);
        form.setPadding(padding, 0, padding, 0);
        switch (type) {
            case "input": {
                JSONArray specs = request.optJSONArray("fields");
                for (int i = 0; specs != null && i < specs.length(); i++) {
                    JSONObject spec = specs.optJSONObject(i);
                    if (spec == null) continue;
                    fields.add(addField(form, spec.optString("label"), spec.optString("initial"),
                            spec.optBoolean("numeric")));
                }
                break;
            }
            case "segmented": {
                int count = request.optInt("segments");
                for (int i = 0; i < count; i++) {
                    fields.add(addField(form, (i + 1) + "/" + count, "", request.optBoolean("numeric")));
                }
                break;
            }
            case "select": {
                JSONArray options = request.optJSONArray("options");
                String[] labels = new String[options == null ? 0 : options.length()];
                for (int i = 0; i < labels.length; i++) labels[i] = options.optString(i);
                builder.setItems(labels, (d, which) -> {
                    try {
                        JSONObject answer = new JSONObject();
                        answer.put("index", which);
                        completeDialog(requestId, answer);
                    } catch (JSONException ignored) { }
                }).show();
                return;
            }
            case "date": {
                JSONArray initial = request.optJSONArray("fields");
                for (int i = 0; i < 4; i++) {
                    fields.add(addField(form, "字段 " + (i + 1),
                            initial == null ? "" : initial.optString(i), false));
                }
                fields.add(addField(form, "月", String.valueOf(request.optInt("month") + 1), true));
                fields.add(addField(form, "日", String.valueOf(request.optInt("day") + 1), true));
                break;
            }
            default:
                completeDialog(requestId, null);
                return;
        }
        if (!prompt.isEmpty()) builder.setMessage(prompt);
        builder.setView(form).setPositiveButton("确定", (d, w) -> {
            try {
                JSONObject answer = new JSONObject();
                JSONArray texts = new JSONArray();
                if (type.equals("date")) {
                    for (int i = 0; i < 4; i++) texts.put(fields.get(i).getText().toString());
                    answer.put("month", number(fields.get(4)) - 1);
                    answer.put("day", number(fields.get(5)) - 1);
                } else {
                    for (EditText field : fields) texts.put(field.getText().toString());
                }
                answer.put("texts", texts);
                completeDialog(requestId, answer);
            } catch (JSONException ignored) { }
        }).show();
    }

    private EditText addField(LinearLayout form, String hint, String initial, boolean numeric) {
        EditText field = new EditText(this);
        field.setHint(hint);
        field.setText(initial);
        field.setSingleLine(true);
        if (numeric) {
            field.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
        }
        form.addView(field);
        return field;
    }

    private static int number(EditText field) {
        try {
            return Integer.parseInt(field.getText().toString().trim());
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    // ---------------- 输入 ----------------

    private void input(int kind, float x, float y, int code, float value) {
        if (handle == 0L || destroyed || !running) return;
        NativeEthornell.nativeInput(handle, kind, x, y, code, value);
    }

    private void rightClick(float x, float y) {
        input(NativeEthornell.INPUT_BUTTON_DOWN, x, y, NativeEthornell.BUTTON_RIGHT, 0);
        input(NativeEthornell.INPUT_BUTTON_UP, x, y, NativeEthornell.BUTTON_RIGHT, 0);
    }

    private void rightClickCenter() {
        rightClick(surfaceView.getWidth() / 2f, surfaceView.getHeight() / 2f);
    }

    @Override
    public boolean onTouch(View view, MotionEvent event) {
        if (handle == 0L || event == null) return false;
        float x = event.getX(0);
        float y = event.getY(0);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                twoFinger = false;
                leftDown = true;
                input(NativeEthornell.INPUT_MOVE, x, y, 0, 0);
                input(NativeEthornell.INPUT_BUTTON_DOWN, x, y, NativeEthornell.BUTTON_LEFT, 0);
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                if (event.getPointerCount() == 2 && !twoFinger) {
                    twoFinger = true;
                    twoFingerMoved = false;
                    twoFingerY = averageY(event);
                    wheelTravel = 0;
                    if (leftDown) {
                        leftDown = false;
                        input(NativeEthornell.INPUT_CANCEL, x, y, 0, 0);
                    }
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (twoFinger) {
                    float averageY = averageY(event);
                    wheelTravel += averageY - twoFingerY;
                    twoFingerY = averageY;
                    float notch = 48 * getResources().getDisplayMetrics().density;
                    while (Math.abs(wheelTravel) >= notch) {
                        twoFingerMoved = true;
                        float delta = Math.signum(wheelTravel);
                        wheelTravel -= delta * notch;
                        input(NativeEthornell.INPUT_WHEEL, x, y, 0, delta);
                    }
                } else if (leftDown) {
                    input(NativeEthornell.INPUT_MOVE, x, y, 0, 0);
                }
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                if (twoFinger && !twoFingerMoved && event.getPointerCount() == 2) {
                    twoFingerMoved = true;
                    rightClick(x, y);
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (leftDown) {
                    input(NativeEthornell.INPUT_MOVE, x, y, 0, 0);
                    input(NativeEthornell.INPUT_BUTTON_UP, x, y, NativeEthornell.BUTTON_LEFT, 0);
                }
                leftDown = false;
                twoFinger = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                leftDown = false;
                twoFinger = false;
                input(NativeEthornell.INPUT_CANCEL, x, y, 0, 0);
                return true;
            default:
                return false;
        }
    }

    private static float averageY(MotionEvent event) {
        float sum = 0;
        int count = Math.min(event.getPointerCount(), 2);
        for (int i = 0; i < count; i++) sum += event.getY(i);
        return sum / count;
    }

    // ---------------- 按键 ----------------

    private static int virtualKey(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                return 0x0D;
            case KeyEvent.KEYCODE_ESCAPE:
            case KeyEvent.KEYCODE_BUTTON_B:
                return 0x1B;
            case KeyEvent.KEYCODE_SPACE:
                return 0x20;
            case KeyEvent.KEYCODE_TAB:
                return 0x09;
            case KeyEvent.KEYCODE_DEL:
                return 0x08;
            case KeyEvent.KEYCODE_SHIFT_LEFT:
            case KeyEvent.KEYCODE_SHIFT_RIGHT:
                return 0x10;
            case KeyEvent.KEYCODE_CTRL_LEFT:
            case KeyEvent.KEYCODE_CTRL_RIGHT:
            case KeyEvent.KEYCODE_BUTTON_R1:
                return 0x11;
            case KeyEvent.KEYCODE_PAGE_UP:
                return 0x21;
            case KeyEvent.KEYCODE_PAGE_DOWN:
                return 0x22;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return 0x25;
            case KeyEvent.KEYCODE_DPAD_UP:
                return 0x26;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return 0x27;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return 0x28;
            default:
                if (keyCode >= KeyEvent.KEYCODE_F1 && keyCode <= KeyEvent.KEYCODE_F12) {
                    return 0x70 + keyCode - KeyEvent.KEYCODE_F1;
                }
                if (keyCode >= KeyEvent.KEYCODE_A && keyCode <= KeyEvent.KEYCODE_Z) {
                    return 'A' + keyCode - KeyEvent.KEYCODE_A;
                }
                if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
                    return '0' + keyCode - KeyEvent.KEYCODE_0;
                }
                return 0;
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        int vk = virtualKey(keyCode);
        if (vk == 0) return super.onKeyDown(keyCode, event);
        if (event.getRepeatCount() == 0) input(NativeEthornell.INPUT_KEY_DOWN, 0, 0, vk, 0);
        return true;
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        int vk = virtualKey(keyCode);
        if (vk == 0) return super.onKeyUp(keyCode, event);
        input(NativeEthornell.INPUT_KEY_UP, 0, 0, vk, 0);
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
        // 第一下等价于鼠标右键：打开/关闭游戏菜单。
        rightClickCenter();
        Toast.makeText(this, "再按一次返回键退出游戏", Toast.LENGTH_SHORT).show();
    }

    // ---------------- 工具 ----------------

    private static String trimOrNull(String value) {
        if (value == null) return null;
        String v = value.trim();
        return v.isEmpty() ? null : v;
    }
}
