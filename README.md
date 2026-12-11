# YukiHub Plus

Android 上的视觉小说启动器，本项目即 **YukiHub Plus**
（[本仓库](https://github.com/Zaranpc/YukiHub-Plus)），内置多种引擎运行时，可直接从本地目录添加游戏并启动。

> 本仓库是 YukiHub 的社区分支，**不是** YukiHub 官方仓库。
> 上游项目：[xm486/YukiHub](https://github.com/xm486/YukiHub) · 许可证：GPL-3.0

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

本分支在上游基础上做的是 **BGI（Ethornell）方向的补强**，其他引擎保持上游行为：

### 1. BGI 引擎集成，目标是完整支持《巧可甜恋》系列

- 新增 BGI 宿主 Activity（独立 `:ethornell` 进程），由 `SurfaceView` + `Choreographer`
  通过 `ethornell_android_*` C ABI 驱动 Rust 引擎；
- 触屏映射：拖动 = 左键，双指轻点 = 右键（菜单），双指上下滑动 = 滚轮；实体键盘/手柄
  按 Windows VK 语义转发；
- 游戏目录只读，存档/配置/日志写入应用私有目录，不污染游戏目录；
- 追加式诊断日志 `yukihub_ethornell.log`（时间戳、看门狗阶段、每 5 秒镜像引擎日志），
  无需 adb 即可排查问题。

改动的原因是 **《巧可甜恋3》（BGI 1.678）在 Android 上无法完成“标题 → 选择分支 → 进入剧本”**：
函数表注册、脚本索引、跨脚本函数调用与 4:3/16:9 双位图转场都需要针对性修复。
修复内容放在配套的引擎分支仓库中，本仓库只包含宿主与应用侧代码。

### 2. 配套的 BGI 引擎修复分支（由本维护者开发并维护）

本分支使用的 BGI 引擎，是 **本维护者（YukiHub Plus 的作者）在
[ethornell-rs](https://github.com/xmoezzz/ethornell-rs) 基础上开发并维护的分支**：
**[ethornell-rs-bgi](https://github.com/Zaranpc/ethornell-rs-bgi)**。

- 它是社区分支，**不是原版 ethornell-rs，也不是 BURIKO 官方引擎**；
- 上游作者与 BURIKO 的版权/署名均保留，修改文件按上游 **MPL-2.0** 发布；
- 本仓库的所有 BGI 兼容性改动都落在这个分支，未改动原版上游仓库。

主要修复：Android 宿主、存储策略与目录索引、BGI 1.678 的函数表 slot（1832）、
脚本索引来源、跨脚本 `resolve`/`call`、不同尺寸位图的转场兼容等。

## 当前已知问题

- **《巧可甜恋3》选择分支后返回标题**：函数库注册与剧本名解析已正常，但剧本 BCS 尚未被执行，
  游戏等待约 5 秒后主动回到标题。详细日志证据与原因分析见引擎分支仓库的 README「当前已知问题」；
- `ev/mov/text/ui` 使用 EVB 新容器，尚未实现；
- 影片仅支持 MPEG，SWF/WMV/BMV/MP4 未实现。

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

1. 复现步骤（例如：标题 → 选择分支 → 回到标题）；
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
