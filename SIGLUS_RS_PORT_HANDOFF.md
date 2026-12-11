# siglus_rs → YukiHub 移植交接文档

> **文档状态**：Handoff v1（给下一位 Agent 直接执行）
> **编写日期**：2026-12-04
> **工作目录**：`<仓库根目录>`
> **上游运行时**：`D:\siglus_rs\src`（siglus_rs commit `739cd34`）
> **原始仓库**：`<本地备份目录>`（保留为备份，**不要在这里继续开发**）
> **目标**：把 siglus_rs 作为内置 Siglus 引擎接进 YukiHub，让 YukiHub 能识别、启动、操作、存档 Siglus 游戏。

---

## 0. TL;DR（接手先看这一段）

- YukiHub 是 **Java + 少量 C JNI + 预编译 .so** 的 Android 项目，不是纯 Java，也不是 Kotlin。
- 现有内置引擎：**KRKR、ONS、Tyrano、Artemis、FVP**；外部入口：**Winlator、PC、GameHub、PSP、Android**。
- Siglus 不能自己写 VM，直接复用 **siglus_rs**（Rust，MPL-2.0，Android arm64 已有现成支持）。
- siglus_rs 的 Android 模型和 YukiHub 的 **FVP 宿主**几乎一样：
  - Rust 侧导出 C ABI：`siglus_android_*`
  - Java 侧持有 `SurfaceView` + `Choreographer`，逐帧调用 `step()`
  - JNI 桥用 `dlopen("libsiglus.so")` + `dlsym`
- 最小可用版（MVP）**12 步、约 2–4 周**；完整集成 **6 个阶段、约 25 步、1–2 个月**。
- 已下载并验证：
  - `D:\siglus_rs\app-release.apk`（上游 pre-release，`com.chino.siglus`，minSdk 28，arm64/x86_64）
  - `D:\siglus_rs\siglus.exe`（Windows 版，用于本地验证）
  - `D:\siglus_rs\anemoi_fix`（Anemoi 的 `Scene.pck`/`Gameexe.dat` 改名修复包）
- **Anemoi 不是 Siglus 原生问题**：它的汉化版把 `Scene.pck` 命名成了 `scene.chs`/`scene.chj`；其中 `.chj` 是日文主文本 + 中文叠加字幕，依赖 Windows DLL，siglus_rs 不认。MVP 只支持标准 `Scene.pck`。
- **BGI 游戏（如 `D:\巧克甜恋`）不是 Siglus**，是 BGI/Ethornell，不能走这条线；BGI 需要 `ethornell-rs`，不在本文档范围。

---

## 1. 前期聊天结论（背景）

### 1.1 YukiHub 现有引擎能力

| 类型 | 引擎 | 启动方式 |
|---|---|---|
| 内置 | KRKR / Kirikiri | `internal.krkr` |
| 内置 | ONS / ONScripter | `internal.ons` |
| 内置 | Tyrano（TyranoBuilder / TyranoScript） | `internal.tyrano` |
| 内置 | Artemis（标准 / 兼容 / 兼容 v2） | `internal.artemis*` |
| 内置 | FVP（rfvp） | `internal.fvp` |
| 外部 | Winlator | `.desktop` / Winlator |
| 外部 | PC | Winlator-CN exe 直启 |
| 外部 | GameHub | 快捷方式 |
| 外部 | PSP | PPSSPP |
| 外部 | Android | 任意应用包名 |

### 1.2 siglus_rs 的定位

- 非官方 Rust 重实现：**SiglusEngine、RealLive、AVG32、UK2**（主攻 Siglus）。
- 支持 Windows / Linux / macOS / iOS / Android / WASM / PS Vita / Switch。
- Android 端：
  - `libsiglus.so`（Rust cdylib）
  - `libsiglus_jni.so`（C++ JNI shim）
  - `SiglusGameActivity`（Java，SurfaceView + Choreographer）
  - `FramebufferGameActivity`（Java，RealLive/AVG32/UK2 的软件帧缓冲）
- 许可证：**MPL-2.0**，与 YukiHub 的 **GPL-3.0** 兼容；保留 MPL 声明，修改过的 MPL 文件按 MPL 发布。

### 1.3 已完成的验证

| 验证 | 结果 |
|---|---|
| 上游 APK 下载 | `D:\siglus_rs\app-release.apk`，SHA-256 `d636ba54...59753583` |
| 签名 | v3 有效，`CN=Siglus Android Release, O=siglus_rs` |
| Summer Pockets REFLECTION BLUE | 标准 `Scene.pck` + `Gameexe.dat`，可直接运行 |
| Anemoi（AI 汉化版） | 原目录无 `Scene.pck`，报 `Scene.pck not found`；改名 `scene.chs` 后可解析，但 `.chj` 会显示日文并在首句卡住（依赖 Windows 字幕 DLL） |
| BGI 游戏《巧克甜恋》 | BGI/Ethornell，不是 Siglus；需要 `ethornell-rs`，不适用本文档 |

### 1.4 已确定的技术决策

1. **不自己写 Siglus VM**，直接嵌入 siglus_rs。
2. 使用上游 **`game_launcher`** crate 编 cdylib，产物改名 **`libsiglus.so`**（与上游 Android 打包脚本一致）。
3. **MVP 只支持标准 `Scene.pck` + `Gameexe.dat`**；`.chs`/`.chj` 等汉化 mod 通过改名使用，不在一期做自动识别/staging。
4. JNI 桥优先复用上游 `siglus_jni.cpp`（快速 POC）；稳定后可改成 YukiHub 风格的 C 桥（参考 `rfvp_bridge.c`）。
5. 宿主 Activity 仿 **`FvpActivity`**，而不是照抄上游 `SiglusGameActivity`（YukiHub 需要自己的主题、刘海、输入、错误提示）。
6. `minSdk` 不整体升级；Siglus 入口在 **API 28+** 才显示/启用。
7. 只编 **arm64-v8a**。
8. 需要接 **messagebox 回调**，否则存档/退出确认会卡住。
9. 右键菜单和 IME 是已知缺口，二期处理。

---

## 2. 当前路径与仓库状态

### 2.1 YukiHub 工作副本

```
<仓库根目录>
  分支: main
  HEAD: 5e77852 fix(bangumi): 修正编译错误，删掉无调用者的 fetchByIdAsync
  状态: clean（从 C: 克隆，未带入 .vs/）
```

原始仓库：
```
<本地备份目录>
```
**不要在原目录继续开发**；它只作为备份。确认 D: 版本无误后，是否删除由用户决定，未确认前不要删。

### 2.2 siglus_rs 源码

```
D:\siglus_rs\src
  分支: detached HEAD（tag pre-release）
  HEAD: 739cd34d34ef00fec9d8f9fd20059d980686dfca
  license: MPL-2.0
```

上游结构要点：

