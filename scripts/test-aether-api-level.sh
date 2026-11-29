#!/usr/bin/env bash
#
# Tests the Android API-level parser used by build-aether-android.sh.
#
# The parser reads the API level out of the `.note.android.ident` note
# of an ELF file. The check is what keeps a library that was built for
# a newer Android than the app supports out of the APK, so it is worth
# testing on its own: the test runs in a second, without an NDK and
# without building anything.
#
# The function is extracted from the build script itself, so the test
# always exercises the shipped code and not a copy of it.
#
# Usage: scripts/test-aether-api-level.sh
#
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BUILD_SCRIPT="$SCRIPT_DIR/build-aether-android.sh"

if [ ! -f "$BUILD_SCRIPT" ]; then
  echo "FAIL: $BUILD_SCRIPT not found" >&2
  exit 1
fi

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

sed -n '/^android_api_level_from_notes() {/,/^}/p' "$BUILD_SCRIPT" > "$WORK/fn.sh"
if [ ! -s "$WORK/fn.sh" ]; then
  echo "FAIL: could not extract android_api_level_from_notes from $BUILD_SCRIPT" >&2
  exit 1
fi
# shellcheck disable=SC1090
. "$WORK/fn.sh"

pass=0
fail=0

check() {
  local name="$1" expected="$2" actual="$3"
  if [ "$actual" = "$expected" ]; then
    echo "PASS  $name  -> '${actual}'"
    pass=$((pass + 1))
  else
    echo "FAIL  $name  expected '${expected}', got '${actual}'"
    fail=$((fail + 1))
  fi
}

# GNU binutils' readelf has no support for the Android ident note: it
# prints it as an unknown note type with the raw descriptor bytes.
gnu21="Displaying notes found in: .note.gnu.build-id
  Owner                Data size 	Description
  GNU                  0x00000014	NT_GNU_BUILD_ID (unique build ID bitstring)
    Build ID: 3a 1b 2c 3d

Displaying notes found in: .note.android.ident
  Owner                Data size 	Description
  Android              0x00000040	Unknown note type: (0x00000001)
    description data: 15 00 00 00 63 00 00 00 72 00 00 00 63 00 00 00"
check "GNU readelf, API 21" "21" "$(android_api_level_from_notes "$gnu21")"

# The NDK's llvm-readelf (LLVM 18) prints the same raw bytes; only the
# *memtag* note has a pretty-printed form.
llvm21="Displaying notes found in: .note.android.ident
  Owner                Data size 	Description
  Android              0x00000040	NT_ANDROID_TYPE_IDENT
    description data: 15 00 00 00 63 00 00 00 72 00 00 00 63 00 00 00"
check "llvm-readelf, API 21" "21" "$(android_api_level_from_notes "$llvm21")"

llvm29="Displaying notes found in: .note.android.ident
  Owner                Data size 	Description
  Android              0x00000040	NT_ANDROID_TYPE_IDENT
    description data: 1d 00 00 00 63 00 00 00 72 00 00 00 63 00 00 00"
check "llvm-readelf, API 29" "29" "$(android_api_level_from_notes "$llvm29")"

# The ident note is the last section, so there is no trailing blank
# line to end the section block.
last="Displaying notes found in: .note.android.ident
  Owner                Data size 	Description
  Android              0x00000040	NT_ANDROID_TYPE_IDENT
    description data: 15 00 00 00 63 00 00 00"
check "ident note is the last section" "21" "$(android_api_level_from_notes "$last")"

# Another note section with a similar descriptor must not be picked up.
other="Displaying notes found in: .note.foo
  Owner                Data size 	Description
  Other                0x00000040	Unknown note type: (0x00000001)
    description data: 15 00 00 00 ff ff ff ff

Displaying notes found in: .note.android.ident
  Owner                Data size 	Description
  Android              0x00000040	NT_ANDROID_TYPE_IDENT
    description data: 1d 00 00 00 63 00 00 00"
check "other note sections are skipped" "29" "$(android_api_level_from_notes "$other")"

noident="Displaying notes found in: .note.gnu.build-id
  Owner                Data size 	Description
  GNU                  0x00000014	NT_GNU_BUILD_ID (unique build ID bitstring)
    Build ID: 3a 1b 2c 3d"
check "no ident note -> empty" "" "$(android_api_level_from_notes "$noident")"

check "empty input -> empty" "" "$(android_api_level_from_notes "")"

# The level is a 32-bit little-endian value; a descriptor whose upper
# bytes are not zero is not a level and must be rejected.
weird="Displaying notes found in: .note.android.ident
  Owner                Data size 	Description
  Android              0x00000040	NT_ANDROID_TYPE_IDENT
    description data: 15 01 00 00 63 00 00 00"
check "non-zero upper bytes -> empty" "" "$(android_api_level_from_notes "$weird")"

echo
echo "passed: $pass   failed: $fail"
[ "$fail" -eq 0 ]
