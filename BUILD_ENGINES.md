# Build notes (native engines)

This source tree does **not** ship prebuilt native libraries. `app/src/main/jniLibs/`
is excluded from the repository because it contains several hundred megabytes of
`.so` files produced by separate engine projects.

## Components

| Library | Source | Notes |
|---|---|---|
| `libethornell_mobile.so` | `ethornell-rs` fork (MPL-2.0), crate `ethornell-mobile` | Rust cdylib, build with `cargo build --release -p ethornell-mobile --target aarch64-linux-android` |
| `libyukiethornell.so` | `app/src/main/cpp/ethornell_bridge.c` | JNI shim, built with the NDK clang |
| Siglus / FVP / Kirikiri libraries | separate modules of this project | see the corresponding `jniLibs` build steps in the upstream project |

## Building the BGI bridge

```sh
$NDK/toolchains/llvm/prebuilt/<host>/bin/clang \
  --target=aarch64-linux-android26 -shared -fPIC -O2 \
  -o app/src/main/jniLibs/arm64-v8a/libyukiethornell.so \
  app/src/main/cpp/ethornell_bridge.c -llog -landroid -ldl -lm
$NDK/toolchains/llvm/prebuilt/<host>/bin/llvm-strip --strip-unneeded \
  app/src/main/jniLibs/arm64-v8a/libyukiethornell.so
```

The Rust engine archive is copied to `app/src/main/jniLibs/arm64-v8a/libethornell_mobile.so`
after building it from the engine fork.

## Building the app

```sh
./gradlew assembleDebug
```

Release builds read signing material from `keystore.properties` (see
`keystore.properties.template`). That file is git-ignored; never commit it.