```
D:\siglus_rs\src
  crates/
    game_launcher/            ← 编这个，产物改名为 libsiglus.so
    siglus_scene_vm/          ← Siglus 运行时（cdylib/staticlib）
    reallive/                 ← RealLive
    avg32/                    ← AVG32
    uk2/                      ← UK2
    siglus_assets/            ← PCK/资源读取
    siglus_key_recovery/      ← 密钥恢复
    engine-detect/            ← 引擎识别
  platform/android/
    app/src/main/cpp/siglus_jni.cpp   ← 上游 JNI shim
    app/src/main/java/com/chino/siglus/
      SiglusGameActivity.java
      NativeSiglus.java
      NativeGames.java
      FramebufferGameActivity.java
```

### 2.3 已准备好的辅助文件

```
D:\siglus_rs\
  app-release.apk                ← 上游 APK（152MB，含 arm64/x86_64）
  siglus.exe                     ← 上游 Windows 版（用于本地验证）
  README-安装说明.txt
  SHA256SUMS.txt
  anemoi_fix\
    Scene.pck                    ← 由 scene.chs 改名（82,734,857 bytes）
    Gameexe.dat                  ← 由 Gameexe.chs 改名（16,159 bytes）
    README-修复说明.txt
  anemoi_test\                   ← Windows 本地测试用（junction + 改名）
```

---

## 3. 目标与非目标

### 3.1 目标（Definition of Done）

- YukiHub 能自动识别标准 Siglus 游戏（`Gameexe.dat` + `Scene.pck`）。
- 能在 YukiHub 里选择 **SIGLUS** 引擎并启动。
- 能正常显示画面、播放音频/视频、点击推进、返回键/菜单、存档/读档。
- 能处理 messagebox（覆盖存档、退出确认）。
- 切后台/回前台不丢引擎实例。
- 能在 API 28+ arm64 设备上稳定运行。
- 不破坏现有 KRKR/ONS/Tyrano/Artemis/FVP 的行为。
- 许可证合规（MPL-2.0 声明、源码链接、修改说明）。

### 3.2 非目标（一期不做）

- 不做 RealLive/AVG32/UK2 的入口（`game_launcher` 已带，但不暴露）。
- 不自动识别 `.chs`/`.chj` 汉化 mod；用户需改名为标准 `Scene.pck`/`Gameexe.dat`。
- 不做右键映射/完整 IME（二期）。
- 不做跨设备存档同步。
- 不做 Siglus 存档格式转换/兼容原版 `.sav`。
- 不把 siglus_rs 的 Android UI/launcher 搬进 YukiHub；只复用运行时和宿主接口。

---

## 4. 架构设计

### 4.1 分层

```
YukiHub Java 层
  MainActivity / EngineDetector / EmulatorLauncher
        │ Intent
        ▼
  SiglusActivity（SurfaceView + Choreographer）
        │ JNI
        ▼
  libyukisiglus.so（JNI 桥，dlopen/dlsym）
        │ C ABI
        ▼
  libsiglus.so（siglus_rs game_launcher）
        │
        ├─ siglus_scene_vm（Siglus VM）
        ├─ siglus_assets（PCK/资源）
        ├─ siglus_key_recovery
        └─ RealLive/AVG32/UK2（本期不用）
```

### 4.2 与 FVP 的对应关系

| FVP 现有 | Siglus 新增 |
|---|---|
| `FvpActivity` | `SiglusActivity` |
| `NativeRfvp` | `NativeSiglus` |
| `app/src/main/cpp/rfvp_bridge.c` | `app/src/main/cpp/siglus_bridge.c`（或上游 `siglus_jni.cpp`） |
| `librfvp.so` | `libsiglus.so` |
| `libyukirfvp.so` | `libyukisiglus.so` |
| `internal.fvp` | `internal.siglus` |
| `EngineType.FVP` | `EngineType.SIGLUS` |

**建议直接照 `FvpActivity` 的骨架抄**，把 `NativeRfvp` 的调用换成 `NativeSiglus`。不要照抄上游 `SiglusGameActivity` 的 UI；它没有 YukiHub 的主题、刘海、虚拟按键、错误提示。

---

## 5. 阶段与流程总表

| 阶段 | 步骤数 | 内容 | 产出 | 粗估 |
|---|---:|---|---|---|
| 0. 准备 | 3 | 基线构建、锁定版本、准备测试游戏 | 可构建的 <仓库根目录> | 0.5–1 天 |
| 1. 运行时 | 4 | 编 `libsiglus.so`、校验符号 | arm64 Rust 库 | 1–3 天 |
| 2. JNI | 4 | JNI 桥、Java 包装 | `libyukisiglus.so` + `NativeSiglus` | 2–4 天 |
| 3. 宿主 | 4 | Surface/帧循环/触摸/消息框 | `SiglusActivity` | 3–5 天 |
| 4. 接线 | 5 | 枚举、识别、分发、UI | `internal.siglus` 入口 | 2–3 天 |
| 5. 设置 | 3 | 路径、key、存档、字体、权限 | 可用设置页 | 2–4 天 |
| 6. 测试/CI | 4 | 兼容矩阵、构建、许可证 | 可发布版本 | 5–10 天 |

**MVP 12 步**（只做到“能启动、能点、能退”）：

1. 编 `libsiglus.so`
2. 校验 `siglus_android_*` 符号
3. 写 JNI 桥
4. 写 `NativeSiglus`
5. 写 `SiglusActivity`
6. 注册 Manifest
7. 加 `EngineType.SIGLUS`
8. `EngineDetector` 加识别
9. `MainActivity` 加默认包名/入库/分发
10. `EmulatorLauncher.buildInternalSiglusIntent`
11. 放 `libsiglus.so` / `libyukisiglus.so` + 许可证
12. 用 Summer Pockets 跑通

**完整流程**在 MVP 基础上增加：messagebox、surface 重建、存储/key/存档、字体、BigScreen、筛选、IME/右键、CI、测试矩阵。

---

## 6. 详细任务

### 6.1 阶段 0：准备

#### 6.1.1 基线构建

在 `<仓库根目录>` 执行：

```bash
cd /d/YukiHub
./gradlew assembleDebug --no-daemon
```

要求：

- `BUILD SUCCESSFUL`
- 产物 `app/build/outputs/apk/debug/app-debug.apk`
- 记录当前 commit 和构建时间，后续对比是否引入回归。

注意：

- YukiHub 使用 JDK 17、Gradle 8.1.1、compileSdk 33、minSdk 26。
- 当前机器已安装 Android SDK（`C:\Android\Sdk`），但**没有 NDK**。编 `libsiglus.so` 前要装 NDK（26.3 或 28）或用 GitHub Actions。
- 首次构建会自动下载 SDK Platform 33 / Build-Tools 30.0.3（已在原机器上装过；D: 副本沿用同一 SDK）。

