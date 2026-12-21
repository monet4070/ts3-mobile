"""Align, sign, verify, and package a TS3 Mobile release APK with BUILDINFO.json and SHA256SUMS.txt."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile

from apk_signing import apk_certificate_sha256
from audio_build_config import android_config, build_tools, gradle_value, production_opus_version, require_file


OFFICIAL_APPLICATION_ID = "io.github.ts3mobile.app"
COMMUNITY_RELEASE_CERT_SHA256 = "e239102412f17ddd1909bd323b3825831b153fec4602ec00abb359da7d8be592"
EXPECTED_ABIS = ("arm64-v8a", "armeabi-v7a", "x86", "x86_64")

PACKAGE_PATTERN = re.compile(
    r"^package:\s+name='([^']+)'\s+versionCode='(\d+)'\s+versionName='([^']+)'"
)
SDK_PATTERN = re.compile(r"^sdkVersion:'(\d+)'$")
TARGET_SDK_PATTERN = re.compile(r"^targetSdkVersion:'(\d+)'$")
NATIVE_CODE_PATTERN = re.compile(r"^native-code:\s+(.+)$")
TOML_VERSION_PATTERN = r'^\s*{name}\s*=\s*"([^"\n]+)"\s*$'
GRADLE_WRAPPER_PATTERN = re.compile(r"gradle-([0-9][0-9A-Za-z._-]*)-(?:bin|all)\.zip")


def sha256_file(path):
    digest = hashlib.sha256()
    with Path(path).open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def toml_version(path, name):
    match = re.search(TOML_VERSION_PATTERN.format(name=re.escape(name)), path.read_text(), re.MULTILINE)
    if not match:
        raise RuntimeError(f"Missing version entry '{name}' in {path.name}")
    return match.group(1)


def gradle_wrapper_version(path):
    match = GRADLE_WRAPPER_PATTERN.search(path.read_text())
    if not match:
        raise RuntimeError(f"Missing Gradle wrapper version in {path.name}")
    return match.group(1)


def read_release_config(repository):
    repo = Path(repository)
    app_gradle = repo / "app/build.gradle.kts"
    audio = android_config(repo)
    versions_toml = repo / "gradle/libs.versions.toml"
    wrapper_props = repo / "gradle/wrapper/gradle-wrapper.properties"
    return {
        "applicationId": gradle_value(app_gradle, "applicationId"),
        "versionName": gradle_value(app_gradle, "versionName"),
        "versionCode": int(gradle_value(app_gradle, "versionCode")),
        "compileSdk": int(audio["compile_sdk"]),
        "minSdk": int(audio["min_sdk"]),
        "targetSdk": int(gradle_value(app_gradle, "targetSdk")),
        "ndk": audio["ndk"],
        "cmake": audio["cmake"],
        "opusVersion": production_opus_version(repo),
        "gradle": gradle_wrapper_version(wrapper_props),
        "androidGradlePlugin": toml_version(versions_toml, "agp"),
        "kotlin": toml_version(versions_toml, "kotlin"),
    }


def validate_release_tag(release_tag, version_name):
    expected = f"v{version_name}"
    if release_tag != expected:
        raise RuntimeError(
            f"Release tag '{release_tag}' does not match app/build.gradle.kts versionName '{version_name}' "
            f"(expected '{expected}')"
        )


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


def build_buildinfo(
    *,
    config,
    release_tag,
    source_commit,
    source_tree,
    source_dirty,
    apk_filename,
    apk_sha256,
    signing_cert_sha256,
    build_tools_version,
    java_version_banner,
):
    return {
        "schemaVersion": 1,
        "applicationId": config["applicationId"],
        "versionName": config["versionName"],
        "versionCode": config["versionCode"],
        "releaseTag": release_tag,
        "sourceCommit": source_commit,
        "sourceTree": source_tree,
        "sourceDirty": source_dirty,
        "minSdk": config["minSdk"],
        "targetSdk": config["targetSdk"],
        "abis": list(EXPECTED_ABIS),
        "apkFile": apk_filename,
        "apkSha256": apk_sha256.lower(),
        "signingCertificateSha256": [signing_cert_sha256.lower()],
        "debuggable": False,
        "zipAligned16KiB": True,
        "opusVersion": config["opusVersion"],
        "toolchain": {
            "javaVersionBanner": java_version_banner,
            "gradle": config["gradle"],
            "androidGradlePlugin": config["androidGradlePlugin"],
            "kotlin": config["kotlin"],
            "compileSdk": config["compileSdk"],
            "buildTools": build_tools_version,
            "ndk": config["ndk"],
            "cmake": config["cmake"],
        },
    }


def format_sha256sums(entries):
    return "".join(f"{digest.lower()}  {filename}\n" for digest, filename in entries)


def _git_output(repo, *args):
    return subprocess.check_output(["git", "-C", str(repo), *args], text=True).strip()


def _java_version_banner():
    completed = subprocess.run(["java", "-version"], capture_output=True, text=True, check=True)
    combined = (completed.stderr or completed.stdout).strip().splitlines()
    if not combined:
        raise RuntimeError("Unable to read java -version banner")
    return combined[0].strip()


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
            raise RuntimeError(f"Requested Android build-tools '{version}' is missing under {Path(sdk) / 'build-tools'}")
        return candidate
    return build_tools(Path(sdk))


def package_release(args):
    repo = Path(args.repo).resolve()
    sdk = Path(args.sdk).resolve()
    unsigned_apk = require_file(Path(args.unsigned_apk).resolve())
    keystore = require_file(Path(args.keystore).resolve())
    out_dir = Path(args.out_dir).resolve()
    out_dir.mkdir(parents=True, exist_ok=True)

    config = read_release_config(repo)
    validate_release_tag(args.release_tag, config["versionName"])

    source_dirty = bool(_git_output(repo, "status", "--porcelain"))
    if source_dirty and not args.allow_dirty:
        raise RuntimeError("Working tree is dirty; commit or clean changes before packaging a release")
    source_commit = _git_output(repo, "rev-parse", "HEAD")
    source_tree = _git_output(repo, "rev-parse", "HEAD^{tree}")

    expected_cert = args.expected_cert_sha256.strip().lower()
    if not re.fullmatch(r"[0-9a-f]{64}", expected_cert):
        raise RuntimeError("Expected certificate SHA-256 must be a 64-character hex digest")

    store_pass = os.environ.get("TS3_SIGNING_STORE_PASSWORD", "")
    key_pass = os.environ.get("TS3_SIGNING_KEY_PASSWORD", "")
    if not store_pass or not key_pass:
        raise RuntimeError(
            "Both TS3_SIGNING_STORE_PASSWORD and TS3_SIGNING_KEY_PASSWORD environment variables must be set"
        )

    tools_dir = resolve_build_tools_dir(sdk, args.build_tools_version)
    zipalign = _select_tool(tools_dir, ("zipalign", "zipalign.exe"))
    apksigner = _select_tool(tools_dir, ("apksigner", "apksigner.bat"))
    aapt = _select_tool(tools_dir, ("aapt", "aapt.exe", "aapt2", "aapt2.exe"))

    apk_filename = f"ts3-mobile-{config['versionName']}-release.apk"
    signed_apk = out_dir / apk_filename

    with tempfile.TemporaryDirectory(prefix="ts3-release-align-") as temp_dir:
        aligned_apk = Path(temp_dir) / "aligned-unsigned.apk"
        subprocess.run([str(zipalign), "-P", "16", "-f", "4", str(unsigned_apk), str(aligned_apk)], check=True)

        sign_proc = subprocess.run(
            [
                str(apksigner),
                "sign",
                "--ks",
                str(keystore),
                "--ks-key-alias",
                args.key_alias,
                "--ks-pass",
                "env:TS3_SIGNING_STORE_PASSWORD",
                "--key-pass",
                "env:TS3_SIGNING_KEY_PASSWORD",
                "--out",
                str(signed_apk),
                str(aligned_apk),
            ],
            capture_output=True,
            text=True,
        )
        if sign_proc.returncode != 0:
            raise RuntimeError(f"apksigner sign failed with exit code {sign_proc.returncode}")

    subprocess.run([str(zipalign), "-c", "-P", "16", "4", str(signed_apk)], check=True)

    verify_out = subprocess.check_output(
        [str(apksigner), "verify", "--verbose", "--print-certs", str(signed_apk)],
        text=True,
    )
    actual_cert = apk_certificate_sha256(verify_out)
    if actual_cert != expected_cert:
        signed_apk.unlink(missing_ok=True)
        raise RuntimeError(
            f"Signed APK certificate SHA-256 '{actual_cert}' does not match expected '{expected_cert}'"
        )

    badging_out = subprocess.check_output([str(aapt), "dump", "badging", str(signed_apk)], text=True)
    validate_release_badging(parse_badging(badging_out), config)

    apk_sha256 = sha256_file(signed_apk)
    buildinfo = build_buildinfo(
        config=config,
        release_tag=args.release_tag,
        source_commit=source_commit,
        source_tree=source_tree,
        source_dirty=source_dirty,
        apk_filename=apk_filename,
        apk_sha256=apk_sha256,
        signing_cert_sha256=actual_cert,
        build_tools_version=tools_dir.name,
        java_version_banner=_java_version_banner(),
    )

    buildinfo_path = out_dir / "BUILDINFO.json"
    buildinfo_path.write_text(json.dumps(buildinfo, indent=2) + "\n", encoding="utf-8")
    buildinfo_sha256 = sha256_file(buildinfo_path)

    sha256sums_path = out_dir / "SHA256SUMS.txt"
    sha256sums_path.write_text(
        format_sha256sums([(apk_sha256, apk_filename), (buildinfo_sha256, "BUILDINFO.json")]),
        encoding="utf-8",
    )

    print(f"Packaged and verified {apk_filename}")
    print(f"  SHA-256:     {apk_sha256}")
    print(f"  Certificate: {actual_cert}")
    print(f"  Output dir:  {out_dir}")


def main():
    parser = argparse.ArgumentParser(
        description="Align, sign, verify, and package a TS3 Mobile release APK with BUILDINFO.json and SHA256SUMS.txt."
    )
    parser.add_argument("--repo", default=".", help="Path to repository root")
    parser.add_argument("--sdk", default=os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT"), required=False)
    parser.add_argument("--unsigned-apk", required=True, help="Path to unsigned release APK")
    parser.add_argument("--keystore", required=True, help="Path to signing keystore file")
    parser.add_argument("--key-alias", required=True, help="Keystore alias")
    parser.add_argument("--release-tag", required=True, help="Release git tag (must match v<versionName>)")
    parser.add_argument("--out-dir", required=True, help="Output directory for release assets")
    parser.add_argument(
        "--build-tools-version",
        default=None,
        help="Exact Android build-tools version directory under <sdk>/build-tools (defaults to latest stable)",
    )
    parser.add_argument(
        "--expected-cert-sha256",
        default=COMMUNITY_RELEASE_CERT_SHA256,
        help="Expected lowercase SHA-256 digest of the signing certificate",
    )
    parser.add_argument("--allow-dirty", action="store_true", help="Allow dirty git working tree (local testing only)")
    args = parser.parse_args()
    if not args.sdk:
        raise RuntimeError("Pass --sdk or set ANDROID_HOME / ANDROID_SDK_ROOT")
    package_release(args)


if __name__ == "__main__":
    main()
