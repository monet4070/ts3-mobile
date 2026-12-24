"""An isolated Git checkout with the real release scripts and build configuration."""

import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
from package_release import read_release_config


class ReleaseFixture(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.work = Path(work.name)
        self.repo = self.work / "repo"
        self.bin = self.work / "bin"
        self.bin.mkdir()
        self.repo.mkdir()
        self.env = {
            **{
                key: value
                for key, value in os.environ.items()
                if not key.startswith(("GIT_", "GH_", "TS3_SIGNING_"))
            },
            "PATH": str(self.bin) + os.pathsep + os.environ["PATH"],
            "GIT_CONFIG_GLOBAL": os.devnull,
            "GIT_CONFIG_NOSYSTEM": "1",
        }
        for name in (
            ".gitignore",
            "app/build.gradle.kts",
            "audio-opus/build.gradle.kts",
            "audio-opus/src/main/cpp/opus-source.cmake",
            "gradle/libs.versions.toml",
            "gradle/wrapper/gradle-wrapper.properties",
            "tools/apk_signing.py",
            "tools/audio_build_config.py",
            "tools/package_release.py",
            "tools/release_apk.py",
            "tools/release_workflow.py",
        ):
            dest = self.repo / name
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / name, dest)
        self.config = read_release_config(self.repo)
        self.tag = "v" + self.config["versionName"]
        self.apk = f"ts3-mobile-{self.tag[1:]}-release.apk"
        self.out = self.work / "release-assets"
        self.git("init", "-q")
        self.git("config", "user.name", "Release Test")
        self.git("config", "user.email", "test@example.invalid")
        self.git("add", ".")
        self.git("commit", "-qm", "fixture")
        self.head = self.git("rev-parse", "HEAD")
        self.git("tag", "-a", self.tag, "-m", "release")

    def git(self, *args):
        return subprocess.check_output(["git", *args], cwd=self.repo, env=self.env, text=True).strip()

    def executable(self, path, script):
        path.write_text("#!/usr/bin/env python3\n" + script, encoding="utf-8")
        path.chmod(0o755)
