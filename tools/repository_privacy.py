#!/usr/bin/env python3
"""Repository privacy scan for source code, tests, fixtures, and documentation.

The PowerShell entry point delegates here so the rules stay unit-tested on every
platform. Output lists only paths and categories; matched content is never printed.
"""

from __future__ import annotations

import argparse
import ipaddress
import os
import re
import subprocess
import sys
from dataclasses import dataclass, field
from pathlib import Path
from typing import Iterable

SENSITIVE_NAMES = {"local.properties", ".env"}
SENSITIVE_EXTENSIONS = {
    ".aab",
    ".apk",
    ".cer",
    ".der",
    ".jks",
    ".key",
    ".keystore",
    ".mobileprovision",
    ".p12",
    ".pem",
    ".pfx",
}
TEXT_EXTENSIONS = {
    ".bat",
    ".c",
    ".cmake",
    ".cpp",
    ".cs",
    ".csv",
    ".gradle",
    ".h",
    ".ini",
    ".java",
    ".js",
    ".cjs",
    ".json",
    ".kt",
    ".kts",
    ".md",
    ".mjs",
    ".pbxproj",
    ".plist",
    ".properties",
    ".xcconfig",
    ".pro",
    ".proto",
    ".ps1",
    ".py",
    ".rs",
    ".sh",
    ".swift",
    ".toml",
    ".ts",
    ".tsx",
    ".tsv",
    ".txt",
    ".xml",
    ".yaml",
    ".yml",
}

TS3_SCHEME = re.compile(r"ts3server[a-z0-9._-]*://", re.IGNORECASE)
IPV4 = re.compile(r"(?<![0-9])(?:[0-9]{1,3}\.){3}[0-9]{1,3}(?![0-9])")
IPV6_CANDIDATE = re.compile(
    r"\[[0-9A-Fa-f:.]{2,}\]|(?<![0-9A-Za-z:.])(?:[0-9A-Fa-f]{1,4}:){2,}[0-9A-Fa-f:.]{0,}"
)
HTTP_URL = re.compile(r"https?://([A-Za-z0-9._-]+)(?::\d+)?(?=[/?#\s\"'<>\x60)\]}]|$)", re.IGNORECASE)

SYNTHETIC_HOST_SUFFIXES = (
    ".example",
    ".example.com",
    ".example.net",
    ".example.org",
    ".invalid",
    ".localhost",
    ".test",
)
SYNTHETIC_HOSTS = {
    "example.com",
    "example.org",
    "example.net",
    "www.example.com",
    "www.example.org",
    "www.example.net",
    "localhost",
}
DOCUMENTATION_HOSTS = {
    "android.com",
    "android.googlesource.com",
    "api.github.com",
    "cheatsheetseries.owasp.org",
    "cli.github.com",
    "codeload.github.com",
    "community.teamspeak.com",
    "datatracker.ietf.org",
    "developer.android.com",
    "developer.apple.com",
    "doi.org",
    "developers.google.com",
    "docs.github.com",
    "docs.gradle.org",
    "docs.rs",
    "downloads.xiph.org",
    "f-droid.org",
    "files.pythonhosted.org",
    "files.teamspeak-services.com",
    "formulae.brew.sh",
    "freedesktop.org",
    "ftp.osuosl.org",
    "github.com",
    "gitlab.freedesktop.org",
    "gitlab.xiph.org",
    "gradle.org",
    "huggingface.co",
    "ietf.org",
    "img.shields.io",
    "jamulus.app",
    "kotlinlang.org",
    "linux.do",
    "lucide.dev",
    "maven.apache.org",
    "media.xiph.org",
    "mumla-app.gitlab.io",
    "opus-codec.org",
    "openjdk.org",
    "play.google.com",
    "plugins.gradle.org",
    "raw.githubusercontent.com",
    "release-assets.githubusercontent.com",
    "repo.maven.apache.org",
    "schemas.android.com",
    "services.gradle.org",
    "source.android.com",
    "support.discord.com",
    "support.teamspeak.com",
    "support.zello.com",
    "teamspeak.com",
    "teamspeakdocs.github.io",
    "webrtc.googlesource.com",
    "wrapdb.mesonbuild.com",
    "www.android.com",
    "www.apache.org",
    "www.contributor-covenant.org",
    "www.example.com",
    "www.example.net",
    "www.example.org",
    "www.kookapp.cn",
    "www.mumble.info",
    "www.opus-codec.org",
    "www.oracle.com",
    "www.rfc-editor.org",
    "www.sonobus.net",
    "www.swift.org",
    "www.teamspeak.com",
    "www.xiph.org",
    "xiph.org",
}

