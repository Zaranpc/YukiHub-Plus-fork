# Fork notice

This repository is a fork of **YukiHub** (upstream: <https://github.com/xm486/YukiHub>),
licensed under the **GNU General Public License v3.0** (see `LICENSE`).

Changes in this fork (maintained by this repository's fork owner) are summarised in
`MODIFICATIONS.md`. The fork focuses on integrating a Rust reimplementation of the
Ethornell / BURIKO General Interpreter (BGI) engine so that BGI visual novels can run
inside YukiHub on Android, alongside the existing Siglus / FVP / Kirikiri runtimes.

## Upstream attribution

- Upstream project: YukiHub — <https://github.com/xm486/YukiHub>
- Upstream license: GPL-3.0
- All upstream copyright notices and licenses are retained.

## Third-party components

See `app/src/main/assets/THIRD_PARTY_NOTICES.txt` for the bundled component list,
and the `ethornell-rs` fork (MPL-2.0) used as the BGI engine runtime.

## Privacy

This repository contains source code only. It intentionally excludes:

- signing material (`*.jks`, `*.keystore`, `keystore.properties`, `local.properties`)
- prebuilt engine binaries (`app/src/main/jniLibs/**/*.so`)
- release artifacts (`dist/`), build output (`build/`, `.gradle/`)
- runtime logs, screenshots of user devices and game data
