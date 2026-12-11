# English summary (YukiHub Plus — BGI engine fork)

This repository is a fork of [YukiHub](https://github.com/xm486/YukiHub) (GPL-3.0).
It adds an embedded **Ethornell / BURIKO General Interpreter (BGI)** runtime so BGI
visual novels can be launched from YukiHub on Android.

What this fork adds:

- BGI host activity (`com.yuki.yukihub.ethornell`, dedicated `:ethornell` process),
  driven by `SurfaceView` + `Choreographer` through the `ethornell_android_*` C ABI.
- Touch/key mapping (drag = left button, two-finger tap = right button, two-finger
  vertical drag = wheel, hardware keys mapped to Windows VK codes).
- Append-only diagnostic log at the scan root with timestamps, a watchdog phase and a
  5-second incremental mirror of the engine log.
- Read-only game directory with a private writable user area for saves/config/logs.
- Engine-side fixes in the `ethornell-rs` fork: Android storage policy, save-directory
  indexing, BGI 1.678 script function table/index/cross-script calls, and tolerant
  dual-bitmap transitions.

Build: build `libethornell_mobile.so` from the ethornell-rs fork and the JNI bridge
`app/src/main/cpp/ethornell_bridge.c`, place both under
`app/src/main/jniLibs/arm64-v8a/`, then run `./gradlew assembleDebug`.
See `BUILD_ENGINES.md` for details.

License: GPL-3.0 (inherited from upstream). The bundled BGI engine is from the
[ethornell-rs](https://github.com/xmoezzz/ethornell-rs) fork, MPL-2.0.

The repository contains source and required assets only: no signing material,
prebuilt native libraries, build output, device logs or game data.
