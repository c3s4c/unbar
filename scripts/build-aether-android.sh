#!/usr/bin/env bash
#
# Build the optional Aether backend (libaether.so) for Android.
#
# Aether (https://github.com/CluvexStudio/Aether, AGPL-3.0-only) is a
# Rust userspace Cloudflare-WARP client. Unbar uses it as an optional
# data-plane backend: Aether opens the WARP tunnel and exposes it as
# a local SOCKS5 proxy, and Unbar's own hev-socks5-tunnel bridges the
# Android TUN to that proxy. This script builds Aether's cdylib
# (libaether.so) for the three ABIs Unbar ships; the JNI shim
# (android/app/src/main/cpp/aether_jni.c) is built by ndk-build from
# Android.mk. The shim does NOT link against the library this script
# produces: it opens it with dlopen() at runtime, so the app's native
# build never depends on it (see AETHER_INTEGRATION.md, section 4.2).
#
# The library is NEVER committed: it lands in
# android/app/src/main/jniLibs/<abi>/, which is git-ignored, and CI
# builds it before Gradle runs. That directory is the standard AGP
# jniLibs source set, so Gradle packages the library into the APK
# automatically (one library per ABI split).
#
# Usage (from the repository root):
#
#   ANDROID_NDK_HOME=/path/to/ndk scripts/build-aether-android.sh
#
# Environment:
#   AETHER_REPO        upstream git URL      (default: the GitHub repo)
#   AETHER_COMMIT      pinned revision      (default: ef06971101ba3d4b30f0bb317a2bba81c9b55ca2)
#   AETHER_API_LEVEL   preferred API level   (default: 21 — the app's own
#                      minSdk, so the library matches the APK exactly and
#                      the Aether backend works on every device Unbar
#                      supports)
#   AETHER_API_LEVEL_FALLBACK
#                      API level used when the preferred one does not
#                      compile (default: 29 — the level upstream Aether
#                      itself uses for its Android builds). A library
#                      built for API 29 only loads on Android 10+.
#   AETHER_ABIS        ABIs to build        (default: "arm64-v8a armeabi-v7a x86_64")
#   AETHER_OUT_DIR     output directory     (default: <repo>/android/app/src/main/jniLibs)
#   AETHER_WORK_DIR    scratch directory    (default: $RUNNER_TEMP/aether-build)
#   AETHER_BUILD_INFO  build info file      (default: $AETHER_WORK_DIR/aether-build-info.txt)
#   ANDROID_NDK_HOME   NDK root             (required; falls back to
#                      $ANDROID_HOME/ndk/<AETHER_NDK_VERSION>)
#   AETHER_NDK_VERSION NDK version to look for under $ANDROID_HOME/ndk
#
# The build follows Aether's own Android recipe (its .github/workflows/
# release.yml): cargo-ndk + the NDK, with BoringSSL's C++ runtime
# linked statically (BORING_BSSL_RUST_CPPLIB_*="static:-bundle=c++")
# so the result has no libc++_shared.so dependency. The `tor` feature
# is deliberately NOT enabled: Unbar only needs the WARP client.
#
# Every ABI is built with its own cargo target directory per API level
# (target-api<level>), so a retry at the fallback level can never pick
# up objects that were compiled for the other level.
#
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

AETHER_REPO="${AETHER_REPO:-https://github.com/CluvexStudio/Aether.git}"
AETHER_COMMIT="${AETHER_COMMIT:-ef06971101ba3d4b30f0bb317a2bba81c9b55ca2}"
AETHER_API_LEVEL="${AETHER_API_LEVEL:-21}"
AETHER_API_LEVEL_FALLBACK="${AETHER_API_LEVEL_FALLBACK:-29}"
AETHER_NDK_VERSION="${AETHER_NDK_VERSION:-27.2.12479018}"
AETHER_ABIS="${AETHER_ABIS:-arm64-v8a armeabi-v7a x86_64}"
AETHER_OUT_DIR="${AETHER_OUT_DIR:-$ROOT_DIR/android/app/src/main/jniLibs}"
AETHER_WORK_DIR="${AETHER_WORK_DIR:-${RUNNER_TEMP:-$PWD/.aether-build}}"
AETHER_BUILD_INFO="${AETHER_BUILD_INFO:-$AETHER_WORK_DIR/aether-build-info.txt}"

