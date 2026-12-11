# Modifications in this fork

Base: YukiHub (GPL-3.0), upstream `xm486/YukiHub`.
Maintained by this repository's fork owner (see the GitHub repository metadata).

This fork adds an embedded **Ethornell / BURIKO General Interpreter (BGI)** runtime so
BGI titles can be launched from the YukiHub library, next to the existing engines.

## Android host

- `EthornellActivity`: `SurfaceView` + `Choreographer` host that drives the Rust engine
  through the `ethornell_android_*` C ABI in a dedicated process (`:ethornell`).
- Touch mapping (drag = left button, two-finger tap = right button, two-finger vertical
  drag = wheel), hardware key mapping to Windows VK codes.
- Append-only diagnostic log written next to the scan root (`yukihub_ethornell.log`),
  with timestamps, watchdog phase lines and a 5 s incremental mirror of the engine log.
- Signing/keystore material is never committed; see `keystore.properties.template`.

## Engine work (see the `ethornell-rs` fork)

- Android host-driven backend (surface, audio, input, frame pacing).
- Read-only resource policy with a private writable user overlay for saves/config.
- Directory-index based file probing so save-slot scans on FUSE storage stay fast.
- BGI 1.678 compatibility fixes (script function table slot, script index,
  cross-script function calls, dual-bitmap transitions with mismatched sizes).

## Scope

Only source code and assets required to build the application are published here.
Prebuilt native libraries, release artifacts, game data and device logs are excluded.