PRIVATE_KEY_BLOCK = re.compile(r"-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----")
PROVIDER_TOKEN_PATTERNS = (
    re.compile(r"\bgh[pousr]_[A-Za-z0-9]{20,}\b"),
    re.compile(r"\bgithub_pat_[A-Za-z0-9_]{20,}\b"),
    re.compile(r"\bAKIA[0-9A-Z]{16}\b"),
    re.compile(r"\bxox[baprs]-[A-Za-z0-9-]{10,}\b"),
    re.compile(r"\bsk_(?:live|test)_[A-Za-z0-9]{16,}\b"),
    re.compile(r"\bAIza[0-9A-Za-z_-]{30,}\b"),
)
SECRET_ASSIGNMENT = re.compile(
    r"""(?i)\b(?:password|passwd|secret|token|api[_-]?key|private[_-]?key|client[_-]?secret)\b"""
    r"""["']?\s*[:=]\s*["']([^"'\n]{24,})["']"""
)
SYNTHETIC_SECRET_MARKERS = (
    "changeme",
    "dummy",
    "example",
    "fixture",
    "placeholder",
    "redacted",
    "synthetic",
    "test",
    "your-",
)


@dataclass
class ScanResult:
    sensitive_files: list[str] = field(default_factory=list)
    endpoint_files: list[str] = field(default_factory=list)
    secret_files: list[str] = field(default_factory=list)
    unreadable_files: list[str] = field(default_factory=list)

    @property
    def failed(self) -> bool:
        return bool(self.sensitive_files or self.endpoint_files or self.secret_files or self.unreadable_files)


def is_sensitive_name(name: str) -> bool:
    lower = name.lower()
    if lower in SENSITIVE_NAMES:
        return True
    return lower.startswith(".env.") and lower != ".env.example"


def is_synthetic_ipv4(address: str) -> bool:
    try:
        ip = ipaddress.IPv4Address(address)
    except ValueError:
        return True
    if (
        ip.is_loopback
        or ip.is_private
        or ip.is_link_local
        or ip.is_unspecified
        or ip.is_multicast
        or ip.is_reserved
    ):
        return True
    octets = [int(part) for part in address.split(".")]
    return (
        octets[0] == 0
        or octets[:3] == [192, 0, 2]
        or octets[:3] == [198, 51, 100]
        or octets[:3] == [203, 0, 113]
    )


def is_synthetic_ipv6(address: str) -> bool:
    candidate = address.strip("[]")
    try:
        ip = ipaddress.IPv6Address(candidate)
    except ValueError:
        return True
    if ip.ipv4_mapped is not None and is_synthetic_ipv4(str(ip.ipv4_mapped)):
        return True
    if (
        ip.is_loopback
        or ip.is_private
        or ip.is_link_local
        or ip.is_unspecified
        or ip.is_multicast
        or ip.is_reserved
    ):
        return True
    return ip in ipaddress.IPv6Network("2001:db8::/32")


def is_allowed_url_host(host: str) -> bool:
    lower = host.lower().rstrip(".")
    if lower in SYNTHETIC_HOSTS or lower in DOCUMENTATION_HOSTS:
        return True
    return any(lower.endswith(suffix) for suffix in SYNTHETIC_HOST_SUFFIXES)


