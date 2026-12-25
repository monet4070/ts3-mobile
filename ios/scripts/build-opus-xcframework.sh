#!/usr/bin/env bash
set -euo pipefail

# Builds pinned libopus 1.6.1 (verified against tools/opus-compat.lock.json) as a
# 3-slice Opus.xcframework (iOS arm64, iOS Simulator arm64, macOS arm64) with
# options matching Android's audio-opus/src/main/cpp/opus-options.cmake.

IOS_DIR="$(cd "$(dirname "$0")/.." && pwd)"
REPO_ROOT="$(cd "$IOS_DIR/.." && pwd)"
LOCK_FILE="$REPO_ROOT/tools/opus-compat.lock.json"
OUT_DIR="${1:-$IOS_DIR/.build-artifacts}"
CACHE_DIR="$OUT_DIR/opus-cache"
WORK_DIR="$(mktemp -d)"
trap 'rm -rf "$WORK_DIR"' EXIT

OPUS_VERSION="1.6.1"
mkdir -p "$OUT_DIR" "$CACHE_DIR"

read -r OPUS_URL OPUS_MIRROR OPUS_SHA256 < <(
  python3 -c '
import json, sys
data = json.load(open(sys.argv[1]))[sys.argv[2]]
print(data["url"], data.get("mirror", ""), data["sha256"])
' "$LOCK_FILE" "$OPUS_VERSION"
)

ARCHIVE="$CACHE_DIR/opus-$OPUS_VERSION.tar.gz"
verify_sha256() {
  local file="$1"
  local actual
  actual="$(shasum -a 256 "$file" | awk "{print \$1}")"
  [[ "$actual" == "$OPUS_SHA256" ]]
}

if [[ ! -f "$ARCHIVE" ]] || ! verify_sha256 "$ARCHIVE"; then
  echo "==> Downloading libopus $OPUS_VERSION"
  rm -f "$ARCHIVE"
  if ! curl -fsSL --retry 2 -o "$ARCHIVE" "$OPUS_URL"; then
    if [[ -n "$OPUS_MIRROR" ]]; then
      echo "==> Primary download failed, trying mirror"
      curl -fsSL --retry 2 -o "$ARCHIVE" "$OPUS_MIRROR"
    else
      exit 1
    fi
  fi
  if ! verify_sha256 "$ARCHIVE"; then
    echo "ERROR: SHA-256 mismatch for $ARCHIVE" >&2
    rm -f "$ARCHIVE"
    exit 1
  fi
fi
echo "==> Verified libopus $OPUS_VERSION SHA-256"

SRC_DIR="$WORK_DIR/opus-$OPUS_VERSION"
tar -xzf "$ARCHIVE" -C "$WORK_DIR"

JOBS="$(sysctl -n hw.ncpu 2>/dev/null || echo 4)"

build_slice() {
  local name="$1"
  local sdk="$2"
  local host="$3"
  local min_flag="$4"

  local sdk_path
  sdk_path="$(xcrun --sdk "$sdk" --show-sdk-path)"
  local cc
  cc="$(xcrun --sdk "$sdk" --find clang)"
  local ar
  ar="$(xcrun --sdk "$sdk" --find ar)"
  local ranlib
  ranlib="$(xcrun --sdk "$sdk" --find ranlib)"

  local build_dir="$WORK_DIR/build-$name"
  local prefix="$WORK_DIR/install-$name"
  mkdir -p "$build_dir" "$prefix"

  echo "==> Building libopus $OPUS_VERSION for $name ($sdk)"
  (
    cd "$build_dir"
    CC="$cc" \
    AR="$ar" \
    RANLIB="$ranlib" \
    CFLAGS="-arch arm64 -isysroot $sdk_path $min_flag -O3 -fPIC" \
    LDFLAGS="-arch arm64 -isysroot $sdk_path $min_flag" \
    "$SRC_DIR/configure" \
      --host="$host" \
      --prefix="$prefix" \
      --disable-shared \
      --enable-static \
      --disable-doc \
      --disable-extra-programs \
      --disable-custom-modes \
      --disable-fixed-point \
      --disable-float-approx \
      --disable-deep-plc \
      --disable-dred \
      --disable-osce \
      --enable-hardening \
      >/dev/null
    make -j"$JOBS" >/dev/null
    make install >/dev/null
  )
}

