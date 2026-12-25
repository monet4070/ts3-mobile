#!/usr/bin/env bash
set -euo pipefail

# Rebuilds and syncs both native XCFrameworks (Ts3CoreFFI + Opus 1.6.1) and
# generated UniFFI Swift bindings into ios/.build-artifacts and Ts3CoreBindings.

IOS_DIR="$(cd "$(dirname "$0")/.." && pwd)"
REPO_ROOT="$(cd "$IOS_DIR/.." && pwd)"
ARTIFACTS_DIR="$IOS_DIR/.build-artifacts"
BINDINGS_DIR="$IOS_DIR/Sources/Ts3CoreBindings"

skip_rust_build=false
case "${1:-}" in
  --skip-rust-build)
    skip_rust_build=true
    ;;
  "")
    ;;
  *)
    echo "Usage: $0 [--skip-rust-build]" >&2
    exit 2
    ;;
esac

mkdir -p "$ARTIFACTS_DIR" "$BINDINGS_DIR"

RUST_DIST="$REPO_ROOT/rust/target/ios-dist"
if [[ "$skip_rust_build" == "true" ]]; then
  if [[ ! -d "$RUST_DIST/Ts3CoreFFI.xcframework" || ! -f "$RUST_DIST/swift/ts3_ffi.swift" ]]; then
    echo "ERROR: --skip-rust-build requires $RUST_DIST/Ts3CoreFFI.xcframework and $RUST_DIST/swift/ts3_ffi.swift" >&2
    exit 1
  fi
  echo "==> [1/3] Reusing existing 3-slice Ts3CoreFFI.xcframework (--skip-rust-build)"
else
  echo "==> [1/3] Building 3-slice Ts3CoreFFI.xcframework"
  "$REPO_ROOT/rust/scripts/build-ios-xcframework.sh"
fi

echo "==> [2/3] Syncing Ts3CoreFFI.xcframework and Swift bindings"
rm -rf "$ARTIFACTS_DIR/Ts3CoreFFI.xcframework"
cp -R "$RUST_DIST/Ts3CoreFFI.xcframework" "$ARTIFACTS_DIR/Ts3CoreFFI.xcframework"
cp "$RUST_DIST/swift/ts3_ffi.swift" "$BINDINGS_DIR/ts3_ffi.swift"

echo "==> [3/3] Building 3-slice Opus.xcframework (libopus 1.6.1)"
"$IOS_DIR/scripts/build-opus-xcframework.sh" "$ARTIFACTS_DIR"

echo "==> All iOS/macOS native artifacts synced to $ARTIFACTS_DIR"