#### 6.1.2 锁定上游

- 使用 `D:\siglus_rs\src` 的 **commit `739cd34`**。
- 不要直接跟 `main`；siglus_rs 是 pre-release，依赖固定版本的 `winit`/`wgpu`。
- 在文档/提交信息中记录 commit 和构建命令。

#### 6.1.3 测试游戏

| 游戏 | 路径 | 用途 |
|---|---|---|
| Summer Pockets REFLECTION BLUE | `D:\Summer_Pockets_Reflection_Blue【双汉化组版本】` | 标准 `Scene.pck`，已验证可运行 |
| Anemoi（AI 汉化） | `D:\PC\anemoi` | 非标准命名；用 `scene.chs` → `Scene.pck` 测试 |
| 任意带 key 的 Siglus 游戏 | 用户提供 | 验证 `key.toml`/自动恢复 |

Anemoi 备注：

- `D:\PC\anemoi` 没有 `Scene.pck`，有 `scene.chs` / `scene.chj`。
- `scene.chs` 是纯中文（82,734,857 bytes），`scene.chj` 是中日对照（86,903,227 bytes，主文本日文 + 字幕 DLL）。
- `Gameexe.chs` 16,159 bytes；原版 `Gameexe.dat` 16,120 bytes。
- siglus_rs **只认** `Scene.pck` + `Gameexe.dat`。测试时用 `D:\siglus_rs\anemoi_fix` 的两个文件。
- `.chj` 在 siglus_rs 里会显示日文并可能在首句卡住，不要作为验收用例；用 `.chs` 或原版。

---

### 6.2 阶段 1：编 `libsiglus.so`

#### 6.2.1 工具链

需要：

- Rust stable（siglus_rs 使用 edition 2024，建议 **1.85+**）
- `cargo-ndk`
- Android NDK **26.3** 或 **28**（上游 CI 用 26.3；YukiHub 的 SDK 里没有，需要 sdkmanager 安装）
- `rustup target add aarch64-linux-android`

Windows 上建议用 **WSL2** 或 GitHub Actions；纯 Windows 也可以，但要正确设置 `ANDROID_NDK_HOME`。

#### 6.2.2 构建命令

在 `D:\siglus_rs\src`：

```bash
export ANDROID_NDK_HOME=/path/to/android-ndk   # 26.3 或 28

cargo ndk -t arm64-v8a -p 28 -o jniLibs \
  build --release -p game_launcher

# 上游打包脚本的做法：把 libgame_launcher.so 改名成 libsiglus.so
mv jniLibs/arm64-v8a/libgame_launcher.so \
   jniLibs/arm64-v8a/libsiglus.so
```

说明：

- `-p 28` 是 API level，不是 package。
- 上游也支持 x86_64；YukiHub 只需要 arm64。
- 产物约 **25MB**（release）。
- 如果链接需要 `libc++_shared.so`，一并放进 `jniLibs/arm64-v8a/`。

#### 6.2.3 校验

```bash
llvm-nm -D --defined-only jniLibs/arm64-v8a/libsiglus.so \
  | grep -E 'siglus_android_|game_fb_'

readelf -d jniLibs/arm64-v8a/libsiglus.so | grep NEEDED
```

必须存在：

- `siglus_android_init_context`
- `siglus_android_create`
- `siglus_android_step`
- `siglus_android_resize`
- `siglus_android_set_surface`
- `siglus_android_touch`
- `siglus_android_key_down`
- `siglus_android_key_up`
- `siglus_android_destroy`
- `siglus_android_set_native_messagebox_callback`
- `siglus_android_submit_messagebox_result`

以后要开 RealLive/AVG32/UK2 还需要 `game_fb_*`；本期可以不验。

#### 6.2.4 产物落位

```
<仓库根目录>\app\src\main\jniLibs\arm64-v8a\libsiglus.so
<仓库根目录>\app\src\main\jniLibs\arm64-v8a\libyukisiglus.so
```

记录：

- 上游 commit
- 构建命令
- `sha256sum`
- NDK/Rust 版本

建议在 `THIRD_PARTY_NOTICES.txt` 里写清楚来源和许可证。

---

### 6.3 阶段 2：JNI 桥

#### 6.3.1 两条路线

**路线 A（推荐 POC）：改上游 `siglus_jni.cpp`**

- 文件：`D:\siglus_rs\src\platform\android\app\src\main\cpp\siglus_jni.cpp`
- 它已经实现：
  - `dlopen("libsiglus.so")`
  - `dlsym` 解析 `siglus_*` / `game_*`
  - `ANativeWindow_fromSurface`
  - messagebox 回调
  - touch/key/resize/setSurface
- 需要改：
  - Java 包名 `com.chino.siglus` → `com.yuki.yukihub.siglus`
  - JNI 函数名 `Java_com_chino_siglus_*` → `Java_com_yuki_yukihub_siglus_*`
  - `FindClass` / `GetStaticMethodID` 的类路径
- 用 NDK/CMake 编成 `libyukisiglus.so`，提交进 jniLibs。

**路线 B（与 YukiHub 风格一致）：写 C 桥**

- 参考 `<仓库根目录>\app\src\main\cpp\rfvp_bridge.c`
- 用 `dlopen`/`dlsym`，手写 `ANativeWindow_*` / `__android_log_print` 原型
- 用 gcc + linkstub 编译（和现有 `libyukirfvp.so` 一样）
- 优点：不依赖 C++ 运行时，和仓库现有原生库风格一致
- 缺点：messagebox 回调、JNI 全局引用要自己写

**建议**：POC 先用 A，跑通后如果维护性有问题再换 B。

#### 6.3.2 C ABI（准确签名）

来自 `crates/siglus_scene_vm/src/android_host.rs`：

```c
void  siglus_android_init_context(void* java_vm, void* android_context);
void* siglus_android_create(void* native_window,
                            uint32_t width_px, uint32_t height_px,
                            double native_scale_factor,
                            const char* game_dir_utf8);
void  siglus_android_set_native_messagebox_callback(
          void* handle, callback, void* user_data);
void  siglus_android_submit_messagebox_result(
          void* handle, uint64_t request_id, int64_t value);
int32_t siglus_android_step(void* handle, uint32_t dt_ms);
void  siglus_android_resize(void* handle, uint32_t w, uint32_t h);
int32_t siglus_android_set_surface(void* handle, void* native_window,
                                   uint32_t w, uint32_t h);
void  siglus_android_touch(void* handle, int32_t phase,
                           double x_px, double y_px);
void  siglus_android_key_down(void* handle, int32_t key_code);
void  siglus_android_key_up(void* handle, int32_t key_code);
void  siglus_android_key_event(void* handle, int32_t key_code,
                               const char* text_utf8, int32_t is_repeat);
void  siglus_android_text_input(void* handle, const char* text_utf8);
void  siglus_android_ime_preedit(void* handle, const char* text_utf8,
                                 int32_t cursor_start, int32_t cursor_end);
int32_t siglus_android_ime_area(void* handle, int32_t* out_xywh);
int32_t siglus_android_editbox_accepts_direct_text(void* handle);
void  siglus_android_destroy(void* handle);
```

