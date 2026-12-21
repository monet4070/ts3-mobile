"""Align, sign, verify, and package a TS3 Mobile release APK with BUILDINFO.json and SHA256SUMS.txt."""

import argparse
import hashlib
import json
import os
import re
import subprocess
import tempfile
from contextlib import ExitStack
from pathlib import Path

from audio_build_config import android_config, gradle_value, production_opus_version, require_file
from release_apk import COMMUNITY_RELEASE_CERT_SHA256, EXPECTED_ABIS, resolve_build_tools_dir, sign_and_verify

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
    if not re.fullmatch(r"[0-9][0-9A-Za-z.+_-]*", version_name):
        raise RuntimeError("Unsafe versionName for a release filename")
    if release_tag != expected:
        raise RuntimeError(
            f"Release tag '{release_tag}' does not match app/build.gradle.kts versionName '{version_name}' "
            f"(expected '{expected}')"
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


def verified_tag_commit(repo, tag):
    head = _git_output(repo, "rev-parse", "HEAD")
    try:
        tagged = _git_output(repo, "rev-parse", "--verify", "--quiet", f"refs/tags/{tag}^{{commit}}")
    except subprocess.CalledProcessError as error:
        raise RuntimeError(f"Missing local release tag or invalid commit: {tag}") from error
    if tagged != head:
        raise RuntimeError(f"Release tag {tag} does not point to HEAD")
    return head


def _deliver_assets(out_dir, assets):
    # All paths share a filesystem. Restore previous files if a later replacement fails.
    out_dir.mkdir(parents=True, exist_ok=True)
    with ExitStack() as rollback:
        for asset in assets:
            target = out_dir / asset.name
            if target.is_symlink() or (target.exists() and not target.is_file()):
                raise RuntimeError(f"Unsafe release asset destination: {target.name}")
            if target.exists():
                backup = asset.with_suffix(".previous")
                target.replace(backup)
                rollback.callback(backup.replace, target)
            else:
                rollback.callback(target.unlink, missing_ok=True)
            asset.replace(target)
        rollback.pop_all()


def package_release(args):
    repo = Path(args.repo).resolve()
    sdk = Path(args.sdk).resolve()
    unsigned_apk = require_file(Path(args.unsigned_apk).resolve())
    keystore = require_file(Path(args.keystore).resolve())
    out_dir = Path(args.out_dir).resolve()

    config = read_release_config(repo)
    validate_release_tag(args.release_tag, config["versionName"])

    source_dirty = bool(_git_output(repo, "status", "--porcelain", "--untracked-files=normal"))
    if source_dirty and not args.allow_dirty:
        raise RuntimeError("Working tree is dirty; commit or clean changes before packaging a release")
    source_commit = verified_tag_commit(repo, args.release_tag)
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
    apk_filename = f"ts3-mobile-{config['versionName']}-release.apk"
    out_dir.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".ts3-release-", dir=out_dir.parent) as temp_dir:
        staging = Path(temp_dir)
        signed_apk = staging / apk_filename
        actual_cert = sign_and_verify(
            tools_dir, config, unsigned_apk, signed_apk, keystore, args.key_alias, expected_cert
        )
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

        buildinfo_path = staging / "BUILDINFO.json"
        buildinfo_path.write_text(json.dumps(buildinfo, indent=2) + "\n", encoding="utf-8")
        buildinfo_sha256 = sha256_file(buildinfo_path)

        sha256sums_path = staging / "SHA256SUMS.txt"
        sha256sums_path.write_text(
            format_sha256sums([(apk_sha256, apk_filename), (buildinfo_sha256, "BUILDINFO.json")]),
            encoding="utf-8",
        )

        _deliver_assets(out_dir, (signed_apk, buildinfo_path, sha256sums_path))

    print(f"Packaged and verified {apk_filename}")
    print(f"  SHA-256:     {apk_sha256}")
    print(f"  Certificate: {actual_cert}")
    print(f"  Output dir:  {out_dir}")


def main():
    parser = argparse.ArgumentParser(
        description="Align, sign, verify, and package a TS3 Mobile release APK with BUILDINFO.json and SHA256SUMS.txt."
    )
    parser.add_argument("--repo", default=".", help="Path to repository root")
    parser.add_argument(
        "--sdk", default=os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT"), required=False
    )
    parser.add_argument("--unsigned-apk", required=True, help="Path to unsigned release APK")
    parser.add_argument("--keystore", required=True, help="Path to signing keystore file")
    parser.add_argument("--key-alias", required=True, help="Keystore alias")
    parser.add_argument("--release-tag", required=True, help="Local git tag at HEAD (must match v<versionName>)")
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
    parser.add_argument(
        "--allow-dirty", action="store_true", help="Allow dirty git working tree (local testing only)"
    )
    args = parser.parse_args()
    if not args.sdk:
        raise RuntimeError("Pass --sdk or set ANDROID_HOME / ANDROID_SDK_ROOT")
    package_release(args)


if __name__ == "__main__":
    main()
