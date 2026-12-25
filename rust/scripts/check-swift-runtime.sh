#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
dist="$PWD/target/ios-dist"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

cargo build --locked -p ts3-ffi
xcrun --sdk macosx swiftc -swift-version 6 -parse-as-library \
  -I "$dist/headers" "$dist/swift/ts3_ffi.swift" \
  crates/ts3-ffi/tests/swift/*.swift target/debug/libts3_ffi.a -o "$work/smoke"

if [[ $# == 0 ]]; then
  TS3_SWIFT_SMOKE="$work/smoke" cargo test --locked -p ts3-ffi \
    --test swift_loopback swift_callbacks -- --ignored --nocapture
elif [[ $# == 2 && "$1" == --duplex ]]; then
  "$work/smoke" --duplex "$2"
else
  echo "Usage: $0 [--duplex LOOPBACK_PORT]" >&2
  exit 2
fi