`phase`：上游 Java 使用 **0 = down, 1 = move, 2 = up, 3 = cancel**。

#### 6.3.3 Java `NativeSiglus`

建议方法：

```java
public final class NativeSiglus {
    static { System.loadLibrary("yukisiglus"); }

    public static synchronized void initAndroidContext(Context ctx);
    public static native long create(Surface surface, int w, int h,
                                     double scale, String gameDirUtf8);
    public static native void setMessageboxCallback(long handle);
    public static native void submitMessageboxResult(long handle,
                                                     long requestId, long value);
    public static native int step(long handle, int dtMs);
    public static native void resize(long handle, int w, int h);
    public static native int setSurface(long handle, Surface surface,
                                        int w, int h);
    public static native void touch(long handle, int phase,
                                    double xPx, double yPx);
    public static native void keyDown(long handle, int vk);
    public static native void keyUp(long handle, int vk);
    public static native void destroy(long handle);
}
```

规则：

- 所有 native 方法在库缺失/句柄为 0 时安全返回，不抛异常（参考 `NativeRfvp`）。
- `initAndroidContext` 必须在 `create` 前调用一次。
- `create` 失败返回 0，Activity 要提示并 finish。

#### 6.3.4 Messagebox 回调

上游 C++ shim 的回调签名（Java 侧）：

```java
static void onNativeMessagebox(long handle, long requestId, int kind,
                               String title, String message)
```

`kind`：

- 0 = OK
- 1 = OK / Cancel
- 2 = Yes / No
- 3 = Yes / No / Cancel

实现：

- 用 `AlertDialog` 显示 title/message。
- 用户选择后调用 `submitMessageboxResult(handle, requestId, value)`。
- 取消/Activity 已销毁时也要提交一个 fallback 值，否则引擎会一直等。
- 用 `Map<Long, WeakReference<SiglusActivity>>` 或静态引用按 handle 找 Activity。

---

### 6.4 阶段 3：`SiglusActivity`

#### 6.4.1 骨架

照 `<仓库根目录>\app\src\main\java\com\yuki\yukihub\fvp\FvpActivity.java`：

- `SurfaceView` + `SurfaceHolder.Callback`
- `Choreographer.FrameCallback`
- `setKeepScreenOn(true)`
- `WindowCompat.setDecorFitsSystemWindows(false)`
- `CutoutCompat.setCutoutMode(window, true)`
- 全屏沉浸

#### 6.4.2 Intent extras

```java
public static final String EXTRA_GAME_ROOT = "gameRoot";
public static final String EXTRA_SCALE = "scale";
public static final String EXTRA_NLS = "nls";       // 预留给 RealLive
public static final String EXTRA_KEY_PATH = "keyPath"; // 可选
```

MVP 只需要 `EXTRA_GAME_ROOT` + 默认 scale。

#### 6.4.3 生命周期

```text
onCreate:
  - 读 gameRoot；为空则 Toast + finish
  - 校验 Gameexe.dat + Scene.pck 存在（失败给明确提示）
  - initAndroidContext(this)
  - buildContentView()（FrameLayout + SurfaceView）
  - holder.addCallback(this)
  - setOnTouchListener(this)
  - requestFocus / keepScreenOn / immersive

surfaceCreated:
  - handle == 0 ? create(surface, w, h, density, gameRoot)
                : setSurface(handle, surface, w, h)
  - setMessageboxCallback(handle)
  - surfaceReady = true
  - maybeStartFrameLoop()

surfaceChanged:
  - resize(handle, w, h)

surfaceDestroyed:
  - surfaceReady = false
  - stopFrameLoop()      // 不要 destroy

onPause:
  - stopFrameLoop()

onResume:
  - applyImmersive()
  - maybeStartFrameLoop()

onDestroy:
  - stopFrameLoop()
  - if (handle != 0) destroy(handle)
```

#### 6.4.4 帧循环

```java
doFrame(frameTimeNanos):
  if (!running || handle == 0 || !surfaceReady) return;
  dt = clamp((frameTimeNanos - lastFrameNs) / 1_000_000, 0, 250);
  int status = NativeSiglus.step(handle, dt);
  if (status > 0) { finish(); return; }
  if (status < 0) { stopFrameLoop(); return; } // 调试用
  postFrameCallback(this);
```

#### 6.4.5 输入

- 触摸：`ACTION_DOWN=0, MOVE=1, UP=2, CANCEL=3`
- 坐标：传 **SurfaceView 物理像素**；C ABI 内部会做 aspect-fit 映射
- 返回键：
  - 发 `keyDown(0x1B)` + `keyUp(0x1B)`
  - 2 秒内按两次退出（参考上游 `SiglusGameActivity`）
- 可选虚拟按键：ESC / Ctrl / Up（复用 `FvpVirtualKeys` 的思路，但不要直接依赖 `NativeRfvp`）

#### 6.4.6 已知缺口

- **没有右键 API**：`siglus_android_touch` 没有 button 参数；Siglus 的右键菜单可能要用 ESC 替代，必要时给上游加 `siglus_android_mouse_button(handle, button, down)`。
- **IME**：上游 Android 宿主没接 `text_input`/`ime_preedit`；名字输入需要自己加隐藏 `EditText` + `InputConnection`。一期可以先不做。

---

### 6.5 阶段 4：YukiHub 接线

> 以下行号基于 `<仓库根目录>` 当前 HEAD `5e77852`；改动时用符号搜索，不要只信行号。

#### 6.5.1 `model/EngineType.java`

在 `FVP` 后加：

```java
SIGLUS("Siglus"),
```

注意：

- engine 以字符串存 DB，加枚举不需要迁移。
- `EngineType.fromString` 不认识旧值会落到 `UNKNOWN`，兼容。

#### 6.5.2 `scanner/EngineDetector.java`

两个探测入口必须同步改：

- `detect(DocumentFile dir, int featureDepth)`（约 45 行）
- `detect(String dirUri, int featureDepth, ChildProvider provider)`（约 115 行）

特征收集也有两份：

- `collectFeatures(...)`（约 276 行）
- `collectFeaturesFromChildren(...)`（约 154 行）

新增 `FeatureState` 字段：

```java
boolean hasSiglusScene;
boolean hasSiglusConfig;
```

收集：

```java
if (lower.equals("scene.pck")) s.hasSiglusScene = true;
if (lower.equals("gameexe.dat") || lower.equals("gameexe.ini"))
    s.hasSiglusConfig = true;
```

注意：

