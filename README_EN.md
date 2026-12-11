# English summary (YukiHub Plus)

An Android visual-novel launcher built on top of **YukiHub** (GPL-3.0), shipping several
built-in engine runtimes. This repository is **YukiHub Plus** ([this repo](https://github.com/Zaranpc/YukiHub-Plus)) and is a community fork, **not** the official YukiHub repository.

Upstream: [xm486/YukiHub](https://github.com/xm486/YukiHub)

## Built-in engines and their sources

Carried over from upstream YukiHub:

| Engine | Runtime | Source |
|---|---|---|
| Siglus | `libsiglus.so` | [siglus_rs](https://github.com/xmoezzz/siglus_rs) |
| Ethornell / BGI | `libethornell_mobile.so` | [ethornell-rs](https://github.com/xmoezzz/ethornell-rs) |
| FVP | rfvp runtime | [rfvp](https://github.com/xmoezzz/rfvp) |
| Kirikiri / Artemis / PC / Auto | built-in | see upstream notices |

The JNI bridges (`*_bridge.c`) are YukiHub's own code under GPL-3.0.

## What this fork adds

Work is focused on the **BGI (Ethornell)** path, in order to make the
*Amairo Chocolata* series — especially *Amairo Chocolata 3* (BGI 1.678) — playable on Android:

- Dedicated BGI host activity in a separate `:ethornell` process, driving the Rust engine
  through the `ethornell_android_*` C ABI with `SurfaceView` + `Choreographer`.
- Touch mapping (drag = left button, two-finger tap = right button, two-finger vertical drag
  = wheel) and hardware key mapping to Windows VK codes.
- Read-only game directory with a private writable user area for saves, configuration and logs.
- Append-only diagnostic log with timestamps, watchdog phase lines and a 5-second incremental
  mirror of the engine log, so problems can be diagnosed without adb.

The corresponding engine fixes live in the separate fork
**[ethornell-rs-bgi](https://github.com/Zaranpc/ethornell-rs-bgi)**, the BGI engine branch **developed and maintained by this fork's maintainer** on top of
[ethornell-rs](https://github.com/xmoezzz/ethornell-rs) (MPL-2.0). It is neither the original
ethornell-rs nor the official BURIKO engine. Fixes include the BGI 1.678 script function table
slot, script index derivation, cross-script `resolve`/`call`, and tolerant dual-bitmap
transitions.

## Thanks

- Upstream **YukiHub** and its author/contributors, plus the projects credited in the upstream
  README (krkr2, Tyranor, Beacon, LunaBox, Playnite, OnscripterYuri, ppsspp, MoeTranslate,
  winlator-cn, Tyranor-Next, rfvp).
- Added by this fork: the author of [ethornell-rs](https://github.com/xmoezzz/ethornell-rs) for
  the Rust BGI reimplementation and host framework, and **BURIKO** for designing the original
  Ethornell/BGI engine. These acknowledgements are new in this fork and do not imply that the
  upstream authors endorse it.

## License and privacy

GPL-3.0, inherited from upstream. Engine runtimes keep their own licenses (MPL-2.0 etc.), see
`app/src/main/assets/THIRD_PARTY_NOTICES.txt`. The repository contains source and required
assets only — no signing material, prebuilt native libraries, build output, device logs or
game data.