build_slice "ios" "iphoneos" "aarch64-apple-darwin" "-miphoneos-version-min=16.0"
build_slice "ios-sim" "iphonesimulator" "aarch64-apple-darwin" "-mios-simulator-version-min=16.0"
build_slice "macos" "macosx" "aarch64-apple-darwin" "-mmacosx-version-min=13.0"

# Place headers in a uniquely named subdirectory (`COpus/`) so SwiftPM/Xcode
# does not collide `include/module.modulemap` with `Ts3CoreFFI.xcframework`.
HEADERS_ROOT="$WORK_DIR/headers"
HEADERS_DIR="$HEADERS_ROOT/COpus"
mkdir -p "$HEADERS_DIR"
cp "$WORK_DIR/install-ios/include/opus/"*.h "$HEADERS_DIR/"

cat > "$HEADERS_DIR/ts3_opus_shim.h" <<'EOF'
#ifndef TS3_OPUS_SHIM_H
#define TS3_OPUS_SHIM_H

#include "opus.h"

/* Swift cannot import C variadic macros directly; expose typed inline wrappers
 * matching Android's opus_jni.cpp and opus_receive_jni.cpp configuration. */
static inline int ts3_opus_encoder_configure_voip(OpusEncoder *enc, opus_int32 bitrate) {
    int err = opus_encoder_ctl(enc, OPUS_SET_BITRATE(bitrate));
    if (err != OPUS_OK) return err;
    err = opus_encoder_ctl(enc, OPUS_SET_VBR(1));
    if (err != OPUS_OK) return err;
    err = opus_encoder_ctl(enc, OPUS_SET_VBR_CONSTRAINT(1));
    if (err != OPUS_OK) return err;
    err = opus_encoder_ctl(enc, OPUS_SET_COMPLEXITY(10));
    if (err != OPUS_OK) return err;
    err = opus_encoder_ctl(enc, OPUS_SET_SIGNAL(OPUS_SIGNAL_VOICE));
    if (err != OPUS_OK) return err;
    err = opus_encoder_ctl(enc, OPUS_SET_MAX_BANDWIDTH(OPUS_BANDWIDTH_FULLBAND));
    if (err != OPUS_OK) return err;
    err = opus_encoder_ctl(enc, OPUS_SET_LSB_DEPTH(16));
    if (err != OPUS_OK) return err;
    return OPUS_OK;
}

static inline int ts3_opus_encoder_set_inband_fec(OpusEncoder *enc, int enabled, int packet_loss_perc) {
    int err = opus_encoder_ctl(enc, OPUS_SET_INBAND_FEC(enabled ? 1 : 0));
    if (err != OPUS_OK) return err;
    return opus_encoder_ctl(enc, OPUS_SET_PACKET_LOSS_PERC(packet_loss_perc));
}

static inline int ts3_opus_decoder_reset(OpusDecoder *dec) {
    return opus_decoder_ctl(dec, OPUS_RESET_STATE);
}

#endif /* TS3_OPUS_SHIM_H */
EOF

cat > "$HEADERS_DIR/module.modulemap" <<'EOF'
module COpus {
    header "opus.h"
    header "ts3_opus_shim.h"
    export *
}
EOF

XCFRAMEWORK="$OUT_DIR/Opus.xcframework"
rm -rf "$XCFRAMEWORK"

echo "==> Packaging $XCFRAMEWORK"
xcodebuild -create-xcframework \
  -library "$WORK_DIR/install-ios/lib/libopus.a" \
  -headers "$HEADERS_ROOT" \
  -library "$WORK_DIR/install-ios-sim/lib/libopus.a" \
  -headers "$HEADERS_ROOT" \
  -library "$WORK_DIR/install-macos/lib/libopus.a" \
  -headers "$HEADERS_ROOT" \
  -output "$XCFRAMEWORK"

echo "==> Done! Opus.xcframework ready at $XCFRAMEWORK"