- Android/Linux 大小写敏感；`Scene.pck` 在游戏中确实是大写 S。用 `lower` 比较可以兼容。
- Anemoi 的 `scene.chs`/`scene.chj` **不在一期识别范围**；不要因此把它误判成 Siglus 标准版。
- `Gameexe.ini` 也是 RealLive 的标记；**必须要求 `Scene.pck` 同时存在**，避免和 RealLive 冲突。

评分：

```java
if (s.hasSiglusScene && s.hasSiglusConfig) {
    score(r, EngineType.SIGLUS, 96, "[游戏目录]");
}
```

放在 Tyrano/Artemis/KRKR/ONS/FVP 判定之前或之后都可以；96 分足够高。

#### 6.5.3 `MainActivity.java`

需要改的位置（用符号搜索确认）：

1. 引擎下拉数组（约 9645 行）：

```java
new String[]{"AUTO", "KIRIKIRI", "ONS", "TYRANO", "ARTEMIS",
             "FVP", "SIGLUS", "WINLATOR", "PC", "GAMEHUB",
             "PSP", "ANDROID", "UNKNOWN"}
```

2. `engineIndex(EngineType e)`（约 10209 行）：给 SIGLUS 分配索引，并**同步调整后面所有索引**。

3. `defaultEmulatorPackageForEngine(String engine)`（约 9908 行）：

```java
if ("SIGLUS".equals(engine)) return "internal.siglus";
```

4. `importScannedGames(...)`（约 12279 行）：

```java
if (r.engine == EngineType.SIGLUS) g.emulatorPackage = "internal.siglus";
```

5. `launchGameInternal(...)`（约 13045 行）：

```java
if (pkg.startsWith("internal.siglus")) {
    Intent intent = EmulatorLauncher.buildInternalSiglusIntent(
            this, game.rootUri, launchTarget, SiglusLaunchPrefs.load(...));
    if (intent == null) {
        lastLaunchFailReason = "Siglus 引擎无法定位游戏目录（SAF 目录不支持内置引擎），请选择本地真实路径";
        return false;
    }
    return startActivitySafely(intent);
}
```

6. `resolveLaunchType(...)`（约 13138 行）：

```java
if (pkg.startsWith("internal.siglus")) return "internal.siglus";
```

7. 引擎筛选（约 5163、5459 行）：加 `"SIGLUS"`。

8. `defaultLaunchTargetForEngine(...)`（约 12171 行）：Siglus 返回 `[游戏目录]`。

9. 引擎设置菜单（约 6269、8797 行）：Siglus 可选加“引擎设置”；一期可以先不加。

#### 6.5.4 `launcher/EmulatorLauncher.java`

参考：

- `buildInternalTyranoIntent`（约 674 行）
- `buildInternalFvpIntent`（约 718 行）
- `buildInternalOnsIntent`（约 764 行）

新增：

```java
public static Intent buildInternalSiglusIntent(Context context,
                                               String gamePath,
                                               String launchTarget,
                                               SiglusLaunchPrefs prefs) {
    String rootPath = stripFileScheme(uriToFilePath(gamePath));
    if (rootPath == null || rootPath.trim().isEmpty()
            || rootPath.startsWith("content://")) {
        return null;
    }
    Intent i = new Intent(context, SiglusActivity.class);
    i.putExtra(SiglusActivity.EXTRA_GAME_ROOT, rootPath);
    i.putExtra("rootUri", gamePath);
    i.putExtra("launchTarget", launchTarget);
    i.putExtra("launchMode", "internal.siglus");
    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
            | Intent.FLAG_GRANT_READ_URI_PERMISSION
            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
    return i;
}
```

注意：

- siglus_rs 只认真实文件系统路径；`content://` 直接拒绝。
- 和 FVP 一样，SAF 目录需要用户重新选本地路径。
- `launchTarget` 对 Siglus 固定 `[游戏目录]`。

#### 6.5.5 `AndroidManifest.xml`

参考 FVP activity（约 362 行）：

```xml
<activity
    android:name="com.yuki.yukihub.siglus.SiglusActivity"
    android:exported="false"
    android:process=":siglus"
    android:launchMode="singleInstance"
    android:taskAffinity="com.yuki.yukihub.Siglus"
    android:screenOrientation="sensorLandscape"
    android:theme="@android:style/Theme.Black.NoTitleBar.Fullscreen"
    android:windowSoftInputMode="adjustNothing"
    android:configChanges="keyboard|keyboardHidden|navigation|orientation|screenLayout|screenSize|smallestScreenSize|uiMode|density|fontScale|locale|layoutDirection" />
```

#### 6.5.6 `bigscreen/BigScreenLauncher.java`

约 195–241 行：

- 默认包名 `internal.siglus`
- launchTarget `[游戏目录]`
- 不要让 BigScreen 把它当外部应用启动

#### 6.5.7 `jniLibs`

放入：

```
app/src/main/jniLibs/arm64-v8a/libsiglus.so
app/src/main/jniLibs/arm64-v8a/libyukisiglus.so
```

可选：

```
app/src/main/jniLibs/arm64-v8a/libc++_shared.so
```

如果 `readelf -d` 显示需要它。

#### 6.5.8 许可证

`app/src/main/assets/THIRD_PARTY_NOTICES.txt` 追加：

- siglus_rs，MPL-2.0
- 源码地址：`https://github.com/xmoezzz/siglus_rs`
- 使用的 commit
- 如果修改了 MPL 文件，说明修改并按要求发布

---

### 6.6 阶段 5：存储、密钥、存档、字体

#### 6.6.1 真实路径与权限

- 只支持真实路径；`content://` 拒绝。
- 把 Siglus 加入“内置引擎需要所有文件访问”提示（MainActivity 约 773 行的文案）。
- Android 11+ 需要 `MANAGE_EXTERNAL_STORAGE` 或用户把游戏放在应用可访问目录。
- 不要尝试用 SAF 直接喂给 Rust；siglus_rs 用 `std::fs`。

#### 6.6.2 `key.toml`

- siglus_rs 会在缺失/错误时自动尝试恢复 16 字节 key。
- 支持用户导入 `key.toml`，放在游戏根目录。
- 如果游戏目录只读：
  - 优先提示用户放到可写目录；
  - 或做应用私有副本（大游戏不现实）；
  - 或给上游加 key path 参数（二期）。

#### 6.6.3 存档

- 先测引擎默认写哪里：游戏目录 `savedata/` 还是应用目录。
- 如果写游戏目录且不可写，需要重定向/内部副本；不要默认假设可写。
- 原版 `.sav` 兼容不在 MVP 范围。

#### 6.6.4 字体/编码

