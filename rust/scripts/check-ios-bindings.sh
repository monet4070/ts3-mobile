#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
dist="${1:-$root/target/ios-dist}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

check_target() {
  local sdk="$1" triple="$2" slice="$dist/Ts3CoreFFI.xcframework/$3"
  local args=(
    -swift-version 6 -parse-as-library
    -sdk "$(xcrun --sdk "$sdk" --show-sdk-path)" -target "$triple"
    -I "$slice/Headers"
    "$dist/swift/ts3_ffi.swift" "$root"/crates/ts3-ffi/tests/swift/*.swift
  )
  xcrun --sdk "$sdk" swiftc -typecheck "${args[@]}"
  xcrun --sdk "$sdk" swiftc "${args[@]}" "$slice/libts3_ffi.a" -o "$work/$sdk"
  echo "Swift 6 type check and link passed for $triple"
}

check_target iphoneos arm64-apple-ios16.0 ios-arm64
check_target iphonesimulator arm64-apple-ios16.0-simulator ios-arm64-simulator