log() { printf '\n[aether] %s\n' "$*"; }
fail() { printf '\n[aether] ERROR: %s\n' "$*" >&2; exit 1; }

# ------------------------------------------------------------------
# Android API level
# ------------------------------------------------------------------
#
# Reads the API level out of the `.note.android.ident` note of an ELF
# file, given the output of `readelf -n` (or `llvm-readelf -n`), and
# prints it as a decimal number. Prints nothing when the note is
# missing or cannot be understood.
#
# Neither tool pretty-prints this note: GNU binutils has no support
# for it at all (it prints "Unknown note type"), and the NDK's
# llvm-readelf only has a pretty form for the *memtag* note. Both
# print the note's descriptor as raw bytes instead:
#
#   Displaying notes found in: .note.android.ident
#     Owner                Data size  Description
#     Android              0x00000040  Unknown note type: (0x00000001)
#         description data: 15 00 00 00 63 00 00 00 ...
#
# The descriptor starts with the API level as a 32-bit little-endian
# integer, so the first byte is the level (Android API levels are far
# below 256) and the next three must be zero.
#
# The note sections are separated by an empty line, so the section
# block ends there; only the Android ident note is looked at, and the
# other note sections (the GNU build-id, for instance) are skipped.
android_api_level_from_notes() {
  local notes="$1"
  local section hex

  section="$(printf '%s\n' "$notes" \
    | sed -n '/Displaying notes found in: \.note\.android\.ident/,/^$/p')"

  hex="$(printf '%s\n' "$section" \
    | sed -n 's/.*description data: \([0-9a-fA-F][0-9a-fA-F]\) 00 00 00.*/\1/p' \
    | sed -n '1p')"

  [ -n "$hex" ] || return 0
  printf '%d' "0x$hex"
}

# ------------------------------------------------------------------
# Toolchain
# ------------------------------------------------------------------
need() {
  command -v "$1" >/dev/null 2>&1 || fail "$1 is required but not installed"
}

need git
need cargo
need rustup
need cmake
need readelf

if ! command -v cargo-ndk >/dev/null 2>&1 && ! cargo ndk --version >/dev/null 2>&1; then
  log "installing cargo-ndk"
  cargo install cargo-ndk --locked
fi

# bindgen (used by boring-sys for the BoringSSL bindings) needs
# libclang. The Ubuntu runner image ships clang, but not always the
# shared library bindgen looks for.
if ! (llvm-config --version >/dev/null 2>&1 || ls /usr/lib/llvm-*/lib/libclang.so* >/dev/null 2>&1); then
  log "libclang was not found; try: sudo apt-get install -y libclang-dev"
  fail "libclang (needed by boring-sys' bindgen) is missing"
fi

NDK_HOME="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [ -z "$NDK_HOME" ] && [ -n "${ANDROID_HOME:-}" ]; then
  if [ -d "$ANDROID_HOME/ndk/$AETHER_NDK_VERSION" ]; then
    NDK_HOME="$ANDROID_HOME/ndk/$AETHER_NDK_VERSION"
  fi
fi
[ -n "$NDK_HOME" ] || fail "ANDROID_NDK_HOME is not set (and no $ANDROID_HOME/ndk/$AETHER_NDK_VERSION was found)"
[ -d "$NDK_HOME" ] || fail "the NDK directory $NDK_HOME does not exist"
export ANDROID_NDK_HOME="$NDK_HOME"
export ANDROID_NDK_ROOT="$NDK_HOME"
log "NDK: $ANDROID_NDK_HOME"

