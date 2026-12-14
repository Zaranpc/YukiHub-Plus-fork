# YukiHub Plus

Android 上的视觉小说启动器，本项目即 **YukiHub Plus**
（[本仓库](https://github.com/Zaranpc/YukiHub-Plus)），内置多种引擎运行时，可直接从本地目录添加游戏并启动。

> 本仓库是 YukiHub 的社区分支，**不是** YukiHub 官方仓库。
> 上游项目：[xm486/YukiHub](https://github.com/xm486/YukiHub) · 许可证：GPL-3.0

## 实机截图（Android · 《巧可甜恋3》）

以下截图全部来自 Android 真机，使用本分支内置的 BGI 引擎运行《巧可甜恋3》
（Amairo Chocolata 3，BGI 1.678）：

![《巧可甜恋3》标题画面](images/ac3-android-title.jpg)

*标题画面：菜单、背景、随机立绘均正常显示。*

![数据读取（存读档）界面](images/ac3-android-dataload.jpg)

*数据读取界面：存档缩略图、日期、对白摘要、自动存档/数据锁定状态均正常读取。*

![おまけ（CG/背景鉴赏）](images/ac3-android-omake.jpg)

*おまけ鉴赏：背景/CG 缩略图网格、分类切换、分页与滚动均正常。*

**当前状态：标题 → 路线选择 → 剧情对白 → 存读档 → おまけ鉴赏，整条链路已在 Android 真机验证通过。**

## 支持的内置引擎与来源

这些引擎都是**上游 YukiHub 已集成**的能力，本分支沿用：

| 引擎 | 说明 | 运行库 | 来源 |
|---|---|---|---|
| Siglus | `Scene.pck` + `Gameexe.dat/ini` | `libsiglus.so` | [siglus_rs](https://github.com/xmoezzz/siglus_rs) |
| Ethornell / BGI | `BGI.gdb` / `BGI.hvl` + `*.arc` | `libethornell_mobile.so` | [ethornell-rs](https://github.com/xmoezzz/ethornell-rs) |
| FVP | FVP 引擎游戏 | rfvp 运行时 | [rfvp](https://github.com/xmoezzz/rfvp) |
| Kirikiri | Kirikiri 类游戏 | 内置 KRKR 运行时 | 见上游 `THIRD_PARTY_NOTICES.txt` |
| Artemis / PC / Auto | Artemis 引擎、Winlator 快捷启动、自动识别 | — | 上游 YukiHub |

引擎与应用的 JNI 桥（`siglus_bridge.c`、`ethornell_bridge.c` 等）是 YukiHub 自己的代码，按 GPL-3.0 发布。

## 本分支新增的内容

本分支在上游基础上做的是 **BGI（Ethornell）方向的补强**，其他引擎保持上游行为。

### 1. BGI 宿主与应用侧适配

- 新增 BGI 宿主 Activity（独立 `:ethornell` 进程），由 `SurfaceView` + `Choreographer`
  通过 `ethornell_android_*` C ABI 驱动 Rust 引擎；
- 触屏映射：拖动 = 左键，双指轻点 = 右键（菜单），双指上下滑动 = 滚轮；实体键盘/手柄
  按 Windows VK 语义转发；
- 游戏目录只读，存档/配置/日志写入应用私有目录，不污染游戏目录；
- 追加式诊断日志 `yukihub_ethornell.log`（时间戳、看门狗阶段、每 5 秒镜像引擎日志），
  无需 adb 即可排查问题；
- 可选的全局存档（`BGI.gdb`）导入：首次启动时询问是否导入游戏目录中的全局记录
  （CG 鉴赏、已读记录、设置），导入前自动备份手机侧原记录，不合并、不改动普通存档槽。

### 2. 剧情入口修复（已完成）

《巧可甜恋3》此前会在“标题 → 选择路线 → 进入剧本”这一步淡出并返回标题。
根因已定位并修复：

- 解释器复用栈内存时把调用方返回的路线名清空，游戏读到空文件名后放弃进入剧本；
- BCS 剧本的 F7 标签表与 BGI 1.678 扩展指令（`0x40E`）解析不完整。

修复后，路线选择、剧情对白、存读档与鉴赏界面均可正常使用。
详细修复说明与验证过程见引擎分支仓库
**[ethornell-rs-bgi](https://github.com/Zaranpc/ethornell-rs-bgi)**。

### 3. Android 性能优化（0.6.40）

| 优化 | 说明 |
|---|---|
| GPU 合批 | 合并相邻同状态绘制指令，减少管线与裁剪状态切换 |
| 文字纹理复用 | 近期用过的文字纹理保留复用，不再逐帧重建 |
| 异步预解码 | 独立线程提前解码相邻编号的界面图片（有界队列与内存上限） |
| 静态画面 | 画面无变化时跳过重复 GPU 提交，保留周期刷新与丢失重试 |
| 存档读取 | 复用目录索引，配置槽先读 64 字节头，避免整文件读取 |
| 位图内存 | 同尺寸位图复用既有分配，减少整块复制与清零 |

缓存均有上限（UI 图片 48 MB、预加载 24 MB、文字纹理 8 MB），不会无限增长。

## 当前已知限制

- `ev/mov/text/ui` 使用 EVB 新容器，暂未实现，EVB 内资源不可见；
- 影片仅支持 MPEG，SWF/WMV/BMV/MP4 等格式未实现；
- `StringsDB` 等少量查询会返回不存在（原版同样如此，不影响标题与菜单）；
- 部分字体未安装时会回退到替代字体。

## 版本与发行

- 当前测试版本：**0.6.40**（Android，arm64-v8a，最低 Android 8.0）；
- 本仓库只包含源码，不包含预编译 `.so`、签名文件或游戏数据；
- 发行版 APK 使用独立签名密钥构建，签名材料不会进入仓库。

## 日志与问题反馈

### 日志位置

- 日志文件名固定为 `yukihub_ethornell.log`，**位置跟随你在设置里配置的“扫描根目录”**：
  取包含该游戏路径的最长扫描根（例如扫描根设为 `/storage/emulated/0/Galgame` 时，
  日志就是 `/storage/emulated/0/Galgame/yukihub_ethornell.log`；扫描根设到具体游戏目录时，
  日志就落在该目录里）；
- 如果扫描根不可写，退回公共下载目录 `/storage/emulated/0/Download/yukihub_ethornell.log`；
- 启动游戏后即可写日志，**不需要 root 或 adb**。

| 前缀 | 含义 |
|---|---|
| `[INFO]` / `[ERROR]` | 宿主事件（引擎创建、标题、错误） |
| `[DIAG]` | 引擎转发的诊断文本 |
| `[WATCH]` | 每 5 秒一条：当前阶段、最后原生调用、帧数 |
| `[PERF]` | 单帧超过 500ms 时记录耗时 |
| `[ENGINE]` | 引擎内部 tracing 的增量镜像（脚本/图形/音频细节） |
| `[CRASH]` | 上次会话的 Java/原生崩溃记录（若有） |

### 反馈问题时请附上

1. 复现步骤；
2. 上述日志文件；
3. 设备型号与 Android 版本；
4. 游戏名与引擎版本（标题窗口或 `BGI.gdb` 中的 `1.xxx`）；
5. 可选：`adb logcat -s EthornellActivity` 的输出。

> 复现后请等待 5～10 秒再取日志，让引擎内部日志完成镜像写入。

## 构建

1. 从引擎分支构建 `libethornell_mobile.so`（Siglus 运行时同理来自 `siglus_rs`）；
2. 用 NDK 编译 `app/src/main/cpp/*_bridge.c` 得到对应 JNI 桥 `.so`；
3. 把运行库放进 `app/src/main/jniLibs/arm64-v8a/`（仓库不包含预编译库）；
4. `./gradlew assembleDebug`。

详细说明见 `BUILD_ENGINES.md`。

## 致谢

### 上游 YukiHub 已有的致谢

感谢 **YukiHub** 及其作者与 Contributors：没有上游的启动器、引擎抽象、翻译与存档体系，
本分支无从谈起。也感谢上游 README 中列出的参考项目（krkr2、Tyranor、Beacon、LunaBox、
Playnite、OnscripterYuri、ppsspp、MoeTranslate、winlator-cn、Tyranor-Next、rfvp 等）。

### 本分支因新增 BGI 支持而补充的致谢

以下感谢是**本分支新增的**，上游 README 中并未包含，也不代表原作者参与或认可本分支：

- 感谢 **[ethornell-rs](https://github.com/xmoezzz/ethornell-rs)** 的作者，提供了 BGI 引擎的
  Rust 重实现、C ABI 与宿主框架；
- 感谢 **BURIKO（Ethornell / BGI 原厂）** 设计了这套脚本与图形体系；
- 感谢所有提供日志、复现步骤与测试反馈的玩家。

## 许可证

本项目沿用上游 **GPL-3.0**。内置引擎运行库分别遵循其上游许可证（MPL-2.0 等），
详见 `app/src/main/assets/THIRD_PARTY_NOTICES.txt` 与各引擎分支仓库。

## 隐私说明

仓库只包含源码与必要资源：不包含签名文件（`*.jks` / `keystore.properties`）、
预编译 `.so`、构建产物、设备日志或游戏数据。