- Siglus 原生文本一般是 UTF-8/CP932；汉化 mod 可能是 GBK。
- `key.toml` 的 `override_string_encryption` 只控制字符串加密，不是文本编码；不要混淆。
- 如果中文乱码，先确认用的是不是 `.chs`（纯中文）；`.chj` 是日文主文本 + 字幕 DLL。
- 字体：Siglus 的 `Gameexe` 会引用字体；Android 缺字体时需要回退/自定义。`game_launcher` 有 `game_add_font_file`，但 Siglus C ABI 是否有对应接口要确认；没有的话一期先依赖系统字体/游戏自带字体。

---

### 6.7 阶段 6：测试、CI、发布

#### 6.7.1 测试矩阵

| 用例 | 预期 |
|---|---|
| 标准 `Scene.pck` + `Gameexe.dat`（Summer Pockets） | 启动、画面、点击、存档、退出 |
| 带 key 的保护游戏 | 自动恢复/key.toml 生效 |
| `Data/Scene.pck` | 能识别（如果 detector 支持） |
| 无 `Scene.pck`（Anemoi 原目录） | 明确报错，不崩溃 |
| `scene.chs` 改名后 | 能启动；中文文本正确（若 mod 兼容） |
| `.chj` | 不承诺；会日文/可能卡住 |
| 转屏/切后台 | 不丢引擎，能恢复 Surface |
| messagebox | 覆盖存档/退出确认正常 |
| 视频/音频 | 能播放；不阻塞主循环 |
| 低端 Vulkan 设备 | 有明确失败提示或降级 |
| 现有引擎回归 | KRKR/ONS/Tyrano/Artemis/FVP 不受影响 |

#### 6.7.2 日志

```bash
adb logcat -s siglus_scene_vm siglus_assets AndroidRuntime
adb logcat | grep -iE "Scene.pck|Gameexe|bgm|unknown|panic"
```

常见错误：

- `Scene.pck not found`：文件名不对/目录不对。
- `Gameexe.decode.failed`：`Gameexe.dat` 不对/加密 key 不对。
- `BGM regist name not found`：`Gameexe` 与 script 不匹配（Anemoi 用原版 config 时出现）。
- `step` 返回错误：记录状态码和最后场景。

#### 6.7.3 CI

新增 `.github/workflows/build-libsiglus.yml`，参考 `build-librfvp.yml`：

1. checkout `xmoezzz/siglus_rs` 固定 commit；
2. 安装 Rust + NDK + cargo-ndk；
3. `cargo ndk -t arm64-v8a -p 28 build --release -p game_launcher`；
4. 改名 `libsiglus.so`；
5. 校验 `siglus_android_*` 符号；
6. 上传 artifact；
7. 记录 SHA-256。

YukiHub 的 Gradle 不负责编 Rust；和 `librfvp.so` 一样，把产物提交到 `jniLibs`。

#### 6.7.4 APK 体积

- `libsiglus.so` arm64 约 25MB；release APK 会增大。
- 只保留 arm64，不要带 x86_64。
- `strip --strip-unneeded` 可以减小，但不要删动态符号。
- 如果超过发布限制，考虑 split APK / 动态特性（二期）。

---

## 7. 文件改动清单（给接手 Agent 的 checklist）

### 新增

- [ ] `app/src/main/java/com/yuki/yukihub/siglus/SiglusActivity.java`
- [ ] `app/src/main/java/com/yuki/yukihub/siglus/NativeSiglus.java`
- [ ] `app/src/main/java/com/yuki/yukihub/siglus/SiglusLaunchPrefs.java`（可选）
- [ ] `app/src/main/java/com/yuki/yukihub/siglus/SiglusMessageBox.java`（可选）
- [ ] `app/src/main/cpp/siglus_bridge.c`（或复用上游 `siglus_jni.cpp`）
- [ ] `app/src/main/jniLibs/arm64-v8a/libsiglus.so`
- [ ] `app/src/main/jniLibs/arm64-v8a/libyukisiglus.so`
- [ ] `.github/workflows/build-libsiglus.yml`
- [ ] `SIGLUS_RS_PORT_HANDOFF.md`（本文档）

### 修改

- [ ] `app/src/main/java/com/yuki/yukihub/model/EngineType.java`
- [ ] `app/src/main/java/com/yuki/yukihub/scanner/EngineDetector.java`
- [ ] `app/src/main/java/com/yuki/yukihub/MainActivity.java`
- [ ] `app/src/main/java/com/yuki/yukihub/launcher/EmulatorLauncher.java`
- [ ] `app/src/main/java/com/yuki/yukihub/bigscreen/BigScreenLauncher.java`
- [ ] `app/src/main/AndroidManifest.xml`
- [ ] `app/src/main/assets/THIRD_PARTY_NOTICES.txt`
- [ ] `README.md` / `USER_GUIDE.md`（引擎列表加 Siglus）

---

## 8. 风险与未决问题

| 风险 | 影响 | 缓解 |
|---|---|---|
| siglus_rs 是 pre-release | API/行为变动 | 锁 commit；升级单独回归 |
| minSdk 28 vs YukiHub 26 | 低版本无法用 | API 28+ 才显示 SIGLUS；不整体升 minSdk |
| Vulkan/wgpu 兼容 | 老设备黑屏 | 设备测试；失败提示；必要时等上游 GL 后端 |
| 没有右键 API | Siglus 菜单操作受限 | 先用 ESC；必要时给上游加 mouse_button |
| 没有 IME | 名字输入不可用 | 二期加 EditText/InputConnection |
| messagebox 不接 | 存档/退出卡住 | 必须实现 |
| 存档路径 | 只读目录无法存档 | 先测；必要时重定向/副本 |
| key | 保护游戏无法启动 | 自动恢复/key.toml；提示用户 |
| 汉化 mod | `.chs`/`.chj` 不兼容 | 一期只支持标准 `Scene.pck`；文档说明 |
| 许可证 | MPL/GPL 合规 | 保留声明；修改文件按 MPL 发布 |
| APK 体积 | 发布包变大 | 只 arm64；strip；按需分发 |
| 解析器安全 | 恶意游戏目录 | 用上游成熟解析器；不要自己写不安全的解析 |

### 未决问题（需要用户确认）

1. Siglus 入口是否在 API 28 以下隐藏，还是整体升 minSdk？
2. MVP 是否只做标准 `Scene.pck`，汉化 mod 让用户自己改名？
3. 是否现在就要接 `game_fb_*`（RealLive/AVG32/UK2），还是只做 Siglus？
4. `key.toml` 由用户导入，还是 UI 里做“自动恢复”按钮？
5. 是否需要虚拟按键/虚拟鼠标，还是只做触摸 + 返回键？
6. 发布包是否接受 +25MB？

---

## 9. 验收标准