# The NDK ships llvm-readelf, which understands Android's own ELF note
# (.note.android.ident) and prints "Android API level: <n>". GNU
# binutils' readelf prints the same note as an unknown type, so the
# level cannot be grepped out of its output — see the verification
# section below.
LLVM_READELF=""
for candidate in "$NDK_HOME"/toolchains/llvm/prebuilt/*/bin/llvm-readelf; do
  if [ -x "$candidate" ]; then
    LLVM_READELF="$candidate"
    break
  fi
done
[ -n "$LLVM_READELF" ] && log "llvm-readelf: $LLVM_READELF"

# ------------------------------------------------------------------
# Source (pinned revision, fetched shallow)
# ------------------------------------------------------------------
SRC_DIR="$AETHER_WORK_DIR/aether"
mkdir -p "$AETHER_WORK_DIR"
if [ ! -d "$SRC_DIR/.git" ]; then
  log "fetching Aether $AETHER_COMMIT"
  rm -rf "$SRC_DIR"
  git init -q "$SRC_DIR"
  git -C "$SRC_DIR" remote add origin "$AETHER_REPO"
  git -C "$SRC_DIR" fetch -q --depth 1 origin "$AETHER_COMMIT"
  git -C "$SRC_DIR" checkout -q FETCH_HEAD
else
  log "reusing the fetched Aether checkout in $SRC_DIR"
fi
log "Aether revision: $(git -C "$SRC_DIR" rev-parse HEAD)"

# The crate lives in aether/ and refers to quiche through a path
# dependency (../quiche/quiche), so the whole repository is needed —
# the checkout above keeps it.
CRATE_DIR="$SRC_DIR/aether"
[ -f "$CRATE_DIR/Cargo.toml" ] || fail "aether/Cargo.toml was not found in $SRC_DIR"

# ------------------------------------------------------------------
# Rust targets
# ------------------------------------------------------------------
triple_for_abi() {
  case "$1" in
    arm64-v8a) echo "aarch64-linux-android" ;;
    armeabi-v7a) echo "armv7-linux-androideabi" ;;
    x86_64) echo "x86_64-linux-android" ;;
    x86) echo "i686-linux-android" ;;
    *) fail "unknown ABI: $1" ;;
  esac
}

for abi in $AETHER_ABIS; do
  triple="$(triple_for_abi "$abi")"
  log "adding the Rust target $triple"
  rustup target add "$triple"
done

# 16 KB page sizes (Android 15+): the LOAD segments must be aligned
# to 16 KB, like the hev bridge's own libraries.
export RUSTFLAGS="${RUSTFLAGS:-} -C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,-z,common-page-size=16384"

# ------------------------------------------------------------------
# Build
# ------------------------------------------------------------------
# build_abi <abi> <api-level>
#
# Builds one ABI at one API level and copies the library into the
# jniLibs directory. Returns non-zero when the build fails, so the
# caller can retry with the fallback API level.
build_abi() {
  local abi="$1"
  local level="$2"
  local triple under lib out_dir
  triple="$(triple_for_abi "$abi")"
  under="$(echo "$triple" | tr '-' '_')"

  log "building Aether for $abi (API $level)"
  # BoringSSL's C++ runtime is linked statically into the library, so
  # the APK does not have to ship libc++_shared.so (the same recipe
  # Aether's own Android release job uses).
  export "BORING_BSSL_RUST_CPPLIB_${under}=static:-bundle=c++"

  # One cargo-ndk invocation per ABI: the BoringSSL C++ setting above
  # is per target triple. Only the library target is built (--lib): the
  # cdylib (libaether.so) is what the app loads, the standalone binary
  # is not needed.
  #
  # A separate target directory per API level keeps a retry at the
  # other level from reusing objects that were compiled for this one.
  # The status is checked explicitly: a failing cargo run must not be
  # mistaken for a successful build that reused an older artifact.
  if ! ( cd "$CRATE_DIR" && \
    CARGO_TARGET_DIR="$CRATE_DIR/target-api$level" \
    cargo ndk -t "$abi" --platform "$level" build --release --lib ); then
    log "the cargo build for $abi at API $level failed"
    return 1
  fi

  lib="$CRATE_DIR/target-api$level/$triple/release/libaether.so"
  [ -f "$lib" ] || return 1

  out_dir="$AETHER_OUT_DIR/$abi"
  mkdir -p "$out_dir"
  cp "$lib" "$out_dir/libaether.so"
  log "wrote $out_dir/libaether.so ($(stat -c %s "$out_dir/libaether.so" 2>/dev/null || echo '?') bytes)"
  return 0
}

built=0
used_fallback=0
: > "$AETHER_BUILD_INFO"
{
  echo "aether_commit=$(git -C "$SRC_DIR" rev-parse HEAD)"
  echo "aether_preferred_api_level=$AETHER_API_LEVEL"
  echo "aether_fallback_api_level=$AETHER_API_LEVEL_FALLBACK"
} >> "$AETHER_BUILD_INFO"

for abi in $AETHER_ABIS; do
  level="$AETHER_API_LEVEL"
  if ! build_abi "$abi" "$level"; then
    if [ "$AETHER_API_LEVEL_FALLBACK" = "$AETHER_API_LEVEL" ]; then
      fail "Aether does not build for $abi at API $level"
    fi
    log "WARNING: Aether does not build for $abi at API $level; retrying with API $AETHER_API_LEVEL_FALLBACK"
    level="$AETHER_API_LEVEL_FALLBACK"
    build_abi "$abi" "$level" || fail "Aether does not build for $abi at API $level either"
    used_fallback=1
  fi
  echo "abi_$abi=$level" >> "$AETHER_BUILD_INFO"
  built=$((built + 1))
done

[ "$built" -gt 0 ] || fail "no ABI was built"

# ------------------------------------------------------------------
# Verification
# ------------------------------------------------------------------
for abi in $AETHER_ABIS; do
  triple="$(triple_for_abi "$abi")"
  lib="$AETHER_OUT_DIR/$abi/libaether.so"
  [ -f "$lib" ] || fail "$lib is missing"
  level="$(sed -n "s/^abi_$abi=//p" "$AETHER_BUILD_INFO")"

  # The dynamic symbol table is captured once and then searched in the
  # shell. Piping readelf straight into `grep -q` would be racy: grep
  # exits at the first match, readelf gets SIGPIPE, and `set -o
  # pipefail` would turn that into a spurious failure.
  log "checking the exported FFI symbols of $abi"
  dynsyms="$(readelf -W --dyn-syms "$lib")"
  for symbol in aether_version aether_core_start aether_job_poll \
                aether_job_cancel aether_job_free aether_string_free; do
    case "$dynsyms" in
      *"$symbol"*) : ;;
      *) fail "$lib does not export $symbol" ;;
    esac
  done

  needed="$(readelf -d "$lib" | sed -n 's/.*(NEEDED).*\[\(.*\)\]/\1/p' | tr '\n' ' ')"
  log "$abi NEEDED: $needed"
  if echo "$needed" | grep -q 'libc++_shared.so'; then
    # The static C++ link did not take. Ship the NDK's runtime
    # instead of failing: it is the same library the NDK's own
    # toolchain produces, and the app has no other libc++.
    libcxx_dir=""
    for host in "$NDK_HOME"/toolchains/llvm/prebuilt/*/sysroot/usr/lib; do
      if [ -f "$host/$triple/libc++_shared.so" ]; then
        libcxx_dir="$host/$triple"
        break
      fi
    done
    if [ -n "$libcxx_dir" ]; then
      log "copying libc++_shared.so for $abi (the static C++ link did not take)"
      cp "$libcxx_dir/libc++_shared.so" "$AETHER_OUT_DIR/$abi/libc++_shared.so"
    else
      fail "$abi needs libc++_shared.so, but it was not found in the NDK for $triple"
    fi
  fi

  align="$(readelf -lW "$lib" | awk '/LOAD/ {print $NF}' | sort -u | tr '\n' ' ')"
  log "$abi LOAD alignment: $align"
  case "$align" in
    *0x4000*) : ;;
    *) log "WARNING: $abi is not aligned to a 16 KB page size (expected 0x4000)" ;;
  esac

  # The library's Android API level, as recorded in the ELF's
  # .note.android.ident section. It must match the level this ABI was
  # built for.
  #
  # The note output is read into a variable first: `readelf | grep |
  # head` would let grep die from SIGPIPE under `set -o pipefail` and
  # lose the note.
  api_level=""
  api_notes=""
  if [ -n "$LLVM_READELF" ]; then
    api_notes="$("$LLVM_READELF" -n "$lib" 2>/dev/null || true)"
  fi
  if [ -z "$api_notes" ]; then
    # The NDK's llvm-readelf is preferred, but GNU readelf prints the
    # same raw descriptor bytes and is used when it is not available.
    api_notes="$(readelf -n "$lib" 2>/dev/null || true)"
  fi

  api_level="$(android_api_level_from_notes "$api_notes")"

  if [ -z "$api_level" ]; then
    # The note could not be read. The build level is still known
    # (cargo-ndk was given --platform "$level"), but the library is not
    # shipped unverified: it is removed from the jniLibs directory and
    # the step fails. The step is continue-on-error, so the job goes on
    # and builds the DNS-only app — the APK check then labels the
    # artifact "-dns-only". Shipping an Aether-labelled APK whose API
    # level was never confirmed is exactly what must not happen.
    rm -f "$AETHER_OUT_DIR/$abi/libaether.so"
    fail "$abi: the API level in .note.android.ident could not be read (expected $level); the library was removed from $AETHER_OUT_DIR so it cannot be packaged"
  fi

  if [ -z "$api_level" ]; then
    # The note could not be read. The build level is still known
    # (cargo-ndk was given --platform "$level"), but the library is not
    # shipped unverified: it is removed from the jniLibs directory and
    # the step fails. The step is continue-on-error, so the job goes on
    # and builds the DNS-only app — the APK check then labels the
    # artifact "-dns-only". Shipping an Aether-labelled APK whose API
    # level was never confirmed is exactly what must not happen.
    rm -f "$AETHER_OUT_DIR/$abi/libaether.so"
    fail "$abi: the API level in .note.android.ident could not be read (expected $level); the library was removed from $AETHER_OUT_DIR so it cannot be packaged"
  fi

  log "$abi API note: API level $api_level"
  if [ "$api_level" != "$level" ]; then
    # A library built for another API level cannot load on every
    # device the APK supports. It is removed from the jniLibs
    # directory so that it can never reach the APK (the APK check in
    # the workflow then sees fewer than three entries and fails the
    # job, instead of publishing a mislabelled Aether APK), and the
    # build is aborted.
    rm -f "$AETHER_OUT_DIR/$abi/libaether.so"
    fail "$abi was built for API $api_level, not $level — the library was removed from $AETHER_OUT_DIR so it cannot be packaged (see AETHER_INTEGRATION.md, section 6.3)"
  fi
done

if [ "$used_fallback" -eq 1 ]; then
  echo "aether_used_fallback_api_level=1" >> "$AETHER_BUILD_INFO"
  log "WARNING: at least one ABI was built for API $AETHER_API_LEVEL_FALLBACK instead of $AETHER_API_LEVEL."
  log "WARNING: the Aether backend will only load on Android 10 (API 29) and newer on those ABIs."
else
  echo "aether_used_fallback_api_level=0" >> "$AETHER_BUILD_INFO"
fi

log "Aether backend built for: $AETHER_ABIS"
log "output: $AETHER_OUT_DIR"
log "build info: $AETHER_BUILD_INFO"
