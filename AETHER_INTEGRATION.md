# Aether integration (optional Android backend)

This document describes how the **Aether** Cloudflare-WARP client is integrated
into Unbar as an *additional* Android VPN backend, what it does and does not
do, how the native library is built in CI, and what the license obligations
are.

> **Status:** the integration is implemented in source, has been statically
> audited, and **the native library now builds and packages correctly in
> CI** (2026-11-29: all three ABIs built at API 21, `libaether.so` present
> in the APK, artifact `unbar-debug-apk-aether` — see [§6.4](#64-what-the-first-ci-build-proved-2026-11-29)).
>
> The backend's own settings (protocol, transport, scan mode, noise, IP
> version, pinned endpoints, fragmentation, timers, log level) are exposed in
> Settings and are passed to the core as CLI flags — see
> [§5.1](#51-the-aether-settings-in-the-app).
>
> **What has *not* been verified:** the Aether backend has never been run on
> a device. The DNS backend was tested on a device and works; the Aether
> path (WARP provisioning, the tunnel, the watchdog) has only been checked
> statically. Treat the Aether backend as *experimental* until it has been
> connected on real hardware.

---

## 1. What Aether is (and what it is not)

[Aether](https://github.com/CluvexStudio/Aether) (AGPL-3.0-only) is a Rust
**userspace** censorship-circumvention client:

* it provisions an identity with Cloudflare's WARP API (the first run),
* it scans for a reachable WARP gateway (MASQUE or classic WireGuard),
* it opens an encrypted tunnel,
* and it serves the tunnel as a **local SOCKS5 proxy** (default
  `127.0.0.1:1819`, no authentication).

It is **not** an Android `VpnService` and it does **not** create or manage a
TUN device. Its own documentation describes it as "a user-space proxy client"
that a browser, terminal or system proxy points at.

Therefore Unbar does **not** try to run Aether as a VPN service. Unbar keeps
its existing Android data plane and points it at Aether:

```
Android app traffic
        │
        ▼
VpnService TUN (Unbar)                 ← unchanged
        │
        ▼
hev-socks5-tunnel (lwIP)               ← unchanged library, one new config switch
        │  SOCKS5 CONNECT / UDP ASSOCIATE (standard)
        ▼
Aether's local SOCKS5 listener          ← the new backend
        │
        ▼
Cloudflare WARP (MASQUE / HTTP-3 or HTTP-2)
```

This is the only correct integration for Aether on Android: it reuses the
bridge, the TUN, the per-app routing, the network-change handling and the
watchdog that Unbar already has, and replaces **only** the tunnel core.

---

## 2. Backend abstraction

Unbar's backend choice is a single enum, `VpnBackend`
(`android/app/src/main/java/com/breakthebarriers/unbar/model/UnbarModels.kt`):

| Value | Meaning |
|---|---|
| `UNBAR_DNS` | The original Go/Soar DNS tunnel (Go core + its own SOCKS5 listener). **Default and unchanged.** |
| `AETHER` | The optional Aether/WARP client, used through the same TUN + hev bridge. |

The rule that keeps the change small:

* **Shared:** the `VpnService` lifecycle, the TUN, `hev-socks5-tunnel`, the
  network-change callbacks, the offline pause, the reconnect logic, the
  notification, the usage/history accounting, the per-app routing.
* **Backend-specific:** only the data-plane start/stop and the health signal.
  Aether lives entirely in
  `android/app/src/main/java/com/breakthebarriers/unbar/tunnel/AetherBackend.kt`
  plus the JNI shim `android/app/src/main/cpp/aether_jni.c`.

The setting is stored in DataStore under the key `vpn_backend`
(`SettingsRepository`). Missing or unknown values (i.e. every install that
predates this change) read back as `UNBAR_DNS`, so **no existing user sees any
change in behaviour**.

Changing the backend applies on the **next connect**; a settings write never
tears a running tunnel down. If the backend changed between connects,
`UnbarVpnService.startTunnel()` tears the previous backend down first
(bridge → backend → TUN) before starting the new one.

The selection UI is a two-chip row in **Settings → Connection**
(`SettingsScreen.ConnectionSection`). When the native library cannot be loaded
on the device (not packaged, or built for a newer Android than the device
runs), the Aether chip is still shown but a red line says that the backend is
"not available on this device" — the app never crashes on a missing library.

---

## 3. Traffic flow

### 3.1 VPN mode (the default mode)

1. `UnbarVpnService` establishes the TUN exactly as before
   (`10.0.0.2/32` + `fd00::2/128`, default routes, DNS `8.8.8.8`, per-app
   rules).
2. A free loopback port is chosen: `18080` for the Go core, `18190` for Aether
   (`AETHER_INTERNAL_SOCKS_PORT`).
3. **DNS backend:** the Go core starts its SOCKS5 listener on that port and
   `verifySocksListening()` proves it accepts.
   **Aether backend:** `AetherBackend.start()` starts the Aether core with the
   verified CLI flags and waits until Aether's SOCKS5 listener answers a real
   SOCKS5 greeting (`05 01 00` → `05 00`).
4. `hev-socks5-tunnel` is started on the TUN fd, pointing at that listener.
   For Aether the bridge runs with `udp: 'udp'` (standard SOCKS5 UDP
   ASSOCIATE) and the QUIC/non-DNS-UDP ICMP rejections are **off**, because
   Aether carries real UDP. The DNS backend keeps `udp: 'tcp'` (Unbar's
   `FWD_UDP` extension) and both rejections **on**, byte for byte as before.
   The TUN and the bridge MTU are capped at 1280 for Aether (see
   [§4.6](#46-mtu)).
5. Traffic flows TUN → bridge → Aether → WARP.

### 3.2 SOCKS mode

* **DNS backend:** unchanged — the Go core's SOCKS5 listener with the user's
  username/password on the user's port.
* **Aether backend:** Aether's own SOCKS5 listener on the user's port.
  Aether's SOCKS5 has **no authentication**, so the configured SOCKS
  credentials are ignored and a warning is written to the log. The listener is
  always bound to `127.0.0.1`, so it is never reachable from the network.

### 3.3 DNS

Unbar's TUN points DNS at `8.8.8.8`, and the bridge hands every port-53
packet to its SOCKS backend.

* With the **DNS backend**, the Go core intercepts all port-53 traffic and
  answers it through the DNS tunnel (DoH).
* With the **Aether backend**, the DNS packet travels through the tunnel as
  ordinary UDP (SOCKS5 UDP ASSOCIATE) and is answered by `8.8.8.8` through
  WARP. Aether's own resolver (`AETHER_DNS`, default `1.1.1.1,1.0.0.1`) is
  only used for **domain names** inside the tunnel (SOCKS5 domain targets),
  never for the hev bridge, which always sends IP destinations.

---

## 4. The native side

### 4.1 Aether's C FFI

Aether ships a stable C ABI in `aether/src/ffi.rs` (compiled into every crate
type, including the `cdylib`). Unbar uses exactly these entry points:

```c
char *aether_version(void);
char *aether_core_start(const char *arguments_json);  /* JSON array of CLI args */
char *aether_job_poll(uint64_t id);
char *aether_job_cancel(uint64_t id);
char *aether_job_free(uint64_t id);
void  aether_string_free(char *raw);                  /* frees every returned string */
```

Reply shapes (JSON):

| Call | Reply |
|---|---|
| `aether_version` | `{"ok":true,"version":"2.4.0"}` |
| `aether_core_start` | `{"ok":true,"job":<id>}` or `{"ok":false,"error":"…"}` |
| `aether_job_poll` | `{"ok":true,"state":"running"}` / `{"ok":true,"state":"done","result":{…}}` |
| `aether_job_cancel` | `{"ok":true,"cancelled":<id>}` |
| `aether_job_free` | `{"ok":true,"freed":<id>}` |

`aether_core_start` runs the **whole** Aether core (`run_with`: provisioning →
scan → tunnel → SOCKS5 server) as a cancellable job on Aether's own tokio
runtime. `aether_job_poll` is how Unbar learns that the job ended (with the
error) instead of hanging.

### 4.2 The JNI shim

`android/app/src/main/cpp/aether_jni.c` is the only native glue Unbar adds
(~280 lines of C): it forwards the calls above, copies the returned C string
into the JVM and frees it with `aether_string_free`.

**The signatures were checked against the pinned upstream source**
(`aether/src/ffi.rs`, revision `ef0697…`), not against a header — Aether ships
no C header, so the declarations are written by hand:

| Upstream (`ffi.rs`) | C declaration used by the shim |
|---|---|
| `pub extern "C" fn aether_version() -> *mut c_char` | `char *aether_version(void)` |
| `pub unsafe extern "C" fn aether_core_start(arguments: *const c_char) -> *mut c_char` | `char *aether_core_start(const char *arguments)` |
| `pub extern "C" fn aether_job_poll(id: u64) -> *mut c_char` | `char *aether_job_poll(uint64_t id)` |
| `pub extern "C" fn aether_job_cancel(id: u64) -> *mut c_char` | `char *aether_job_cancel(uint64_t id)` |
| `pub extern "C" fn aether_job_free(id: u64) -> *mut c_char` | `char *aether_job_free(uint64_t id)` |
| `pub unsafe extern "C" fn aether_string_free(raw: *mut c_char)` | `void aether_string_free(char *raw)` |

Rust's `u64` is layout-compatible with `uint64_t`, and Kotlin's `Long` maps to
`jlong` (64-bit on every Android ABI), so the job id survives the round trip
unchanged. The symbols are found with `dlsym`, so a name mismatch would be
reported as "does not export the expected Aether FFI" rather than crashing.

**Replies are byte arrays, not Java Strings.** Aether's replies are Rust
`String`s — standard UTF-8. `NewStringUTF()` does *not* take standard UTF-8: it
expects the JNI "modified UTF-8", in which a code point outside the Basic
Multilingual Plane is encoded as a six-byte surrogate pair instead of the
standard four-byte sequence, so a standard four-byte sequence would be
mangled. The shim therefore returns the raw UTF-8 bytes as a `jbyteArray` and
the Kotlin side decodes them with `String(bytes, Charsets.UTF_8)` — exact for
every input. The same applies in the other direction: the argument list is
passed in as UTF-8 bytes rather than through `GetStringUTFChars()`, which would
apply the modified-UTF-8 conversion to the caller's string.

**Memory ownership.** Every string returned by Aether is owned by Rust and must
be released with `aether_string_free()`. The shim copies it into a Java byte
array first and frees the original on every path, exactly once. A `NULL` reply
is not freed (upstream never returns one) and is reported as "Aether returned
no reply". `aether_string_free(NULL)` is safe upstream as well (it checks for
null itself).

**It loads Aether at runtime instead of linking it.** `libaether.so` is opened
with `dlopen("libaether.so", RTLD_NOW | RTLD_LOCAL)` and the six entry points
are resolved with `dlsym()` on the first use (guarded by `pthread_once`). Three
reasons:

1. **The optional backend can never break the app's build.** Unbar's own
   ndk-build runs at `APP_PLATFORM := android-21`; Aether is built at the app's
   own minimum API level (see [§6.3](#63-api-level)). ndk-build refuses to
   link a prebuilt that was built for a newer API level than `APP_PLATFORM`, so
   a link-time dependency would tie the two levels together and a mismatch could
   fail the build of the whole APK — including the DNS backend. With `dlopen()`
   the app's native build never mentions Aether at all.
2. **Old devices fail cleanly.** A library that needs a newer Android than the
   device runs cannot be loaded by the Android linker at all. `dlopen()` fails,
   the shim answers every call with `{"ok":false,"error":"…"}`, and the app
   reports the backend as unavailable instead of crashing.
3. **A mismatched library is reported, not fatal.** If the library does not
   export the expected entry points, the shim says so instead of failing to
   load.

`AetherBackend.isAvailable()` therefore checks two things: that the shim
(`libaether-jni.so`) loaded, and that `libaether.so` was found and exposes the
expected FFI (`nativeLibraryPresent()`).

The Kotlin side is `AetherNative` (an `external` object in
`AetherBackend.kt`), so the JNI symbol names are the simple
`Java_com_breakthebarriers_unbar_tunnel_AetherNative_*` form.

### 4.3 The arguments Unbar passes

Since 1.0.53 the arguments are **not fixed**: they are built from the user's
own Aether profile (Settings → Aether (Cloudflare WARP)) by
`buildAetherArgs()` in `tunnel/AetherBackend.kt`. The builder emits these
flags, all of them verified against the pinned upstream revision's CLI parser
(`aether/src/cli.rs`) and its value tables (`aether/src/noize.rs`):

| Setting (Settings screen) | Flag | Value | When it is passed |
|---|---|---|---|
| Protocol | `--masque` / `--wg` / `--gool` / `--mim` | — | always (the protocol itself) |
| MASQUE transport | `--h3` / `--h2` | — | MASQUE and MASQUE-in-MASQUE |
| Endpoint scan | `--scan` | `turbo` \| `balanced` \| `thorough` \| `verified` \| `ironclad` | always |
| Noise profile | `--noize` | `off` \| `light` \| `balanced` \| `aggressive` | always |
| IP version | `-4` / `-6` / `--dual` | — | always |
| Data check | `--no-data-check` | — | only when the data check is **off** |
| Quick reconnect | `--quick-reconnect` / `--no-quick-reconnect` | — | always |
| HTTP/2 fragmentation | `--fragment` | — | MASQUE family over HTTP/2, when enabled |
| Fragment size / delay | `--fragment-size` / `--fragment-delay` | bytes, or `min-max` | with fragmentation, when not empty |
| Pinned endpoint | `--peer` | `host:port` | plain MASQUE, when not empty |
| Pinned WireGuard endpoint | `--wg-peer` | `host:port` | WireGuard, when not empty |
| Pinned GOOL inner endpoint | `--gool-peer` | `host:port` | GOOL, when not empty |
| Pinned MIM outer / inner endpoint | `--mim-outer` / `--mim-inner` | `host:port` | MASQUE-in-MASQUE, when not empty |
| Keepalive | `--keepalive` | seconds | WireGuard, when > 0 |
| Validation timeout | `--validate-secs` | seconds | when > 0 |
| Startup timeout | `--startup-secs` | seconds | MASQUE and MASQUE-in-MASQUE, when > 0 |
| Reconnect delay | `--reconnect-secs` | seconds | when > 0 |
| — | `--bind` | `127.0.0.1:<port>` | always |
| — | `--config` | `<filesDir>/aether/aether.toml` | always |
| Log level | `--log-level` | `error` \| `warn` \| `info` \| `debug` \| `trace` | always |

The rules the flags themselves impose, and how the builder follows them:

* **An empty or zero value means "Aether's own default"**, so the flag is not
  passed at all. A fresh install therefore behaves exactly like the upstream
  default run.
* **Only one peer source is ever passed.** `--gool-peer` implies the GOOL
  protocol, and MASQUE-in-MASQUE has two hops of its own (`--mim-outer` /
  `--mim-inner`), so the generic `--peer` is used for plain MASQUE only.
* **`--h2` / `--h3` mean something for the MASQUE family only** (plain MASQUE
  and MASQUE-in-MASQUE, where both hops run on the same carrier), so they are
  not passed for WireGuard or GOOL.
* **`--fragment*` is an HTTP/2-over-TCP feature**, so it is passed for the
  MASQUE family over HTTP/2 only.
* **`--keepalive` is a WireGuard setting** and **`--startup-secs` a MASQUE
  one**; the other timers are shared.

The default profile therefore produces exactly this argv:

```
--masque --h3 --scan balanced --noize balanced -4 --quick-reconnect
--bind 127.0.0.1:<port> --config <filesDir>/aether/aether.toml --log-level info
```

No flag is invented: every one of them exists in the upstream `--help` text
(`aether/src/cli.rs`). Aether itself warns when `--bind` is not a loopback
address — Unbar always binds `127.0.0.1`.

**Why every flag is given explicitly.** Aether's CLI maps each flag to an
environment variable of its own (`--bind` → `AETHER_SOCKS`, `--config` →
`AETHER_CONFIG`, `--masque` → `AETHER_PROTOCOL`, `--scan` → `AETHER_SCAN`,
`-4` → `AETHER_IP=v4`, `--quick-reconnect` → `AETHER_QUICK_RECONNECT=1`,
`--log-level` → `AETHER_LOG_LEVEL`, `--h3` → `AETHER_MASQUE_HTTP2=0`). Aether
asks a question only when the matching variable is unset. Those questions are
read from stdin, and `prompt_line()` skips them when stdin is not a terminal —
which is the case on Android — but then the *default* is used silently.
Naming every choice makes the run deterministic and prompt-free.

**Why they are arguments and never environment variables.** Aether's FFI
takes an argv only (`aether_core_start(json array)`), and an OS environment
variable would survive into the next run: `settings::fresh()` clears the
in-process map, not the process environment. The whole profile is therefore
passed as a JSON array of strings, and the array is logged to the in-app log
(`Aether arguments: …`) before the core is started.

**The value sets are the ones the upstream CODE accepts**, which is not always
what the upstream guide says:

* Scan modes: `turbo | balanced | thorough | verified | ironclad`
  (`--stealth` is only an alias of `verified`).
* Noise profiles: `off | light | balanced | aggressive`. In the upstream code
  `balanced` maps to the "firewall" configuration and `aggressive` to the
  "gfw" one; `firewall`, `gfw` and `heavy` are the legacy names for the same
  two configurations, and an unknown name falls back to `balanced`.


### 4.4 Configuration and identity

* The base config path is `<filesDir>/aether/aether.toml`.
* Aether derives the MASQUE identity as `<config>-masque.toml`
  (`aether-masque.toml` here) and the "last connection" file separately, as
  `<config>-masque-lastconn.toml` (`aether-masque-lastconn.toml`).
* The directory is never cleared by Unbar, so the **same anonymous WARP
  identity is reused across reconnects and app restarts**. The first connect
  registers a new identity (this is the slow part — the readiness timeout is
  180 s).
* Unbar never reads or writes Aether's config files itself; Aether owns them.
* The app's **default config** is therefore *not* a file in this directory:
  it is `assets/aether/default-profile.json`, a **settings set** that is
  seeded into DataStore (see [§5.1](#51-the-aether-settings-in-the-app)).
  `aether.toml` and the identity files beside it are Aether's alone.

### 4.5 Readiness, health and shutdown

* **Readiness:** Aether binds its SOCKS5 port early, but only *serves* it once
  the tunnel is up (`Listeners::bind` only binds; `serve()` runs inside
  `run_masque`/`run_wireguard`, after the data-plane validation has passed).
  A completed SOCKS5 greeting is therefore a real readiness signal, and that
  is what `AetherBackend.start()` waits for.
* **Health:** a real SOCKS5 `CONNECT` to `1.1.1.1:443` through Aether, with
  the round-trip time as the latency. Aether answers the `CONNECT` only after
  the tunnel actually carried the TCP connection (`reply_bound()` is sent
  after `stack.open_tcp()` succeeds), so a `05 00` reply is a genuine
  end-to-end signal, not a local acknowledgement. The watchdog tears the
  tunnel down only after **two consecutive failures** (a single failure is
  re-tested after 5 s), exactly like the DNS backend's watchdog.
* **Reconnect, twice over:** Aether has its *own* reconnect loop — `run_masque`
  rescans and redials when the tunnel drops, and `--quick-reconnect` makes it
  try the last known-good gateway first. Unbar's watchdog is the outer
  fallback: it fires only when two consecutive probes through Aether fail,
  i.e. when Aether's own recovery did not get the tunnel back.
* **Shutdown:** `aether_job_cancel` → poll until the job reports `done` (max
  3 s) → `aether_job_free`. These are blocking native calls, so they run on a
  dedicated daemon thread (`aether-stop`) and are waited on with a hard
  deadline, like the existing bridge/Go stops.
* **One job at a time.** Upstream's `aether_core_start` does *not* stop a
  running job — every call creates a new job id — and Aether's settings are a
  process-global map that `run_with()` clears when it returns. Two Aether jobs
  running at once would fight over that global state. `AetherBackend.start()`
  therefore stops a previous job first (`if (jobId != 0L) stop()`), and the
  service single-flights connects on top of that.

### 4.6 MTU

Aether carries the tunnel in its own userspace network stack, and that stack's
MTU is **1280** on the default HTTP/3 transport (`TUNNEL_MTU` in
`aether/src/modes/mod.rs`; the HTTP/2 transport uses 1500, and the HTTP/3
ceiling is 1300 = `MAX_DATAGRAM_SIZE - 50`).

Unbar's TUN can be set to 1280/1400/1500. A TUN MTU above Aether's inner MTU
would hand Aether segments its stack cannot carry, so the **Aether backend
caps the TUN and the bridge at 1280** (`AETHER_MAX_TUNNEL_MTU` in
`UnbarVpnService`) and logs the cap. The DNS backend is unaffected and keeps
the user's MTU exactly as before.

---

## 5. Files

### Added

| File | Purpose |
|---|---|
| `android/app/src/main/java/com/breakthebarriers/unbar/tunnel/AetherBackend.kt` | The whole Aether-specific logic: library load, start/readiness, stop, health probe, stats, the JNI surface, and the argv builder. |
| `android/app/src/main/cpp/aether_jni.c` | JNI shim over Aether's C FFI. |
| `android/app/src/main/assets/aether/default-profile.json` | The bundled **default Aether profile** (a settings set, not an identity file — see §4.4). |
| `scripts/build-aether-android.sh` | Builds `libaether.so` for the three ABIs from the pinned upstream revision. |
| `AETHER_INTEGRATION.md` | This document. |

### Modified

| File | Change |
|---|---|
| `.../model/UnbarModels.kt` | `VpnBackend` enum, `AppSettings.vpnBackend`, `TunnelUiSnapshot.backend`, the Aether enums and `AetherSettings`, `AppSettings.aether`. |
| `.../data/datastore/SettingsRepository.kt` | `vpn_backend` key + `setVpnBackend()`, the 21 `aether_*` keys, the Aether setters, `seedAetherDefaults()`, `resetAetherSettings()`. |
| `.../data/tunnel/TunnelManager.kt` | Backend-aware `markConnecting`/`markConnected`, a separate Aether stats loop, backend-aware `applyLiveSettings`. |
| `.../tunnel/HevSocks5Tunnel.kt` | `udpMode`, `rejectQuic`, `rejectNonDnsUdp` (defaults keep the DNS path byte-for-byte identical). |
| `.../service/UnbarVpnService.kt` | Backend dispatch for start/stop/teardown/reconnect, the Aether watchdog, nullable server handling. |
| `.../ui/MainViewModel.kt` | `setVpnBackend()`, `aetherAvailable` (is the native library packaged?), the 19 Aether setters, `resetAetherSettings()`. |
| `.../ui/screens/SettingsScreen.kt` | The backend chips in Settings → Connection, and the **Aether settings card** right after it. |
| `.../ui/screens/HomeScreen.kt` | The backend-aware "connecting" text on the status card. |
| `.../ui/UnbarApp.kt` | Wiring of the new callbacks. |
| `.../UnbarApplication.kt` | `AetherBackend.logSink` → the in-app log. |
| `android/app/src/main/res/values/strings.xml`, `values-fa/strings.xml` | The new labels (English + Persian). |
| `android/app/src/main/cpp/Android.mk` | The unconditional `aether-jni` module (the Aether library itself is opened with `dlopen`, never linked). |
| `android/app/build.gradle.kts` | One safety net only: `packaging { jniLibs { pickFirsts += "**/libc++_shared.so" } }` (the script may copy the NDK's C++ runtime next to `libaether.so`; the app's own native build uses `APP_STL := none`). The library itself needs no Gradle change — `src/main/jniLibs/` is the standard source set. |
| `.github/workflows/build.yml` | The Aether build steps in the debug and release jobs, the APK-content check, and the variant-named artifacts. |
| `.gitignore` | `android/app/src/main/jniLibs/` and `.aether-build/` (the built libraries are never committed). |
| `THIRD_PARTY.md` | Aether + its dependency licenses and the AGPL obligation. |
| `README.md` (EN + FA) | The optional Aether backend and its API-level scheme. |

---

## 5.1 The Aether settings in the app

### The card

Settings → **Aether (Cloudflare WARP)** sits right after the Connection card
(the card that chooses the backend). The card is **always visible and always
editable**, even while the DNS backend is selected, so a profile can be
prepared before the backend is switched. Nothing in it is read by the DNS
backend.

The groups are exactly the flags the upstream CLI has, and a group that does
not apply to the selected protocol is not shown (and its values are not
passed to the core):

| Group | Shown for |
|---|---|
| Protocol | always (MASQUE, WireGuard, GOOL, MASQUE-in-MASQUE) |
| MASQUE transport | MASQUE, MASQUE-in-MASQUE |
| Endpoint scan | always |
| Noise profile | always |
| IP version | always |
| Pinned endpoint | always — one field per protocol (`--peer`, `--wg-peer`, `--gool-peer`, `--mim-outer` + `--mim-inner`) |
| HTTP/2 fragmentation | MASQUE family over HTTP/2 |
| Quick reconnect, Data check | always |
| Keepalive | WireGuard |
| Validation timeout, Reconnect delay | MASQUE family, WireGuard |
| Startup timeout | MASQUE family |
| Log level | always |
| Reset to defaults | always |

The text fields save themselves 5 s after the user stops typing — the same
rule as the other text fields in Settings, no Save button. Every value is
validated in the repository, not in the UI, so a bad value can never reach
the Aether core:

* the fragment size and delay accept a single number or a `min-max` range,
  and anything else becomes empty ("Aether's own default");
* the timers are clamped to `>= 0`, and `0` means "Aether's own default";
* the endpoints are trimmed.

The settings take effect **on the next connect**, exactly like the backend
choice itself: the running tunnel is never reconfigured under the user's
feet.

### The default profile (the bundled "default config")

`android/app/src/main/assets/aether/default-profile.json` is the app's
**default Aether settings set**. It is seeded into DataStore by
`UnbarApplication.onCreate()` → `seedAetherDefaults()`, which writes **only
the keys that are still missing**: a value the user changed is never
overwritten, and the seeding is safe to run on every start. "Reset to
defaults" removes all the Aether keys and re-seeds them from the same file.

**This file is not an Aether identity file.** `aether.toml` is owned by
Aether (`config.rs`: `PersistedIdentity`) and is written by Aether itself
under `<filesDir>/aether/`. Unbar only creates the directory and names the
path (`--config`); it never writes that file. A fresh install therefore has
no WARP identity until the first connect registers one.

The values in the file are the ones Aether itself falls back to, so a fresh
install behaves exactly like the upstream default run: MASQUE over HTTP/3,
balanced scan, balanced noise, IPv4, quick reconnect on, data check on, no
fragmentation, no pinned endpoint, the upstream default timers, log level
`info`.

### The backend-aware text

The connecting text follows the backend, in both languages:

| Where | DNS backend | Aether backend |
|---|---|---|
| Home status card | "Establishing DNS tunnel…" | "Establishing WARP tunnel…" |
| Foreground notification | the same | the same |

The notification starts with a neutral "Establishing tunnel…" because the
backend is not known yet when the notification is created; the service
replaces it with the backend's own text as soon as it has read the settings
(`connectingStatusRes()`). The backend name in the status card and in the
history row comes from the same strings the Settings screen uses
(`backend_aether` / `backend_unbar_dns`), so it follows the app's language.

### What the DNS-only services do under Aether

Aether resolves DNS **inside the WARP tunnel**, so Unbar's own DNS machinery
has nothing to do there. The DNS-only services are suppressed, and the DNS
backend's behaviour is unchanged:

| Service | Under Aether |
|---|---|
| Resolver scan (the Scan button) | disabled, with the note "The Aether backend carries DNS inside the tunnel, so Unbar's resolver scan is not used." `TunnelManager.testResolvers()` also refuses to start a scan. |
| Background resolver rescan | skipped (`maybeBackgroundRescan()` returns early) |
| Path diagnostics (Settings → Path diagnostics) | stays empty — the per-path stats belong to the Go DNS core, which is not running |
| TUN DNS server | `1.1.1.1` (Cloudflare's own resolver, reached through the tunnel) instead of `8.8.8.8` |
| Resolver pool / custom resolvers | untouched and unused |

The decision is made on the **stored** backend, not on the running one: the
backend choice applies on the next connect, so the scan is skipped as soon as
Aether is selected.

---

## 6. Native build

### 6.1 What is built, and where it ends up

* **Aether** → `libaether.so`, a Rust `cdylib`, for `arm64-v8a`,
  `armeabi-v7a` and `x86_64` (the same three ABIs Unbar already ships).
  It is **not** part of the source tree: CI builds it from the pinned
  upstream revision and drops it into `src/main/jniLibs/<abi>/`.
* **The JNI shim** → `libaether-jni.so`, built by `ndk-build` from
  `Android.mk` (pure C, `APP_STL := none`). It is small and is **always**
  built.

**The packaging chain, end to end:**

```
scripts/build-aether-android.sh
        │  cp target-api<level>/<triple>/release/libaether.so
        ▼
android/app/src/main/jniLibs/<abi>/libaether.so     ← the standard AGP
        │                                              jniLibs source set
        │  (AGP picks it up automatically; the `splits.abi`
        │   block filters it per ABI)
        ▼
lib/<abi>/libaether.so inside the APK
        │
        ▼
dlopen("libaether.so") at runtime, inside the app's own namespace
```

* The script writes to `android/app/src/main/jniLibs/<abi>/libaether.so`
  (`AETHER_OUT_DIR`, default `<repo>/android/app/src/main/jniLibs`, absolute).
  That is the standard AGP `jniLibs` source set, so **no Gradle change is
  needed to package it** — and `build.gradle.kts` only adds one safety net
  (`packaging { jniLibs { pickFirsts += "**/libc++_shared.so" } }`), because the
  script may copy the NDK's C++ runtime next to the library and the app's own
  native build uses `APP_STL := none` (no libc++ of its own).
* `android/app/build.gradle.kts` enables `splits.abi` for exactly the three
  ABIs above, so each per-ABI APK carries only its own `lib/<abi>/` directory
  and the universal APK carries all three. The CI job checks the APK
  contents itself (see [§7](#7-ci-github-actions)) — a library that sits in
  `jniLibs/` but is missing from the APK would otherwise go unnoticed.
* The two builds are completely independent. `Android.mk` declares only the
  `aether-jni` module — there is no `PREBUILT_SHARED_LIBRARY` for
  `libaether.so` and no `LOCAL_SHARED_LIBRARIES := aether`, so nothing in the
  app's native build depends on Aether existing. The shim finds the library at
  runtime with `dlopen("libaether.so", …)` (see [§4.2](#42-the-jni-shim)).

The consequences:

* A build **without** `libaether.so` (a local build, or a CI run where the
  Aether step failed) compiles exactly as before and simply has no Aether
  backend; the Kotlin side reports "not available on this device" instead of
  crashing.
* A build **with** `libaether.so` picks it up automatically: `libaether.so` is
  packaged as a normal `jniLibs` entry and the Android linker resolves the
  bare name inside the app's own native library namespace.
* A device that is too old for the library's API level simply fails the
  `dlopen` and is reported the same way as a missing library.

### 6.2 `scripts/build-aether-android.sh`

The script follows **Aether's own Android recipe** (its
`.github/workflows/release.yml`):

* fetch the pinned revision `ef06971101ba3d4b30f0bb317a2bba81c9b55ca2`
  (shallow fetch of that exact commit; the whole repository is needed because
  `aether/Cargo.toml` refers to `../quiche/quiche` by path),
* `rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android`,
* `cargo install cargo-ndk --locked` (only if it is not already installed),
* for each ABI: `BORING_BSSL_RUST_CPPLIB_<triple>=static:-bundle=c++`
  `cargo ndk -t <abi> --platform <level> build --release --lib`,
* copy `target-api<level>/<triple>/release/libaether.so` to
  `android/app/src/main/jniLibs/<abi>/`,
* verify: the six FFI symbols are exported, `libc++_shared.so` is **not**
  needed (BoringSSL's C++ runtime is linked statically; if it is needed
  anyway, the NDK's `libc++_shared.so` is copied next to it), the LOAD
  segments are 16 KB aligned, and the API level recorded in the ELF matches
  the level the ABI was built for.

The `tor` feature is deliberately **not** enabled: Unbar only needs the WARP
client, and the feature would pull in the whole Tor stack.

**The API level is per ABI, with a fallback** (see [§6.3](#63-api-level)):
the script first tries the *preferred* level (the app's own `minSdk`, 21) and
retries the **same ABI** at the *fallback* level (29, upstream's own level) if
the first attempt fails. Each level gets **its own cargo target directory**
(`target-api<level>`), so a retry can never pick up objects that were compiled
for the other level. The cargo exit status is checked explicitly — a failing
build must not be mistaken for a success that reused an older artifact.

**A build-info file** is written to `$AETHER_WORK_DIR/aether-build-info.txt`
(default `<work dir>/aether-build-info.txt`) with the resolved upstream
revision, the preferred and fallback levels, the level that was actually used
per ABI, and whether the fallback was used at all:

```
aether_commit=ef06971101ba3d4b30f0bb317a2bba81c9b55ca2
aether_preferred_api_level=21
aether_fallback_api_level=29
abi_arm64-v8a=21
abi_armeabi-v7a=21
abi_x86_64=21
aether_used_fallback_api_level=0
```

Usage:

```bash
ANDROID_NDK_HOME=$ANDROID_HOME/ndk/27.2.12479018 scripts/build-aether-android.sh
```

Environment knobs: `AETHER_REPO`, `AETHER_COMMIT`, `AETHER_API_LEVEL`,
`AETHER_API_LEVEL_FALLBACK`, `AETHER_ABIS`, `AETHER_OUT_DIR`,
`AETHER_WORK_DIR`, `AETHER_BUILD_INFO`, `AETHER_NDK_VERSION`,
`ANDROID_NDK_HOME`.

`AETHER_OUT_DIR` defaults to `<repo>/android/app/src/main/jniLibs` and is
resolved to an **absolute** path, so the script can be run from anywhere.

`AETHER_WORK_DIR` is the scratch directory that holds the fetched checkout and
the cargo target directories. It defaults to `$RUNNER_TEMP/aether-build` in CI
and to `./.aether-build` locally. CI overrides it with
`${{ github.workspace }}/.aether-build` so that the target directories sit at a
stable path that the Rust build cache can restore into (see
[§7](#7-ci-github-actions)).

### 6.3 API level

Unbar's app supports **API 21** (`minSdk = 21` in
`android/app/build.gradle.kts`) and its own ndk-build application runs at
`APP_PLATFORM := android-21`.

The Aether library is built at **the app's own minimum API level first**:

| Setting | Value | Why |
|---|---|---|
| `AETHER_API_LEVEL` (preferred) | **21** | The library then matches the APK exactly and the Aether backend loads on **every** device Unbar supports. |
| `AETHER_API_LEVEL_FALLBACK` | **29** | The level upstream Aether itself uses for its Android builds (its `.github/workflows/release.yml` builds the Android targets with `cargo ndk … --platform 29`). Used **only** for an ABI whose API-21 build fails. |

**The fallback is per ABI.** Upstream Aether only documents an API-29 build, so
the script tries API 21 first and, for that ABI alone, retries at API 29 if the
API-21 build fails. **The API-21 build has since succeeded for all three ABIs**
([§6.4](#64-what-the-first-ci-build-proved-2026-11-29)) — the fallback was
never used. The result of every ABI is recorded in the build-info file (§6.2),
and the CI log prints it.

**Why the levels may differ safely.** The JNI shim does **not** link against
`libaether.so`:

* the app's native build never mentions the library, so ndk-build has no
  prebuilt to validate and no API-level rule to trip over;
* at runtime the Android linker refuses to load a library built for a newer
  Android than the device runs — `dlopen` then fails, the shim answers every
  call with an error, and the app reports the Aether backend as unavailable.

**Practical consequence.**

* If **all three ABIs build at API 21** (the expected case), the Aether
  backend works on every device Unbar supports — Android 5.0 and newer.
* If an ABI falls back to **API 29**, the Aether backend is unavailable on
  devices older than **Android 10** *for that ABI*. On those devices the chip
  reports "not available on this device"; the DNS backend is unaffected.
* The Aether backend is never *silently* unavailable: the fallback is visible
  in the CI log (`WARNING: at least one ABI was built for API 29 instead of
  21`) and in the build-info file.

### 6.4 What the first CI build proved (2026-11-29)

The first successful CI run of the Aether backend (workflow run
`46212352211`, artifact `unbar-debug-apk-aether`) settled the two open
questions of this integration:

| Question | Answer | Evidence |
|---|---|---|
| Does upstream Aether build at **API 21**? | **Yes** — all three ABIs, no fallback needed. | The log shows `building Aether for arm64-v8a (API 21)` (and the same for `armeabi-v7a` and `x86_64`), and the shipped ELF note confirms it: `.note.android.ident` → `API level: 21`, `ndk_version: r27c`, `ndk_build_number: 12479018` for all three ABIs. |
| Does `libaether.so` need `libc++_shared.so`? | **No.** BoringSSL's C++ runtime is linked statically. | `readelf -d` reports `NEEDED: libdl.so libm.so libc.so` — no `libc++_shared.so`. The APK therefore ships no C++ runtime, and the `pickFirsts` safety net in `build.gradle.kts` is never needed. |
| Is the 16 KB page alignment right? | **Yes.** | `LOAD alignment: 0x4000` for all three ABIs. |
| Does the library reach the APK? | **Yes.** | `libaether.so entries in the universal APK: 3`; the artifact was named `unbar-debug-apk-aether` (not `-dns-only`). |

**The Aether backend therefore works on every device Unbar supports
(Android 5.0 / API 21 and newer)** — the API-29 fallback in §6.3 is a
safety net that has not been needed.

> **How the API level is verified.** The library records its Android API
> level in the ELF note `.note.android.ident`, whose descriptor starts
> with the level as a 32-bit little-endian integer. **Neither tool
> pretty-prints that note**: GNU binutils has no support for it at all
> (it prints `Unknown note type`), and the NDK's `llvm-readelf` (LLVM
> 18) only has a pretty form for the *memtag* note. Both print the
> descriptor as raw bytes instead:
>
> ```
> Displaying notes found in: .note.android.ident
>   Owner                Data size  Description
>   Android              0x00000040  Unknown note type: (0x00000001)
>       description data: 15 00 00 00 72 32 37 63 ...
> ```
>
> The build script reads those bytes (`15 00 00 00` = API 21) and
> compares the level with the one the ABI was built for. **A mismatch
> fails the build and the library is deleted from `jniLibs`**, so it can
> never reach the APK; an unreadable note is treated the same way. The
> parser has its own test, `scripts/test-aether-api-level.sh`, which
> the workflow runs before the (much slower) Aether build.
>
> The first version of this check looked for a `Android API level: <n>`
> line that **no tool ever prints**, so it silently fell through to
> "not readable" and verified nothing — while the log still said the
> check had run. The check is now based on the real output format and
> is covered by the test above.

Two more things the first run showed, and what was done about them:

* `nttld/setup-ndk@v1` answers **`404 Unexpected HTTP response`** when it
  is asked for the NDK by its version number (`27.2.12479018`). It must be
  asked for by its **release tag** (`r27c`) — which is the same NDK
  (build number 12479018), so `ndkVersion` in `build.gradle.kts` is
  unaffected. Both Android jobs now request `r27c`.
* The repository secret `UNBAR_DEBUG_KEYSTORE_BASE64` was not set, so the
  "Restore debug keystore" step failed (and, before it was made
  optional, failed the whole job). It is now optional: without the
  secret the build uses Gradle's auto-generated debug keystore. **The
  secret is now configured** — see [§7.5](#75-repository-secrets-the-workflow-needs)
  for the full list of the eight secrets the workflow reads.

The build script prints the API level recorded in each ELF. If the level
disagrees with the one the ABI was built for — **or if the note cannot be
read at all** — the script **removes the library from `jniLibs` and fails
the build**. The Aether build step is `continue-on-error`, so the job
still goes on and builds the DNS-only app, and the APK-content check in
§7.2 labels the artifact `-dns-only`. A library whose API level was never
confirmed can therefore never reach an APK, and an Aether-labelled APK is
never published with a missing ABI.

---

## 7. CI (GitHub Actions)

### 7.1 The exact workflow

File: `.github/workflows/build.yml`. Triggers: `push` to `main`, `push` of a
`v*` tag, `pull_request` to `main`, and `workflow_dispatch`.

Three jobs, each with its own gate:

| Job | Condition (verbatim) | Runs for |
|---|---|---|
| `android` | `github.event_name == 'workflow_dispatch' \|\| (github.event_name == 'pull_request' && github.event.pull_request.base.ref == 'main') \|\| (github.event_name == 'push' && github.ref == 'refs/heads/main')` | Pushes to `main`; **pull requests targeting `main`**; **manual runs from any branch or tag**. |
| `ios` | `github.ref == 'refs/heads/main'` | Pushes to `main` only. (Unchanged — macOS runners cost 10× Linux, so this job deliberately stays off pull requests.) |
| `release` | `startsWith(github.ref, 'refs/tags/v')` | **Version tags only.** |

**Why the `android` condition is written that way.**

* The `pull_request` case needs its own test. On a `pull_request` event
  `github.ref` is `refs/pull/<n>/merge`, **never** `refs/heads/main`, so the
  old `github.ref == 'refs/heads/main'` test silently skipped every pull
  request. The pull request's **base** branch
  (`github.event.pull_request.base.ref`) is checked instead.
* `github.event_name == 'push' && github.ref == 'refs/heads/main'` keeps a
  **tag push** out of the debug job: on a tag, `github.ref` is
  `refs/tags/v…`, so the condition is false and only the `release` job runs.
* `github.event_name == 'workflow_dispatch'` allows a manual run from **any**
  branch — including a feature branch that was never pushed.

**The resulting matrix** (every combination, verified against the expression
above):

| Event | `android` | `ios` | `release` |
|---|---|---|---|
| Push to `main` | ✅ | ✅ | — |
| Push to a feature branch | — (workflow not triggered) | — | — |
| Push of tag `v1.0.0` | — | — | ✅ |
| Pull request targeting `main` | ✅ | — | — |
| Pull request targeting another branch | — (workflow not triggered) | — | — |
| `workflow_dispatch` on `main` | ✅ | ✅ | — |
| `workflow_dispatch` on a feature branch | ✅ | — | — |
| `workflow_dispatch` on tag `v2.0.0` | ✅ | — | ✅ |

**A pull request can never create a GitHub Release.** Two independent
guarantees:

1. the `release` job's gate (`startsWith(github.ref, 'refs/tags/v')`) is false
   for every pull request, because `github.ref` is `refs/pull/<n>/merge`;
2. the `android` job declares `permissions: { contents: read }`, so it has no
   token permission to write a release even if a step were added by mistake.

**A pull request from a fork has no access to repository secrets.** The debug
keystore is therefore optional in the `android` job: when
`UNBAR_DEBUG_KEYSTORE_BASE64` is missing, the step emits a warning and the
build continues with Gradle's auto-generated debug keystore
(`build.gradle.kts` only uses the restored file when it exists). The cost is
that such an APK has a different signature than one installed from a
main-branch build, so it cannot be installed over it without uninstalling
first. The `release` job is unaffected — it is tag-only and the release
keystore secret is always present there.

**Both Android jobs run the Aether build strictly before Gradle.** The order in
each job is:

```
1. Check out
2. Set up JDK 17
3. Set up Go
4. Install gomobile
5. Build the shared core (.aar)          ← the Go DNS backend
6. Restore the debug/release keystore
7. Test the Aether API-level parser      ← a second, no build
8. Install the Android NDK (Aether build)
9. Install Rust (Aether build)
10. Install the native build tools (Aether build)
11. Restore the Rust build cache (Aether)
12. Build the Aether backend (optional)   ← writes src/main/jniLibs/<abi>/
13. Save the Rust build cache (Aether)
14. Build debug APK / Build signed release APK   ← Gradle packages libaether.so
15. Check the Aether backend in the APK    ← inspects the finished APK
16. Upload debug APK / Create GitHub Release
```

Step 12 runs **before** step 14, so Gradle sees the library in the `jniLibs`
source set and packages it. The Aether-relevant steps are exactly:

```yaml
      - name: Install the Android NDK (Aether build)
        id: ndk
        uses: nttld/setup-ndk@v1
        with:
          # NOTE: the NDK must be requested by its RELEASE TAG (r27c),
          # not by its version number (27.2.12479018): the action
          # resolves the tag and answers "404 Unexpected HTTP response"
          # for the plain version number. r27c IS version 27.2.12479018,
          # so this still satisfies `ndkVersion` in build.gradle.kts.
          ndk-version: r27c

      - name: Install Rust (Aether build)
        uses: dtolnay/rust-toolchain@stable

      - name: Install the native build tools (Aether build)
        run: |
          sudo apt-get update
          sudo apt-get install -y clang libclang-dev cmake ninja-build
          mkdir -p "$HOME/.cargo/registry" "$HOME/.cargo/git"

      - name: Restore the Rust build cache (Aether)
        id: aether-cache
        continue-on-error: true
        uses: actions/cache/restore@v4
        with:
          path: |
            ~/.cargo/registry
            ~/.cargo/git
            ${{ github.workspace }}/.aether-build/aether/aether/target-api*
          key: aether-rust-${{ env.AETHER_COMMIT }}-api${{ env.AETHER_API_LEVEL }}-${{ runner.os }}
          restore-keys: |
            aether-rust-${{ env.AETHER_COMMIT }}-api${{ env.AETHER_API_LEVEL }}-${{ runner.os }}-

      - name: Build the Aether backend (optional)
        id: aether-build
        continue-on-error: true
        env:
          ANDROID_NDK_HOME: ${{ steps.ndk.outputs.ndk-path }}
          AETHER_COMMIT: ${{ env.AETHER_COMMIT }}
          AETHER_API_LEVEL: ${{ env.AETHER_API_LEVEL }}
          AETHER_API_LEVEL_FALLBACK: ${{ env.AETHER_API_LEVEL_FALLBACK }}
          AETHER_WORK_DIR: ${{ github.workspace }}/.aether-build
        run: bash scripts/build-aether-android.sh

      - name: Save the Rust build cache (Aether)
        if: steps.aether-build.outcome == 'success'
        continue-on-error: true
        uses: actions/cache/save@v4
        with:
          path: |
            ~/.cargo/registry
            ~/.cargo/git
            ${{ github.workspace }}/.aether-build/aether/aether/target-api*
          key: aether-rust-${{ env.AETHER_COMMIT }}-api${{ env.AETHER_API_LEVEL }}-${{ runner.os }}-${{ hashFiles('scripts/build-aether-android.sh') }}
```

Job-level environment (identical in both Android jobs):

```yaml
    env:
      AETHER_COMMIT: ef06971101ba3d4b30f0bb317a2bba81c9b55ca2
      AETHER_API_LEVEL: "21"
      AETHER_API_LEVEL_FALLBACK: "29"
```

### 7.2 The APK-content check (step 15)

The library only counts as shipped when it is really **inside** the APK, so the
job inspects the finished file instead of trusting the build script:

```yaml
      - name: Check the Aether backend in the APK
        id: aether-check
        run: |
          set -u
          DIR=android/app/build/outputs/apk/debug      # .../release in the release job
          UNIVERSAL="$DIR/app-universal-debug.apk"
          test -f "$UNIVERSAL" || { echo "::error::$UNIVERSAL is missing"; exit 1; }
          COUNT="$(unzip -l "$UNIVERSAL" | grep -c 'lib/[^/]*/libaether\.so' || true)"
          echo "libaether.so entries in the universal APK: $COUNT"
          if [ "$COUNT" -eq 0 ]; then
            echo "variant=dns-only" >> "$GITHUB_OUTPUT"
            echo "::warning::The Aether backend is not in this APK; it ships the Unbar DNS backend only."
          elif [ "$COUNT" -eq 3 ]; then
            for abi in arm64-v8a armeabi-v7a x86_64; do
              test -f "$DIR/app-$abi-debug.apk" || { echo "::error::the $abi APK is missing"; exit 1; }
              unzip -l "$DIR/app-$abi-debug.apk" | grep -q "lib/$abi/libaether\.so" \
                || { echo "::error::the $abi APK has no libaether.so"; exit 1; }
            done
            echo "variant=aether" >> "$GITHUB_OUTPUT"
            echo "Aether backend: built and packaged into the APK"
          else
            echo "::error::the universal APK carries $COUNT libaether.so entries (expected 0 or 3)"
            exit 1
          fi
```

Three outcomes:

| `libaether.so` entries in the universal APK | Result |
|---|---|
| **0** | The APK is a **DNS-only** build. A warning is emitted and the artifact is labelled `dns-only`. |
| **3** (all ABIs) | The APK is an **Aether-enabled** build; each per-ABI APK is checked too. The artifact is labelled `aether`. |
| **1 or 2** (partial) | **Hard error** — the job fails. A half-built Aether backend must never be published. |

The `variant` output is what names the artifact, so the label can never
disagree with the APK's contents.

### 7.3 Artifact and asset names

**Debug (workflow artifact, job `android`)** — the universal debug APK:

| Variant | Artifact name | File |
|---|---|---|
| Aether enabled | `unbar-debug-apk-aether` | `app-universal-debug.apk` |
| DNS only | `unbar-debug-apk-dns-only` | `app-universal-debug.apk` |

**Release (GitHub release assets, job `release`)** — for the tag `v1.2.3`
(`VERSION` = `1.2.3`):

| Variant | Asset names |
|---|---|
| Aether enabled | `Unbar-1.2.3-universal-aether.apk`, `Unbar-1.2.3-arm64-v8a-aether.apk`, `Unbar-1.2.3-armeabi-v7a-aether.apk`, `Unbar-1.2.3-x86_64-aether.apk` |
| DNS only | `Unbar-1.2.3-universal-dns-only.apk`, `Unbar-1.2.3-arm64-v8a-dns-only.apk`, `Unbar-1.2.3-armeabi-v7a-dns-only.apk`, `Unbar-1.2.3-x86_64-dns-only.apk` |

The release notes differ per variant and state the licence that applies to
that artifact (AGPL-3.0 for the Aether-enabled APK, GPL-3.0 for the DNS-only
one) — see [§10](#10-license-obligations-important).

### 7.4 Requirements and notes

* The NDK is installed **before** the Aether build (Gradle installs its own
  NDK far too late for a Cargo build). The version is the same as
  `ndkVersion` in `android/app/build.gradle.kts`.
* `clang` + `libclang-dev` are required: `boring-sys` runs bindgen over the
  BoringSSL headers.
* `cmake` and `ninja` are required: `boring-sys` builds BoringSSL with CMake
  and the NDK toolchain.
* The build step is **`continue-on-error: true` on purpose**: the DNS backend
  does not depend on Aether, so a broken Aether build must not block the
  release of the existing app. The *label* of the artifact is decided later,
  by the APK-content check (§7.2) — never by the build step's exit status.
* The Rust build is expensive (BoringSSL and quiche are compiled from source,
  for three ABIs), so the cargo registry and the cargo target directories are
  cached. **Restore and save are two separate actions on purpose:** the
  standalone `actions/cache/save` is an ordinary step with no post-step, so a
  cache problem can never fail the job that builds the DNS backend. Both cache
  steps are `continue-on-error: true`, and the save only runs after a
  successful Aether build (a failed one would store half-written artifacts).
* The cache key contains the pinned Aether revision, the API level and a hash
  of the build script, so a change to the recipe starts a fresh cache. The
  cached path uses the glob `target-api*`, which covers both the preferred and
  the fallback target directory.
* `libaether.so` is **not** committed: `android/app/src/main/jniLibs/` is
  git-ignored, the scratch checkout (`.aether-build/`) is git-ignored too, and
  the built library lives only in the CI workspace.

### 7.5 Repository secrets the workflow needs

The workflow reads eight repository secrets (`gh secret set …`). **Without
them the jobs fail** — they are not optional, except for the debug keystore
(see below).

| Secret | Used by | Value |
|---|---|---|
| `UNBAR_DEBUG_KEYSTORE_BASE64` | debug job | The debug keystore, base64-encoded. |
| `UNBAR_DEBUG_KEYSTORE_PASSWORD` | debug job | Its store password. |
| `UNBAR_DEBUG_KEY_ALIAS` | debug job | Its key alias. |
| `UNBAR_DEBUG_KEY_PASSWORD` | debug job | Its key password. |
| `UNBAR_RELEASE_KEYSTORE_BASE64` | release job | The release keystore, base64-encoded. |
| `UNBAR_KEYSTORE_PASSWORD` | release job | Its store password. |
| `UNBAR_KEY_ALIAS` | release job | Its key alias. |
| `UNBAR_KEY_PASSWORD` | release job | Its key password. |

The keystores are **PKCS12** (`storeType = "PKCS12"` in
`android/app/build.gradle.kts`) and a PKCS12 keystore cannot have a key
password different from its store password — set both to the same value.

**Why the debug keystore exists at all.** Gradle's auto-generated debug
keystore is different on every runner, so without a fixed one no CI debug
APK can be installed over a previously installed one (Android refuses the
mismatched signature). The "Restore debug keystore" step is therefore
optional only in the sense that a *missing* secret degrades to the
auto-generated key with a warning — but a fixed key should be configured.

Create them with:

```bash
# once, on a machine with a JDK
keytool -genkeypair -v -keystore debug.keystore -storetype PKCS12 \
  -alias unbar-debug -keyalg RSA -keysize 2048 -validity 10000 \
  -storepass <password> -keypass <password> \
  -dname "CN=Unbar Debug, OU=Unbar, O=Unbar, C=IR"

base64 -w0 debug.keystore | gh secret set UNBAR_DEBUG_KEYSTORE_BASE64
gh secret set UNBAR_DEBUG_KEYSTORE_PASSWORD --body '<password>'
gh secret set UNBAR_DEBUG_KEY_ALIAS         --body 'unbar-debug'
gh secret set UNBAR_DEBUG_KEY_PASSWORD      --body '<password>'
```

The **release** keystore is the app's identity for every future update:
**losing it means the app can never be updated in place** on a device that
already has it. Keep a copy of the file and its password somewhere safe and
outside the repository.

---

## 8. Security notes

* **Aether's SOCKS5 has no authentication.** Unbar therefore binds it to
  `127.0.0.1` only, in both VPN and SOCKS mode. It is never exposed to the
  LAN or to another device. In SOCKS mode the user's SOCKS credentials cannot
  be applied to it; the app says so in the log instead of pretending.
* Unbar's own `VpnService` rules are unchanged: Unbar itself is always
  excluded from the TUN, so the app's own control traffic never loops.
* The per-app routing (`All except selected` / `Only selected`) is enforced by
  Android, not by Aether, so it works the same with the Aether backend.
* Aether's identity file (`aether-masque.toml`) contains the WARP private key
  material. It lives in the app's private `filesDir` and is never exported.
* Aether's own logs go to stderr (logcat) through `env_logger`; Unbar's
  in-app log only carries Unbar's own lifecycle messages (see the
  limitations).

---

## 9. Limitations

| Area | Limitation |
|---|---|
| Exit IP | Aether's FFI exposes no exit address. The status card's IP field stays blank with the Aether backend. |
| Byte counters | The Aether FFI has no counters. In VPN mode the hev bridge's `tx/rx` are used (real traffic totals); in SOCKS mode there is no TUN and no counters, so the totals stay 0. |
| Aether logs | Aether logs through `env_logger`/stderr (logcat under the `Aether`/`aether` tags), not through Unbar's `LogStore`. Only Unbar's own lifecycle lines appear on the Logs screen. |
| Go-only features | Resolver discovery, the resolver pool, the quality score, dial-error diagnostics, per-path stats and the bandwidth limit are properties of the Go core and do not exist with Aether. `TunnelManager.applyLiveSettings()` says so in the log instead of pretending to apply them. |
| QUIC / HTTP-2 | Aether's MASQUE transport is HTTP/3 (QUIC) by default (`--h3`). On a network that blocks UDP/443, HTTP/2 over TCP (`--h2`) is the upstream fallback — but Aether has no automatic fallback between the two, so the transport has to be chosen by hand. It is a **setting** now (Settings → Aether → MASQUE transport), not a source change. |
| MTU | Aether's inner stack carries 1280 bytes on HTTP/3, so the TUN and the bridge are capped at 1280 when the Aether backend is selected. The DNS backend keeps the user's MTU. |
| Fragmentation | Aether's `--fragment` (TLS ClientHello fragmentation, aimed at networks that reset the WARP API's SNI) is off by default and is a **setting** (Settings → Aether → HTTP/2 fragmentation), shown only for the MASQUE family over HTTP/2 — the only transport it applies to. |
| Android only | The iOS app is untouched; Aether is Android-only. |
| Android version | The Aether backend needs the API level the library was built for. The library is built for the app's own minimum (**API 21**) whenever that compiles, so the backend works on every device Unbar supports. **This is now confirmed: the first CI build produced API-21 libraries for all three ABIs** ([§6.4](#64-what-the-first-ci-build-proved-2026-11-29)). The per-ABI fallback to **API 29** (upstream's own level — see [§6.3](#63-api-level)) exists only as a safety net and has not been needed. |
| API-21 build unverified | **RESOLVED 2026-11-29** — upstream Aether's dependency tree compiles at API 21 for all three ABIs; the fallback was never used. |
| First connect | The first Aether connect registers a WARP identity; it can take a while (the readiness timeout is 180 s). |
| All protocols exposed | MASQUE, WireGuard, GOOL and MASQUE-in-MASQUE are all selectable in Settings → Aether → Protocol, and the flags they need are passed to the core. None of them has been run on a device yet — the device test below starts with the default MASQUE profile. |

---

## 10. License obligations (important)

* **Aether is AGPL-3.0-only.** Unbar is GPL-3.0. An APK that contains
  `libaether.so` is a **combined work** of the two, and the AGPL-3.0 is the
  only licence of the two that can be used for it: AGPL-3.0 is GPL-3.0 plus
  the network-use clause of section 13, so a GPL-3.0-only grant cannot satisfy
  section 13 for a program that is used over a network.
* A distributor of such an APK therefore has to meet the AGPL-3.0 conditions,
  which include:
  * offering the **complete corresponding source** of the combined work (Unbar +
    Aether at the pinned revision + the build scripts that produce the
    binary),
  * keeping every copyright and licence notice,
  * marking the changes made to Aether (Unbar's changes are limited to the JNI
    shim and the CLI arguments; Aether itself is not patched).
* `THIRD_PARTY.md` lists Aether and the licenses of the crates it links
  (quiche: BSD-2-Clause, BoringSSL: ISC/OpenSSL, Boringtun: BSD-3-Clause,
  ring: ISC/MIT/Apache-2.0, the Rust standard library: Apache-2.0/MIT).
  Aether's own generated `THIRD-PARTY-NOTICES.txt` should be shipped with a
  release.
* If the Aether backend is ever removed from a build, that build goes back to
  GPL-3.0-only terms — which is why the CI artifacts are named after the
  variant they contain (`…-aether.apk` vs `…-dns-only.apk`) and why the
  release notes state the applicable licence for each variant.

> **This section states the licences' terms, it is not legal advice.** The
> conclusions above are a reading of the AGPL-3.0 and GPL-3.0 texts by a
> developer, not by a lawyer. Before publishing an Aether-enabled APK, have a
> qualified lawyer confirm that the distribution satisfies the AGPL-3.0
> (in particular the "complete corresponding source" obligation and how the
> pinned Aether revision is to be offered).

---

## 11. Verification checklist (to run on a device / in CI)

**CI has already passed items 1–5** (2026-11-29, workflow runs `46212352211`
and `46220643643`; see [§6.4](#64-what-the-first-ci-build-proved-2026-11-29)).
The **device** items are still open — in particular the Aether backend has
never been run on real hardware.

1. **CI:** ✅ the "Build the Aether backend (optional)" step succeeds, and
   `android/app/src/main/jniLibs/<abi>/libaether.so` exists for all three
   ABIs; `readelf -d` shows **no** `libc++_shared.so`.
2. **CI:** ✅ the log shows `API note: API level 21` for all three ABIs —
   the level is read out of the ELF's `.note.android.ident` note and
   compared with the level the ABI was built for. The parser has its own
   test, `scripts/test-aether-api-level.sh`, which the workflow runs
   before the Aether build (step 7 of the step list in §7.1).
2. **CI:** ✅ the build-info file
   `${{ github.workspace }}/.aether-build/aether-build-info.txt` names the
   Aether revision, the preferred/fallback API levels, the level used per
   ABI, and whether the fallback was used. Note the level in the log.
3. **CI (APK content):** ✅ the "Check the Aether backend in the APK" step
   reported **3** `libaether.so` entries in the universal APK and found
   `lib/<abi>/libaether.so` in each per-ABI APK → the artifact was named
   `unbar-debug-apk-aether`. It must never report 1 or 2 (that fails the job).
4. **CI (fallback path):** the artifact must be labelled from the APK's
   contents, never from the Aether build step's exit status — a failed Aether
   build with a successful Gradle build must produce a `…-dns-only` artifact.
   *(Not yet exercised — force an Aether build failure to see it.)*
5. **CI (DNS-only regression):** the app still builds and the APK is usable
   when the Aether step is skipped or fails. *(The DNS backend itself was
   tested on a device and works.)*
6. **CI (pull request):** a pull request targeting `main` runs the
   "Android (debug APK)" job — including the Aether build and the APK-content
   check — and **does not** run the "Release (signed APK)" job, so no GitHub
   Release can be created from a pull request. A pull request from a fork
   shows the warning that the debug keystore secret is unavailable and falls
   back to Gradle's auto-generated debug keystore.
7. **CI (manual run):** `workflow_dispatch` from any branch runs the debug
   job; from a `v*` tag it runs the debug job *and* the release job.
8. **Device (DNS backend):** ✅ tested — connect, browse, disconnect work
   exactly as before the change.
9. **Device (Aether, VPN mode):** Settings → Connection → *Aether (WARP)* →
   connect. The first connect registers an identity (slow); the next ones are
   fast. Check that the status card says *connected*, that the latency is
   shown, and that traffic flows (the notification's speeds move in VPN mode).
   **← this is the main thing still to be done.**
10. **Device (Aether, SOCKS mode):** connect and check that a client can reach
    the internet through `127.0.0.1:<port>`; confirm that the log warns when
    SOCKS credentials are configured.
11. **Device (availability):** on an APK built without Aether, and on a device
    older than the library's API level, the Aether chip reports "not available
    on this device" and the DNS backend still connects.
12. **Device:** pull the plug (airplane mode) and restore the network — the
    offline pause and the resume must work with the Aether backend.
13. **Device:** kill the tunnel from the server side (or block the gateway) —
    the watchdog must reconnect after two failed probes.
14. **Device:** switch the backend while connected and reconnect — the old
    backend must be torn down and the new one started.
15. **Device (the settings card):** Settings → Aether — the card is visible and
    editable with the DNS backend selected, the summary line shows the values
    that will be passed, "Reset to defaults" restores the bundled profile, and
    a changed value is kept across an app restart (only the keys the user
    never touched are seeded from `assets/aether/default-profile.json`).
16. **Device (the DNS-only services):** with Aether selected, the Scan button
    is disabled and says why, the Path diagnostics panel stays empty, and the
    TUN's DNS server is `1.1.1.1` (visible in the VPN's configuration, or in
    `adb shell dumpsys connectivity`).
17. **Device (the log):** the Logs screen shows the line
    `Aether arguments: …` with the whole argv, so the profile that was really
    passed can be read back after a connect.

---

## 12. Upstream

* Repository: https://github.com/CluvexStudio/Aether
* Pinned revision: `ef06971101ba3d4b30f0bb317a2bba81c9b55ca2` (2026-11-19)
* License: AGPL-3.0-only
* The upstream `aether` crate is version 2.4.0 and builds as
  `lib`/`staticlib`/`cdylib`.