def has_endpoint_literal(content: str) -> bool:
    if TS3_SCHEME.search(content):
        return True
    for match in IPV4.finditer(content):
        if not is_synthetic_ipv4(match.group(0)):
            return True
    for match in IPV6_CANDIDATE.finditer(content):
        candidate = match.group(0)
        if candidate.count(":") < 2:
            continue
        if not is_synthetic_ipv6(candidate):
            return True
    for match in HTTP_URL.finditer(content):
        if not is_allowed_url_host(match.group(1)):
            return True
    return False


def has_hardcoded_secret(content: str) -> bool:
    if PRIVATE_KEY_BLOCK.search(content):
        return True
    if any(pattern.search(content) for pattern in PROVIDER_TOKEN_PATTERNS):
        return True
    for match in SECRET_ASSIGNMENT.finditer(content):
        value = match.group(1).lower()
        if any(marker in value for marker in SYNTHETIC_SECRET_MARKERS):
            continue
        groups = value.split("-")
        if len(groups) == 5 and all(len(set(group)) == 1 for group in (groups[0], groups[4])):
            continue
        return True
    return False


def repository_paths(root: Path) -> list[str]:
    result = subprocess.run(
        ["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
        cwd=root,
        capture_output=True,
        check=False,
    )
    if result.returncode != 0:
        raise RuntimeError(f"git ls-files failed with exit code {result.returncode}")
    return sorted({os.fsdecode(path) for path in result.stdout.split(b"\0") if path})


def scan_paths(root: Path, paths: Iterable[str]) -> ScanResult:
    result = ScanResult()
    for relative in sorted(set(paths)):
        candidate = Path(relative)
        name = candidate.name
        extension = candidate.suffix.lower()
        if is_sensitive_name(name) or extension in SENSITIVE_EXTENSIONS:
            result.sensitive_files.append(relative)
            continue
        if extension not in TEXT_EXTENSIONS:
            continue
        absolute = root / relative
        try:
            raw = absolute.read_bytes()
        except OSError:
            result.unreadable_files.append(relative)
            continue
        if extension == ".plist" and raw.startswith(b"bplist00"):
            continue
        content = raw.decode("utf-8", errors="ignore")
        if extension == ".plist":
            # Exempt only the standard XML declaration, not other URLs in this file.
            content = content.replace(
                '<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" '
                '"http' + '://www.apple.com/DTDs/PropertyList-1.0.dtd">',
                "",
            )
        if has_endpoint_literal(content):
            result.endpoint_files.append(relative)
        if has_hardcoded_secret(content):
            result.secret_files.append(relative)
    return result


def format_result(result: ScanResult) -> str:
    lines: list[str] = []
    if result.sensitive_files:
        lines.append("FAIL: files that must remain untracked were found:")
        lines.extend(f"  {path}" for path in result.sensitive_files)
    if result.endpoint_files:
        lines.append("FAIL: potential server endpoint literals were found in:")
        lines.extend(f"  {path}" for path in result.endpoint_files)
    if result.secret_files:
        lines.append("FAIL: potential hardcoded credentials were found in:")
        lines.extend(f"  {path}" for path in result.secret_files)
    if result.unreadable_files:
        lines.append("FAIL: could not read files selected for privacy scanning:")
        lines.extend(f"  {path}" for path in result.unreadable_files)
    if result.failed:
        lines.append("Privacy scan failed. Review the listed paths without publishing matched content.")
    return "\n".join(line.replace("\r", r"\r").replace("\n", r"\n") for line in lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    args = parser.parse_args(argv)
    root = args.root.resolve()
    try:
        result = scan_paths(root, repository_paths(root))
    except (OSError, RuntimeError) as error:
        print(f"Privacy scan error: {error}", file=sys.stderr)
        return 1
    if result.failed:
        print(format_result(result))
        return 2
    print("Repository privacy scan passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
