# English summary (YukiHub Plus)

An Android visual-novel launcher built on top of **YukiHub** (GPL-3.0). This repository is
**YukiHub Plus** ([this repo](https://github.com/Zaranpc/YukiHub-Plus)), a community fork with an
embedded **Ethornell / BGI** runtime.

Upstream: [xm486/YukiHub](https://github.com/xm486/YukiHub)

## Android screenshots (Amairo Chocolata 3, BGI 1.678)

All screenshots were taken on a real Android device running the built-in BGI engine:

![Title screen](images/ac3-android-title.jpg)

*Title screen.*

![Data load screen](images/ac3-android-dataload.jpg)

*Data load: thumbnails, dates, dialogue summaries and save flags.*

![Omake gallery](images/ac3-android-omake.jpg)

*Omake: background/CG gallery grid, categories and paging.*

**Status: title → route selection → dialogue → save/load → gallery are all verified working on Android.**

## What this fork adds

- BGI host activity in a separate `:ethornell` process, driven by `SurfaceView` + `Choreographer`
  through the `ethornell_android_*` C ABI.
- Touch mapping (drag = left button, two-finger tap = right button, two-finger vertical drag = wheel)
  and hardware key mapping to Windows VK codes.
- Read-only game directory with a private writable user area for saves, configuration and logs.
- Append-only diagnostic log with timestamps, watchdog phases and a 5-second incremental mirror of
  the engine log.
- Optional import of the game folder's global `BGI.gdb` (CG gallery, read flags, settings) with a
  backup of the phone-side record.
- **Route-entry fix for Amairo Chocolata 3**: the interpreter zeroed reused frame memory holding the
  returned route name, so the game saw an empty filename and returned to the title. Frame reuse now
  matches the original engine, and BCS F7 labels plus the `0x40E` extension opcode parse correctly.
- **Android performance work (0.6.40)**: GPU quad batching, text-texture retention, bounded async
  UI image preload, static-frame skip with periodic refresh, faster save reads and bitmap memory
  reuse.

The corresponding engine changes live in
**[ethornell-rs-bgi](https://github.com/Zaranpc/ethornell-rs-bgi)**, a community fork of
[ethornell-rs](https://github.com/xmoezzz/ethornell-rs) (MPL-2.0). It is neither the original
ethornell-rs nor the official BURIKO engine.

## Known limitations

- EVB containers (`ev/mov/text/ui`) are not implemented.
- Video playback supports MPEG only.
- Missing fonts fall back to substitutes.

## Thanks

- Upstream **YukiHub** and its author/contributors, plus the projects credited in the upstream
  README (krkr2, Tyranor, Beacon, LunaBox, Playnite, OnscripterYuri, ppsspp, MoeTranslate,
  winlator-cn, Tyranor-Next, rfvp).
- Added by this fork: the author of [ethornell-rs](https://github.com/xmoezzz/ethornell-rs) for the
  Rust BGI reimplementation and host framework, and **BURIKO** for designing the original
  Ethornell/BGI engine. These acknowledgements are new in this fork and do not imply that the
  upstream authors endorse it.

## License and privacy

GPL-3.0, inherited from upstream. Engine runtimes keep their own licenses (MPL-2.0 etc.), see
`app/src/main/assets/THIRD_PARTY_NOTICES.txt`. The repository contains source and required assets
only — no signing material, prebuilt native libraries, build output, device logs or game data.
