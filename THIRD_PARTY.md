# Third-party components

Unbar's own code is licensed under the GNU General Public License v3.0
(GPL-3.0, see `LICENSE`). The components below are vendored into this repository
under their own licenses. The full license text for each one is kept
alongside its source — see the paths listed below.

## Soar — DNS-tunnel client library

- Location: `third_party/soar/`
- Source: https://github.com/getlantern/soar
- License: Apache License 2.0 (`third_party/soar/LICENSE`)

## hev-socks5-tunnel — TUN-to-SOCKS5 bridge

- Location: `android/app/src/main/cpp/hev-socks5-tunnel-src/`
- License: MIT, Copyright (c) 2022 hev
  (`android/app/src/main/cpp/hev-socks5-tunnel-src/LICENSE`)

### Bundled with hev-socks5-tunnel

- **hev-task-system** — MIT, Copyright (c) 2022 hev
  (`android/app/src/main/cpp/hev-socks5-tunnel-src/third-part/hev-task-system/LICENSE`)
- **lwIP** — BSD-style license, Copyright (c) 2001, 2002 Swedish Institute
  of Computer Science
  (`android/app/src/main/cpp/hev-socks5-tunnel-src/third-part/lwip/LICENSE`)
- **libyaml** — MIT, Copyright (c) 2022 hev
  (`android/app/src/main/cpp/hev-socks5-tunnel-src/third-part/yaml/LICENSE`)

## Bundled range data (Soar)

- Location: `third_party/soar/data/`
- License: MIT, Copyright (c) 2026 Kevin Haji
  (full notice in `third_party/soar/data/THIRD_PARTY.md`)

## Aether — optional Cloudflare WARP client (Android backend)

Aether is **not** vendored in this repository. It is fetched from its upstream
repository at a pinned revision by `scripts/build-aether-android.sh`, built as
`libaether.so` for the three Android ABIs and dropped into
`android/app/src/main/jniLibs/<abi>/` (git-ignored, never committed). The only
native code Unbar adds for it is the JNI shim in
`android/app/src/main/cpp/aether_jni.c`.

- Project: https://github.com/CluvexStudio/Aether
- Pinned revision: `ef06971101ba3d4b30f0bb317a2bba81c9b55ca2` (2026-11-19)
- License: **AGPL-3.0-only** (`LICENSE` in the Aether repository)
- Used by: the optional `AETHER` data-plane backend
  (`android/app/src/main/java/com/breakthebarriers/unbar/tunnel/AetherBackend.kt`)

**License obligation (a statement of the licences' terms, not legal advice).**
Aether is AGPL-3.0-only and Unbar is GPL-3.0. An APK that contains
`libaether.so` is a combined work of the two, and the AGPL-3.0 is the only
licence of the two that can be used for it: AGPL-3.0 is GPL-3.0 plus the
network-use clause of section 13, so a GPL-3.0-only grant cannot satisfy
section 13 for a program that is used over a network. Anyone distributing such
an APK therefore has to meet the AGPL-3.0 conditions, which include:

* offering the complete corresponding source of the combined work (Unbar +
  Aether at the pinned revision + the build scripts that build them),
* keeping every copyright and license notice,
* marking the changes made to Aether (here: only the JNI shim and the CLI
  arguments — Aether itself is not patched).

This repository satisfies the source-availability part for Unbar itself; the
Aether source is fetched by the build script at the pinned revision above, and
that exact revision must be named in any distribution. An APK that does **not**
contain Aether contains no AGPL-licensed code and stays under GPL-3.0 — which
is why the CI artifacts are named after the variant they contain
(`...-aether.apk` vs `...-dns-only.apk`). See `AETHER_INTEGRATION.md` for the
full checklist, and consult a qualified lawyer before publishing a combined
APK.

### Pulled in by Aether (linked into `libaether.so`)

- **quiche** — BSD-2-Clause (`quiche/LICENSE` in the Aether repository; the
  crate is vendored in-tree under `quiche/`)
- **BoringSSL** (through the `boring` crate) — ISC-style license / OpenSSL
  license (`third_party/boringssl/LICENSE` in the Aether repository)
- **Boringtun** (through the `boringtun` crate) — BSD-3-Clause
  (`third_party/boringssl/src/third_party/wireguard/LICENSE` in the Aether
  repository)
- **ring** — ISC-style / MIT / Apache-2.0 triple license
- **Rust standard library** — Apache-2.0 OR MIT

The upstream Aether project also publishes a generated
`THIRD-PARTY-NOTICES.txt` for the exact crate set it links
(`third-party-notices.py` in the Aether repository); it is the authoritative
list for a release build and should be shipped with the APK's notices.

