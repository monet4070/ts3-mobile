"""Check the dispatched Git tag and upload verified assets to a matching GitHub draft."""

import argparse
import json
import os
import subprocess
from pathlib import Path

from package_release import read_release_config, validate_release_tag, verified_tag_commit


def verify_source(repo, tag, event_sha):
    validate_release_tag(tag, read_release_config(repo)["versionName"])
    head = verified_tag_commit(repo, tag)
    if event_sha != head:
        raise RuntimeError("Workflow commit does not match HEAD")

    ref = f"refs/tags/{tag}"
    # Checkout doesn't persist credentials. Let gh authenticate private-repository reads.
    listing = subprocess.check_output(
        [
            "git",
            "-C",
            str(repo),
            "-c",
            "credential.helper=!gh auth git-credential",
            "ls-remote",
            "origin",
            ref,
            ref + "^{}",
        ],
        text=True,
    )
    refs = {}
    for line in listing.splitlines():
        oid, name = line.split("\t")
        refs[name] = oid
    # An annotated tag advertises both its own object and the peeled commit.
    if ref not in refs or refs.get(ref + "^{}", refs[ref]) != head:
        raise RuntimeError(f"Remote tag {tag} is missing or does not point to HEAD")
    return head


def existing_draft(tag, prerelease):
    # A failed lookup must never be treated as permission to create a release.
    pages = json.loads(
        subprocess.check_output(
            ["gh", "api", "--paginate", "--slurp", "repos/{owner}/{repo}/releases?per_page=100"],
            text=True,
        )
    )
    matches = [release for page in pages for release in page if release["tag_name"] == tag]
    if not matches:
        return False
    if len(matches) != 1:
        raise RuntimeError(f"Multiple releases for {tag}. Resolve duplicate drafts before retrying.")
    release = matches[0]
    if release["draft"] is not True:
        raise RuntimeError("Refusing to overwrite published release assets")
    if release["prerelease"] is not prerelease:
        raise RuntimeError("Draft prerelease setting differs. Review the draft channel before retrying.")
    return True


def upload_draft(repo, tag, event_sha, prerelease, out_dir):
    draft = existing_draft(tag, prerelease)
    head = verify_source(repo, tag, event_sha)
    manifest = out_dir / "BUILDINFO.json"
    build = json.loads(manifest.read_text(encoding="utf-8"))
    apk_name = f"ts3-mobile-{tag[1:]}-release.apk"
    if (build["releaseTag"], build["sourceCommit"], build["sourceDirty"], build["apkFile"]) != (
        tag,
        head,
        False,
        apk_name,
    ):
        raise RuntimeError("Packaged release metadata does not match the dispatched source")
    assets = [str(out_dir / apk_name), str(manifest), str(out_dir / "SHA256SUMS.txt")]
    if draft:
        subprocess.run(["gh", "release", "upload", tag, *assets, "--clobber"], check=True)
        return

    flags = ["--draft", "--verify-tag", "--title", f"TS3 Mobile {tag[1:]}"]
    if prerelease:
        flags.append("--prerelease")
    notes = repo / "docs/release" / tag[1:] / "RELEASE_NOTES.md"
    if notes.is_file():
        flags.extend(["--notes-file", str(notes)])
    else:
        flags.extend(
            ["--notes", "Verify the signed APK on a device and complete bilingual notes before publishing."]
        )
    subprocess.run(["gh", "release", "create", tag, *assets, *flags], check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("operation", choices=("verify-source", "upload-draft"))
    args = parser.parse_args()
    repo = Path(os.environ["GITHUB_WORKSPACE"])
    tag = os.environ["GITHUB_REF_NAME"]
    event_sha = os.environ["GITHUB_SHA"]
    if args.operation == "verify-source":
        verify_source(repo, tag, event_sha)
    else:
        channel = os.environ["IS_PRERELEASE"]
        if channel not in ("true", "false"):
            raise RuntimeError("Expected a boolean prerelease input")
        upload_draft(repo, tag, event_sha, channel == "true", Path(os.environ["RUNNER_TEMP"]) / "release-assets")


if __name__ == "__main__":
    main()
