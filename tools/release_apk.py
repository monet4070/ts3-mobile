"""Android build-tool checks for the release packager."""

import re
import subprocess
from pathlib import Path

from apk_signing import apk_certificate_sha256
from audio_build_config import build_tools

OFFICIAL_APPLICATION_ID = "io.github.ts3mobile.app"
COMMUNITY_RELEASE_CERT_SHA256 = "e239102412f17ddd1909bd323b3825831b153fec4602ec00abb359da7d8be592"
EXPECTED_ABIS = ("arm64-v8a", "armeabi-v7a", "x86", "x86_64")

PACKAGE_PATTERN = re.compile(r"^package:\s+name='([^']+)'\s+versionCode='(\d+)'\s+versionName='([^']+)'")
SDK_PATTERN = re.compile(r"^sdkVersion:'(\d+)'$")
TARGET_SDK_PATTERN = re.compile(r"^targetSdkVersion:'(\d+)'$")
NATIVE_CODE_PATTERN = re.compile(r"^native-code:\s+(.+)$")


def parse_badging(report):
    package_name = None
    version_code = None
    version_name = None
    min_sdk = None
    target_sdk = None
    debuggable = False
    abis = []

    for raw_line in report.splitlines():
        line = raw_line.strip()
        package_match = PACKAGE_PATTERN.match(line)
        if package_match:
            package_name = package_match.group(1)
            version_code = int(package_match.group(2))
            version_name = package_match.group(3)
            continue
        sdk_match = SDK_PATTERN.match(line)
        if sdk_match:
            min_sdk = int(sdk_match.group(1))
            continue
        target_match = TARGET_SDK_PATTERN.match(line)
        if target_match:
            target_sdk = int(target_match.group(1))
            continue
        if line == "application-debuggable":
            debuggable = True
            continue
        native_match = NATIVE_CODE_PATTERN.match(line)
        if native_match:
            abis.extend(re.findall(r"'([^']+)'", native_match.group(1)))

    if package_name is None or version_code is None or version_name is None:
        raise RuntimeError("Missing package header in aapt dump badging output")
    if min_sdk is None or target_sdk is None:
        raise RuntimeError("Missing sdkVersion or targetSdkVersion in aapt dump badging output")

    return {
        "package_name": package_name,
        "version_code": version_code,
        "version_name": version_name,
        "min_sdk": min_sdk,
        "target_sdk": target_sdk,
        "debuggable": debuggable,
        "abis": abis,
    }


def validate_release_badging(badging, config):
    if badging["package_name"] != OFFICIAL_APPLICATION_ID or config["applicationId"] != OFFICIAL_APPLICATION_ID:
        raise RuntimeError(
            f"Expected official applicationId '{OFFICIAL_APPLICATION_ID}', got '{badging['package_name']}'"
        )
    if badging["version_code"] != config["versionCode"]:
        raise RuntimeError(
            f"APK versionCode {badging['version_code']} does not match Gradle {config['versionCode']}"
        )
    if badging["version_name"] != config["versionName"]:
        raise RuntimeError(
            f"APK versionName '{badging['version_name']}' does not match Gradle '{config['versionName']}'"
        )
    if badging["min_sdk"] != config["minSdk"]:
        raise RuntimeError(f"APK minSdk {badging['min_sdk']} does not match Gradle {config['minSdk']}")
    if badging["target_sdk"] != config["targetSdk"]:
        raise RuntimeError(f"APK targetSdk {badging['target_sdk']} does not match Gradle {config['targetSdk']}")
    if badging["debuggable"]:
        raise RuntimeError("Release APK must not be debuggable")
    if set(badging["abis"]) != set(EXPECTED_ABIS):
        raise RuntimeError(
            f"Release APK ABIs {sorted(badging['abis'])} do not match required {list(EXPECTED_ABIS)}"
        )


def _select_tool(tools_dir, names):
    for name in names:
        candidate = tools_dir / name
        if candidate.is_file():
            return candidate
    raise RuntimeError(f"Required Android build-tool ({' / '.join(names)}) missing under {tools_dir}")


def resolve_build_tools_dir(sdk, version=None):
    if version:
        candidate = Path(sdk) / "build-tools" / version
        if not candidate.is_dir():
            raise RuntimeError(
                f"Requested Android build-tools '{version}' is missing under {Path(sdk) / 'build-tools'}"
            )
        return candidate
    return build_tools(Path(sdk))


def _check_apk(aapt, apk, config):
    report = subprocess.check_output([str(aapt), "dump", "badging", str(apk)], text=True)
    validate_release_badging(parse_badging(report), config)


def sign_and_verify(tools_dir, config, unsigned_apk, signed_apk, keystore, key_alias, expected_cert):
    zipalign = _select_tool(tools_dir, ("zipalign", "zipalign.exe"))
    apksigner = _select_tool(tools_dir, ("apksigner", "apksigner.bat"))
    aapt = _select_tool(tools_dir, ("aapt", "aapt.exe", "aapt2", "aapt2.exe"))

    # Validate the exact private copy passed to apksigner, then verify its signed output again.
    aligned_apk = signed_apk.with_name("aligned-unsigned.apk")
    subprocess.run([str(zipalign), "-P", "16", "-f", "4", str(unsigned_apk), str(aligned_apk)], check=True)
    _check_apk(aapt, aligned_apk, config)
    sign_proc = subprocess.run(
        [
            str(apksigner),
            "sign",
            "--ks",
            str(keystore),
            "--ks-key-alias",
            key_alias,
            "--ks-pass",
            "env:TS3_SIGNING_STORE_PASSWORD",
            "--key-pass",
            "env:TS3_SIGNING_KEY_PASSWORD",
            "--out",
            str(signed_apk),
            str(aligned_apk),
        ],
        capture_output=True,
        check=False,
    )
    if sign_proc.returncode != 0:
        raise RuntimeError(f"apksigner sign failed with exit code {sign_proc.returncode}")

    subprocess.run([str(zipalign), "-c", "-P", "16", "4", str(signed_apk)], check=True)
    verify_out = subprocess.check_output(
        [str(apksigner), "verify", "--verbose", "--print-certs", str(signed_apk)], text=True
    )
    actual_cert = apk_certificate_sha256(verify_out)
    if actual_cert != expected_cert:
        raise RuntimeError(
            f"Signed APK certificate SHA-256 '{actual_cert}' does not match expected '{expected_cert}'"
        )
    _check_apk(aapt, signed_apk, config)
    return actual_cert
