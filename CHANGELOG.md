# Changelog

All notable changes to this project will be documented in this file.

## [0.6.0]

### Added
- 内置 **Ethornell / BGI 引擎**（基于 [ethornell-rs](https://github.com/xmoezzz/ethornell-rs)，MPL-2.0）：
  自动识别并启动 BGI 游戏（`BGI.gdb`/`BGI.hvl` + `*.arc` 资源包），支持画面/音频/触摸、
  单指左键、双指右键/滚轮、实体键盘（Windows VK 语义）、原生确认框与输入对话框、
  切后台恢复；存档写在应用私有目录，不污染游戏目录。仅 arm64。
- Ethornell 引擎启动前的目录校验与可读错误提示。
- 针对 BGI 1.678（如《巧克甜恋3》）补齐 native ABI 表：修复 `B0:C5` 字体枚举返回值
  被丢弃导致的 `Alloc(0)` 致命错误（"無効なサイズ[ 0 ]byte..."），以及 `0x81:0x6C`
  等 1.678 selector 的 UnknownDispatch。

### Changed
- 版本号 0.5.0 → 0.6.0。

## [0.5.0]

### Added
- 内置 **Siglus 引擎**（基于 [siglus_rs](https://github.com/xmoezzz/siglus_rs)，MPL-2.0）：
  自动识别并启动标准 `Scene.pck` + `Gameexe.dat/ini` 游戏，支持画面/音频/触摸/返回键、
  存档覆盖与退出确认的原生对话框、切后台恢复；要求 arm64 + Android 9（API 28）以上。
- Siglus 引擎首次启动前的目录校验与可读错误提示（Scene.pck 缺失 / .chs/.chj 改名指引）。

### Changed
- **项目更名为 YukiHub Plus**，安装包名改为 `com.yukihub.plus`（可与旧版 YukiHub 并存安装）；
  Java 包名与预编译 JNI 库保持 `com.yuki.yukihub`，不影响现有引擎。
- 版本号 0.4.5 → 0.5.0。

### Fixed
- 桌面图标切换在安装包名变更后失效（改为按 `getPackageName()` 拼组件名）。

## [0.3.5]

### Added
- PC engine support, compatible with Winlator-CN quick launch (requires Winlator-CN 1005 or newer)
- FVP engine compatibility
- Search in big-screen mode (at the top of the category bar)
- NextMoe stickers in the community chat
- Platform badge distinguishing phone / PC online presence

### Changed
- FVP engine: added a virtual mouse button (reusing the KRKR / Artemis solution)

### Fixed
- Scanned games now match against the metadata source selected in Settings, instead of always using VNDB
- Big-screen playtime is now reported to the server (fixes missing EXP and unfinished daily tasks)
- Settings panel: swiping could be misread as a tap and lock up the UI
- FVP video playback (requires manually converting videos to standard MP4: H.264 (AVC) video + AAC audio)
- Removed the Bangumi mirror source (frequently unavailable); existing users are migrated to the official Bangumi source

### Notes
- Network-related silent failures now emit logs, making issues easier to diagnose
- None of the above changes affect engine save-mirror logic

## [0.3]

### Added
- Big-screen mode
- Gal news on the home page
- NextMoe data source and NextMoe quick login
- DLsite / Steam store links in the web community game pages
- Forgot password / account recovery
- Playtime editing
- Offline 3D game exhibition and multiplayer online exhibition (cinema, music room, etc.)

### Changed
- Full UI redesign (visual language and color system)
- Login / register page interaction improvements
- In-app update source switched to GitCode

### Fixed
- Friend list showing "playing" for offline users
- Chat images being only half-cached
- Missing animation feedback for verification codes
- Coexisting build failing to scan and add files

## [0.1.0] - Initial public release

### Added
- Game management and editing
- Empty-directory game entries
- GameHub shortcut import with icons and search
- Sync support for games and play records
- Settings page disclaimer entry
- First-launch disclaimer gate with required consent
- Dark-themed card-style onboarding dialogs

### Notes
- The project is currently in an open-source release-ready state
- Some cloud or synchronization features depend on external services
