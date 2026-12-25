#!/usr/bin/env bash
set -euo pipefail

# Builds Ts3CoreFFI.xcframework and generates Swift bindings for iOS, iPadOS, and
# Apple Silicon macOS (device arm64 + simulator arm64 + macOS arm64 for `swift test`).

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
OUT_DIR="${1:-$ROOT_DIR/target/ios-dist}"
SWIFT_DIR="$OUT_DIR/swift"
XCFRAMEWORK="$OUT_DIR/Ts3CoreFFI.xcframework"

cd "$ROOT_DIR"

echo "==> Ensuring Apple Rust targets are installed"
rustup target add aarch64-apple-ios aarch64-apple-ios-sim aarch64-apple-darwin

echo "==> Building ts3-ffi for iOS device (aarch64-apple-ios)"
cargo build --locked --release -p ts3-ffi --target aarch64-apple-ios

echo "==> Building ts3-ffi for iOS simulator (aarch64-apple-ios-sim)"
cargo build --locked --release -p ts3-ffi --target aarch64-apple-ios-sim

echo "==> Building ts3-ffi for macOS (aarch64-apple-darwin)"
cargo build --locked --release -p ts3-ffi --target aarch64-apple-darwin

echo "==> Generating Swift UniFFI bindings"
rm -rf "$SWIFT_DIR" "$XCFRAMEWORK"
mkdir -p "$SWIFT_DIR"

cargo run --locked -p ts3-ffi --features bindgen-cli --bin uniffi-bindgen -- generate \
  --library "$ROOT_DIR/target/aarch64-apple-ios-sim/release/libts3_ffi.a" \
  --language swift \
  --out-dir "$SWIFT_DIR"

python3 "$ROOT_DIR/scripts/enable-swift-cancellation.py" "$SWIFT_DIR/ts3_ffi.swift"

# Organize C header & modulemap for xcodebuild -create-xcframework
HEADERS_DIR="$OUT_DIR/headers"
rm -rf "$HEADERS_DIR"
mkdir -p "$HEADERS_DIR"
mv "$SWIFT_DIR"/*.h "$HEADERS_DIR/"
mv "$SWIFT_DIR"/*.modulemap "$HEADERS_DIR/module.modulemap"

echo "==> Packaging $XCFRAMEWORK"
xcodebuild -create-xcframework \
  -library "$ROOT_DIR/target/aarch64-apple-ios/release/libts3_ffi.a" \
  -headers "$HEADERS_DIR" \
  -library "$ROOT_DIR/target/aarch64-apple-ios-sim/release/libts3_ffi.a" \
  -headers "$HEADERS_DIR" \
  -library "$ROOT_DIR/target/aarch64-apple-darwin/release/libts3_ffi.a" \
  -headers "$HEADERS_DIR" \
  -output "$XCFRAMEWORK"

echo "==> Done!"
echo "    Swift source: $SWIFT_DIR"
echo "    XCFramework:  $XCFRAMEWORK"
