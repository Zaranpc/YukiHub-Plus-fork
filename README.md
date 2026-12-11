# YukiHub Plus

Android 上的视觉小说启动器，基于 **YukiHub** 构建，内置多种引擎运行时，可直接从本地目录添加游戏并启动。

> 本仓库是 YukiHub 的社区分支，**不是** YukiHub 官方仓库。
> 上游项目：[xm486/YukiHub](https://github.com/xm486/YukiHub) · 许可证：GPL-3.0

## 支持的内置引擎与来源

这些引擎都是**上游 YukiHub 已集成**的能力，本分支沿用：

| 引擎 | 说明 | 运行库 | 来源 |
|---|---|---|---|
| Siglus | `Scene.pck` + `Gameexe.dat/ini` | `libsiglus.so` | [siglus_rs](https://github.com/xmoezzz/siglus_rs) |
| Ethornell / BGI | `BGI.gdb` / `BGI.hvl` + `*.arc` | `libethornell_mobile.so` | [ethornell-rs](https://github.com/xmoezzz/ethornell-rs) |
| FVP | FVP 引擎游戏 | `librfvp` 系列 | [rfvp](https://github.com/xmoezzz/rfvp) |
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

改动的原因是 **《巧可甜恋3》（BGI 1.678）在 Android 上一直无法通过标题后的分支进入剧本**：
函数表注册、脚本索引、跨脚本函数调用与 4:3/16:9 双位图转场都需要针对性修复。
修复内容放在独立的引擎分支仓库中（见下），本仓库只包含宿主与应用侧代码。

### 2. 配套的 BGI 引擎修复分支

本分支使用的 BGI 引擎是 **[ethornell-rs](https://github.com/xmoezzz/ethornell-rs) 的社区分支**，
不是原版 ethornell-rs，也不是 BURIKO 官方引擎。

- 分支仓库：本账号下的 **ethornell-rs-bgi**（见 GitHub fork 网络）
- 主要修复：Android 宿主、存储策略与目录索引、BGI 1.678 的函数表 slot（1832）、
  脚本索引来源、跨脚本 `resolve`/`call`、不同尺寸位图的转场兼容等；
- 该分支仍按上游 **MPL-2.0** 发布，修改文件保持 MPL-2.0。

## 构建

1. 从上面的引擎分支构建 `libethornell_mobile.so`（Siglus 运行时同理来自 `siglus_rs`）；
2. 用 NDK 编译 `app/src/main/cpp/*_bridge.c` 得到对应的 JNI 桥 `.so`；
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
  Rust 重实现、C ABI 与桌面/移动端宿主框架；
- 感谢 **BURIKO（Ethornell / BGI 原厂）** 设计了这套脚本与图形体系，本分支的兼容性工作
  全部建立在其公开行为之上；
- 感谢所有提供日志、复现步骤与测试反馈的玩家。

## 许可证

本项目沿用上游 **GPL-3.0**。内置引擎运行库分别遵循其上游许可证（MPL-2.0 等），
详见 `app/src/main/assets/THIRD_PARTY_NOTICES.txt` 与各引擎分支仓库。

## 隐私说明

仓库只包含源码与必要资源：不包含签名文件（`*.jks` / `keystore.properties`）、
预编译 `.so`、构建产物、设备日志或游戏数据。