- [ ] `<仓库根目录>` 干净构建：`./gradlew assembleDebug` 成功。
- [ ] `libsiglus.so` 符号校验通过，来源/commit/SHA 记录完整。
- [ ] Summer Pockets 在 YukiHub 里：识别 → 启动 → 画面 → 点击推进 → 存档 → 退出。
- [ ] Anemoi 标准改名后能启动（若 mod 兼容）；失败有明确提示，不崩溃。
- [ ] 返回键、双击退出正常。
- [ ] 切后台/回前台 Surface 能恢复。
- [ ] messagebox（覆盖存档/退出确认）正常。
- [ ] 现有 KRKR/ONS/Tyrano/Artemis/FVP 回归通过。
- [ ] 许可证文件/说明完整。
- [ ] 文档更新：README/USER_GUIDE 引擎列表加 Siglus。

---

## 10. 交接检查清单（下一个 Agent 开始前）

- [ ] 只使用 `<仓库根目录>`，不要改 `<本地备份目录>`。
- [ ] 读本文档 + `FvpActivity.java` + `NativeRfvp.java` + `rfvp_bridge.c`。
- [ ] 确认 `D:\siglus_rs\src` 在 commit `739cd34`。
- [ ] 确认 `<仓库根目录>` 在 commit `5e77852` 且 clean。
- [ ] 建分支：`feature/siglus-rs`。
- [ ] 先做 spike（lib + JNI + Activity + 一个游戏），再动 `MainActivity`。
- [ ] 每次提交只做一件事；.so 提交时附 commit/命令/SHA。
- [ ] 不复制 Tyranor-Next（GPL-2.0-only）代码；siglus_rs 是 MPL-2.0。
- [ ] 不提交游戏数据/密钥/存档。
- [ ] 完成后按第 9 节验收。

---

## 附录 A：C ABI 参考

见 `D:\siglus_rs\src\crates\siglus_scene_vm\src\android_host.rs`。

关键点：

- `siglus_android_touch` 的坐标是 **SurfaceView 物理像素**，内部映射到游戏逻辑坐标。
- `siglus_android_step` 返回：
  - `0` = 继续
  - `>0` = 请求退出
  - `<0` = 调试/错误状态（上游 Java 会停循环）
- `siglus_android_set_surface` 用于 Surface 重建。
- `siglus_android_init_context` 必须在 `create` 前调用。

## 附录 B：参考源码位置

| 内容 | 路径 |
|---|---|
| 上游 Android JNI | `D:\siglus_rs\src\platform\android\app\src\main\cpp\siglus_jni.cpp` |
| 上游 Android Activity | `D:\siglus_rs\src\platform\android\app\src\main\java\com\chino\siglus\SiglusGameActivity.java` |
| 上游 Java native 包装 | `...\NativeSiglus.java` |
| 上游打包脚本 | `D:\siglus_rs\src\platform\scripts\package_android_apk.sh` |
| YukiHub FVP 宿主 | `<仓库根目录>\app\src\main\java\com\yuki\yukihub\fvp\FvpActivity.java` |
| YukiHub FVP JNI | `...\fvp\NativeRfvp.java` |
| YukiHub C 桥模板 | `<仓库根目录>\app\src\main\cpp\rfvp_bridge.c` |
| YukiHub 引擎枚举 | `<仓库根目录>\app\src\main\java\com\yuki\yukihub\model\EngineType.java` |
| YukiHub 识别器 | `...\scanner\EngineDetector.java` |
| YukiHub 启动分发 | `...\MainActivity.java`（`launchGameInternal`） |
| YukiHub Intent 构造 | `...\launcher\EmulatorLauncher.java` |

## 附录 C：测试游戏备注

### Summer Pockets REFLECTION BLUE

```
D:\Summer_Pockets_Reflection_Blue【双汉化组版本】
  Scene.pck        ← 日文原版
  Scene.gbk/chs    ← 汉化脚本（需要改名）
  Gameexe.dat      ← 日文配置
  Gameexe.gbk/chs  ← 汉化配置（需要改名）
  g00/ bgm/ koe/ mov/ wav/ gan/ dat/
```

已用上游 APK 验证：标准 `Scene.pck` + `Gameexe.dat` 可运行。

### Anemoi（AI 汉化）

```
D:\PC\anemoi
  scene.chs        ← 纯中文脚本（82,734,857 bytes）
  scene.chj        ← 中日对照（86,903,227 bytes，日文主文本 + 字幕 DLL）
  Gameexe.chs      ← 中文配置（16,159 bytes）
  Gameexe.dat      ← 原版配置（16,120 bytes）
```

siglus_rs 只认 `Scene.pck` + `Gameexe.dat`。测试用 `D:\siglus_rs\anemoi_fix`：

- `Scene.pck` = `scene.chs`
- `Gameexe.dat` = `Gameexe.chs`

`.chj` 不要作为验收用例：siglus_rs 会显示日文，并可能首句卡住。

### BGI 游戏

`D:\巧克甜恋` 是 **BGI/Ethornell**，`BURIKO ARC20`，不是 Siglus。不要用本文档的 siglus_rs 流程；BGI 需要 `ethornell-rs`。

---

**文档结束。**

---

## 11. 实施状态（2026-12-04 执行记录）

> 本节由接手 Agent 追加。上文是原始交接计划，本节记录**实际完成情况**。

### 11.1 结论

MVP 的代码部分已全部落地，`./gradlew assembleDebug` 在 `<仓库根目录>` **构建成功**
（APK 172MB，含 `libsiglus.so` + `libyukisiglus.so`，Manifest 已注册 `:siglus` 进程）。
**尚未做真机运行验证**（本机 `adb devices` 为空，无 Android 设备/模拟器）。

### 11.2 本机实际可用的工具链（与上文 6.1.1 的描述不同）

文中说「没有 NDK、建议 WSL / GitHub Actions」，实际盘点后发现：

| 工具 | 实际位置 | 备注 |
|---|---|---|
| Android NDK | `D:\Projects\Tools\android-sdk\ndk-bundle` | **r27c (27.2.12479018)**，clang/llvm-nm/llvm-readelf/llvm-strip 齐全 |
| Rust | `%USERPROFILE%\.cargo`，rustc 1.100.1 | 用 `stable-x86_64-pc-windows-gnu` 宿主工具链（本机 VS 18 只装了壳，没有 MSVC 编译器） |
| MinGW binutils | `%TEMP%\winlibs\x\mingw64\bin`（临时解压） | Windows-GNU 宿主编译 `getrandom` 需要 `as.exe`/`dlltool.exe`，rustup 自带的不完整 |

### 11.3 libsiglus.so 的实际构建（从源码，commit 739cd34）

在 `D:\siglus_rs\src`（HEAD = `739cd34d34ef00fec9d8f9fd20059d980686dfca`，工作区干净）执行：

