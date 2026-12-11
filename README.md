# YukiHub Plus（BGI 引擎集成分支）

本仓库是 [YukiHub](https://github.com/xm486/YukiHub)（GPL-3.0）的一个分支，专注于把
**Ethornell / BURIKO General Interpreter（BGI）** 引擎集成进 YukiHub，让 BGI 视觉小说
也能在 Android 上通过 YukiHub 的库界面启动。

> 上游项目：<https://github.com/xm486/YukiHub>
> 上游许可证：GNU General Public License v3.0（见 `LICENSE`）
> 本分支维护者：GitHub `Zaranpc`

## 本分支新增的内容

- **BGI 引擎宿主**：`com.yuki.yukihub.ethornell` 包，独立的 `:ethornell` 进程，
  `SurfaceView` + `Choreographer` 驱动 Rust 引擎（`ethornell_android_*` C ABI）。
- **触屏/按键映射**：拖动=左键、双指轻点=右键（游戏菜单）、双指上下滑动=滚轮，
  实体键盘/手柄按 Windows VK 语义转发。
- **诊断日志**：在扫描根目录追加写入 `yukihub_ethornell.log`（带时间戳、看门狗阶段、
  每 5 秒增量镜像引擎内部日志），无需 adb 即可定位问题。
- **存档隔离**：游戏目录只读，存档/配置/日志写入应用私有目录的用户区。
- **引擎适配**（源码位于 ethornell-rs 分支）：Android 存储策略、存档目录索引加速、
  BGI 1.678 的脚本函数表/脚本索引/跨脚本调用、双位图尺寸不一致兼容等。

## 目录结构

```
app/src/main/java/com/yuki/yukihub/ethornell/    BGI 引擎宿主 Activity / JNI 封装 / 日志
app/src/main/cpp/ethornell_bridge.c              JNI 桥（libyukiethornell.so）
app/src/main/assets/                             运行时资源（字体、脚本钩子、第三方声明）
app/src/debug/AndroidManifest.xml                仅 debug 包：允许 adb 直接启动宿主做测试
BUILD_ENGINES.md                                 原生引擎库的构建说明
MODIFICATIONS.md                                 本分支的改动清单
FORK_NOTICE.md                                   分支与上游归属说明
```

## 构建

1. 从 ethornell-rs 分支构建 `libethornell_mobile.so`；
2. 用 NDK 编译 `app/src/main/cpp/ethornell_bridge.c` 得到 `libyukiethornell.so`；
3. 把两个 `.so` 放进 `app/src/main/jniLibs/arm64-v8a/`（仓库不包含预编译库）；
4. `./gradlew assembleDebug`。

详细命令见 `BUILD_ENGINES.md`。

## 许可证与第三方

- 本项目沿用上游 **GPL-3.0**；
- 内置 BGI 引擎来自 [ethornell-rs](https://github.com/xmoezzz/ethornell-rs)（MPL-2.0）的分支；
- 第三方组件清单见 `app/src/main/assets/THIRD_PARTY_NOTICES.txt`。

## 隐私说明

仓库只包含源码与必要资源，不包含签名文件（`*.jks` / `keystore.properties`）、
预编译 `.so`、构建产物、设备日志或游戏数据。
