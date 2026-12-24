"""Exercise the real release entry point with isolated Android command substitutes."""

import hashlib
import json
import subprocess
import sys

from release_fixture import ReleaseFixture


class PackageReleaseCliTest(ReleaseFixture):
    def setUp(self):
        super().setUp()
        self.input = self.work / "input.apk"
        self.input.write_bytes(b"unsigned")
        self.marker = self.work / "signed"
        self.env.update(
            TEST_SIGN_MARKER=str(self.marker),
            TS3_SIGNING_STORE_PASSWORD="fixture",
            TS3_SIGNING_KEY_PASSWORD="fixture",
        )
        self.keystore = self.work / "test.keystore"
        self.keystore.touch()
        tools = self.work / "build-tools/35.0.0"
        tools.mkdir(parents=True)
        self.executable(self.bin / "java", 'print("test Java")')
        self.executable(
            tools / "zipalign",
            """
import shutil, sys
if "-c" not in sys.argv:
    shutil.copyfile(*sys.argv[-2:])
""",
        )
        self.executable(
            tools / "aapt",
            f"""
import os, sys
print("package: name='{self.config["applicationId"]}' versionCode='{self.config["versionCode"]}' versionName='{self.tag[1:]}'")
print("sdkVersion:'{self.config["minSdk"]}'")
print("targetSdkVersion:'{self.config["targetSdk"]}'")
print("native-code: 'arm64-v8a' 'armeabi-v7a' 'x86' 'x86_64'")
if os.getenv("TEST_DEBUG") == "input" or (os.getenv("TEST_DEBUG") == "output" and sys.argv[-1].endswith("-release.apk")):
    print("application-debuggable")
""",
        )
        self.executable(
            tools / "apksigner",
            """
import os, sys
from pathlib import Path
if sys.argv[1] == "sign":
    Path(os.environ["TEST_SIGN_MARKER"]).touch()
    dest = sys.argv[sys.argv.index("--out") + 1]
    Path(dest).write_bytes(b"signed")
    Path(dest + ".idsig").touch()
    if os.getenv("TEST_SIGN_FAIL"):
        sys.exit(1)
else:
    print("Signer #1 certificate SHA-256 digest: " + "ab" * 32)
""",
        )

    def package(self, *extra, failure=None):
        # Exercise normal in-tree CPython caches even on macOS and under CI's no-bytecode environment.
        program = (
            "import runpy, sys; sys.pycache_prefix=None; sys.dont_write_bytecode=False; "
            "sys.path.insert(0, 'tools'); runpy.run_path('tools/package_release.py', run_name='__main__')"
        )
        result = subprocess.run(
            [
                sys.executable,
                "-c",
                program,
                "--sdk",
                str(self.work),
                "--unsigned-apk",
                str(self.input),
                "--keystore",
                str(self.keystore),
                "--key-alias",
                "fixture",
                "--release-tag",
                self.tag,
                "--out-dir",
                str(self.out),
                "--expected-cert-sha256",
                "ab" * 32,
                *extra,
            ],
            cwd=self.repo,
            env=self.env,
            capture_output=True,
            text=True,
            check=False,
        )
        if failure:
            self.assertNotEqual(0, result.returncode)
            self.assertIn(failure, result.stderr)
        else:
            self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual([], list(self.work.glob(".ts3-release-*")))

    def test_clean_checkout_packages_only_verified_files_and_ignores_bytecode(self):
        self.package()
        self.assertTrue(list((self.repo / "tools/__pycache__").glob("*.pyc")))
        self.assertEqual("", self.git("status", "--porcelain"))
        self.assertEqual({self.apk, "BUILDINFO.json", "SHA256SUMS.txt"}, {p.name for p in self.out.iterdir()})
        build = json.loads((self.out / "BUILDINFO.json").read_text())
        self.assertEqual(self.head, build["sourceCommit"])
        self.assertFalse(build["sourceDirty"])
        self.assertEqual(hashlib.sha256(b"signed").hexdigest(), build["apkSha256"])
        for line in (self.out / "SHA256SUMS.txt").read_text().splitlines():
            digest, name = line.split("  ")
            self.assertEqual(hashlib.sha256((self.out / name).read_bytes()).hexdigest(), digest)

    def test_untracked_source_blocks_signing_even_if_git_hides_untracked_files(self):
        self.git("config", "status.showUntrackedFiles", "no")
        (self.repo / "new.py").touch()
        self.package(failure="Working tree is dirty")
        self.assertFalse(self.marker.exists())

    def test_debug_input_never_reaches_signer(self):
        self.env["TEST_DEBUG"] = "input"
        self.package(failure="must not be debuggable")
        self.assertFalse(self.marker.exists())
        self.assertFalse(self.out.exists())

    def test_failed_signing_or_post_sign_checks_leave_no_assets_and_preserve_previous_build(self):
        for populated in (False, True):
            self.out.mkdir(exist_ok=True)
            if populated:
                for name in (self.apk, "BUILDINFO.json", "SHA256SUMS.txt"):
                    (self.out / name).write_bytes(b"previous")
            before = {p.name: p.read_bytes() for p in self.out.iterdir()}
            for env, extra, error in (
                ({"TEST_SIGN_FAIL": "1"}, (), "apksigner sign failed"),
                ({"TEST_DEBUG": "output"}, (), "must not be debuggable"),
                ({}, ("--expected-cert-sha256", "cd" * 32), "does not match expected"),
            ):
                with self.subTest(populated=populated, error=error):
                    self.env.pop("TEST_SIGN_FAIL", None)
                    self.env.pop("TEST_DEBUG", None)
                    self.env.update(env)
                    self.package(*extra, failure=error)
                    self.assertTrue(self.marker.exists())
                    self.assertEqual(before, {p.name: p.read_bytes() for p in self.out.iterdir()})

    def test_delivery_error_restores_earlier_replacements(self):
        self.out.mkdir()
        (self.out / self.apk).write_bytes(b"previous")
        (self.out / "SHA256SUMS.txt").mkdir()
        self.package(failure="Unsafe release asset destination")
        self.assertEqual(b"previous", (self.out / self.apk).read_bytes())
        self.assertFalse((self.out / "BUILDINFO.json").exists())

    def test_missing_or_moved_local_tag_blocks_signing(self):
        self.git("tag", "-d", self.tag)
        self.package(failure="Missing local release tag")
        self.git("tag", self.tag)
        self.git("commit", "--allow-empty", "-qm", "different commit")
        self.package(failure="does not point to HEAD")
        self.assertFalse(self.marker.exists())