```powershell
$env:PATH="$env:TEMP\winlibs\x\mingw64\bin;$env:USERPROFILE\.cargo\bin;$env:PATH"
$ndkbin='D:\Projects\Tools\android-sdk\ndk-bundle\toolchains\llvm\prebuilt\windows-x86_64\bin'
$env:PATH="$ndkbin;$env:PATH"
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$ndkbin\aarch64-linux-android28-clang.cmd"
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_AR="$ndkbin\llvm-ar.exe"
$env:CC_aarch64_linux_android="$ndkbin\aarch64-linux-android28-clang.cmd"
$env:CXX_aarch64_linux_android="$ndkbin\aarch64-linux-android28-clang++.cmd"
cd D:\siglus_rs\src
cargo +stable-x86_64-pc-windows-gnu build --release -p game_launcher --target aarch64-linux-android
# 产物：target/aarch64-linux-android/release/libgame_launcher.so
llvm-strip --strip-unneeded 后复制为 app/src/main/jniLibs/arm64-v8a/libsiglus.so
```

校验结果：

- `llvm-nm -D`：`siglus_android_*` 全部导出（init_context/create/set_native_messagebox_callback/
  submit_messagebox_result/step/resize/set_surface/touch/key_down/key_up/key_event/destroy/
  text_input/ime_preedit/ime_area/editbox_accepts_direct_text 均有）。
- `llvm-readelf -d`：`NEEDED` 仅 `liblog/libdl/libandroid/libOpenSLES/libm/libc`（无 glibc）。
- `libwmv_decoder.so` 不需要：WMV 解码已静态链入 `libsiglus.so`（导出 `wmv2_decoder_*`），
  因此**没有**随包提交；`libsiglus_scene_vm.so` 同理不需要（libsiglus.so 已静态包含）。

产物指纹：

| 文件 | 大小 | SHA-256 |
|---|---:|---|
| `libsiglus.so` | 25,032,800 | `04066f7ac31b9fb31d6a6afa32c2bc00bdcc6f33ecf5870d56bef75645d84bca` |
| `libyukisiglus.so` | 11,168 | `aa7e4e3af56364728ebfa605c423639ea86c17bc25947d3b9c9ae23054eb4473` |

### 11.4 libyukisiglus.so（JNI 桥）的构建

源码 `app/src/main/cpp/siglus_bridge.c`（C 实现，无 C++ 运行时，风格对齐 `rfvp_bridge.c`；
额外实现了 messagebox 回调 → `SiglusActivity.onNativeMessagebox`）。编译命令：

```powershell
$ndkbin='D:\Projects\Tools\android-sdk\ndk-bundle\toolchains\llvm\prebuilt\windows-x86_64\bin'
& "$ndkbin\clang.exe" --target=aarch64-linux-android28 -shared -fPIC -O2 `
    -o libyukisiglus.so app/src/main/cpp/siglus_bridge.c -llog -landroid -ldl -lm
& "$ndkbin\llvm-strip.exe" --strip-unneeded libyukisiglus.so
```

校验：`Java_com_yuki_yukihub_siglus_NativeSiglus_*` 11 个 native 方法与 Java 声明**逐一对应**；
`NEEDED` 仅系统库；`JNI_OnLoad` 缓存 `SiglusActivity.onNativeMessagebox`
（`(JJILjava/lang/String;Ljava/lang/String;)V`），回调丢失时自动提交兜底按钮值。

### 11.5 已落地的代码（对应第 7 节清单）

新增：

- `app/src/main/java/com/yuki/yukihub/siglus/SiglusActivity.java`（SurfaceView + Choreographer、
  启动遮罩、surface 重建、双击返回、messagebox、启动前 Scene.pck/API28 校验）
- `app/src/main/java/com/yuki/yukihub/siglus/NativeSiglus.java`
- `app/src/main/java/com/yuki/yukihub/siglus/SiglusMessageBox.java`
- `app/src/main/cpp/siglus_bridge.c`
- `app/src/main/jniLibs/arm64-v8a/libsiglus.so`
- `app/src/main/jniLibs/arm64-v8a/libyukisiglus.so`
- `.github/workflows/build-libsiglus.yml`（Rust + JNI 双方构建、符号校验、SHA-256 输出）

修改：

- `model/EngineType.java`：新增 `SIGLUS("Siglus")`
- `scanner/EngineDetector.java`：`hasSiglusScene`/`hasSiglusConfig`（两条探测路径都改），
  根目录 `Scene.pck` + `Gameexe.dat/ini` 同时命中且 API 28+ 时 96 分
- `launcher/EmulatorLauncher.java`：`buildInternalSiglusIntent`（`content://` 直接拒绝）
- `MainActivity.java`：引擎数组、`engineIndex`（后续索引已顺延）、默认包名、导入、
  `launchGameInternal`、`resolveLaunchType`、引擎筛选、启动目标
- `bigscreen/BigScreenLauncher.java`、`bigscreen/BigScreenActivity.java`：默认包名/启动/标签
- `ai/AiReviewPromptBuilder.java`：启动方式文案「内置 Siglus」
- `AndroidManifest.xml`：`SiglusActivity`（`:siglus` / singleInstance / sensorLandscape /
  configChanges 全套）
- `assets/THIRD_PARTY_NOTICES.txt`：siglus_rs MPL-2.0、commit、构建方式
- `README.md` / `README_EN.md` / `USER_GUIDE.md`：引擎列表与使用说明

### 11.6 构建与静态验证

```powershell
$env:JAVA_HOME='C:\Program Files\Microsoft\jdk-17.0.20.101-hotspot'
cd <仓库根目录>
.\gradlew.bat assembleDebug --no-daemon --offline   # BUILD SUCCESSFUL
```

- APK 内已确认存在 `lib/arm64-v8a/libsiglus.so`、`lib/arm64-v8a/libyukisiglus.so`。
- `aapt dump xmltree ... AndroidManifest.xml` 已确认 `SiglusActivity`、`android:process=":siglus"`。

### 11.7 未完成 / 真机验证清单（下一步）

1. **真机跑通**（本机无设备）：用 Summer Pockets（`D:\Summer_Pockets_Reflection_Blue【双汉化组版本】`）
   验证 识别 → 启动 → 画面 → 点击 → 存档 → 退出；Anemoi 改名版验证中文。
2. 验证 messagebox（覆盖存档 / 退出确认）。
3. 验证切后台/回前台 surface 重建不丢进度。
4. 二期项（本期未做）：虚拟按键/虚拟鼠标、IME 文本输入（`siglus_android_key_event`/
   `text_input`/`ime_preedit` 已在引擎侧可用，但宿主未接）、右键/ESC 之外的鼠标映射、
   `key.toml` 导入 UI、只读目录存档重定向、Siglus 单游戏设置页。
5. APK 体积：+25MB（arm64）；如需瘦身可做 split APK / 动态分发（二期）。

### 11.8 回归注意

`MainActivity.engineIndex` 的后续索引已整体 +1（WINLATOR 6→7 … UNKNOWN 11→12），
且引擎下拉数组在第 7 位插入 `SIGLUS`；两处必须保持顺序一致。以后再加引擎时同样要同步。

