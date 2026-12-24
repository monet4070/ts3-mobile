import hashlib
import json
from pathlib import Path
import runpy
import subprocess
import sys
import tempfile
import unittest
import zipfile
from unittest.mock import patch


SCRIPT = Path(__file__).resolve().parents[1] / "build-ts3j-from-source.py"
BUILD = runpy.run_path(str(SCRIPT))


class Ts3jSourceInputTest(unittest.TestCase):
    def test_qa_and_verification_reject_the_bundled_repository_before_building(self):
        repo = SCRIPT.parents[1] / "libs/ts3j"
        with tempfile.TemporaryDirectory() as empty_fork:
            for mode in ("--voice-timing", "--verify-bundled", "--handshake-width-fix"):
                with self.subTest(mode=mode):
                    result = subprocess.run(
                        [sys.executable, str(SCRIPT), "--fork", empty_fork, "--out", str(repo), "--offline", mode],
                        capture_output=True, text=True, check=False,
                    )
                    self.assertEqual(2, result.returncode)
                    self.assertIn("outside libs/ts3j", result.stderr)

    def test_bundled_voice_fix_matches_locked_inputs_and_contains_no_probe(self):
        repo = SCRIPT.parents[1] / "libs/ts3j"
        evidence = json.loads((repo / "ts3j-source-build.json").read_text())
        version = BUILD["VERSION"]
        self.assertEqual(BUILD["BASE"], evidence["sourceCommit"])
        self.assertEqual(version, evidence["version"])
        module = repo / BUILD["GROUP"].replace(".", "/") / "ts3j" / version
        jar = module / f"ts3j-{version}.jar"
        self.assertNotIn("voicePatchSha256", evidence)
        self.assertRegex(BUILD["BASE"], r"^[a-f0-9]{40}$")
        self.assertIn(f'ts3j = "{version}"', (SCRIPT.parents[1] / "gradle/libs.versions.toml").read_text())
        for field, path in [("jarSha256", jar), ("pomSha256", jar.with_suffix(".pom"))]:
            self.assertEqual(evidence[field], hashlib.sha256(path.read_bytes()).hexdigest())
        with zipfile.ZipFile(jar) as archive:
            self.assertIn("com/github/manevolent/ts3j/protocol/socket/client/VoicePacketCounter.class", archive.namelist())
            self.assertIn("com/github/manevolent/ts3j/protocol/packet/handler/client/LegacyOpusVoice.class", archive.namelist())
            self.assertFalse(any("Probe.class" in name or name.endswith("Test.class") for name in archive.namelist()))

    def test_verification_checks_class_bytes_and_pom_independently_of_zip_compression(self):
        with tempfile.TemporaryDirectory() as temporary:
            rebuilt = Path(temporary) / "rebuilt.jar"
            bundled = Path(temporary) / "bundled.jar"
            for path, compression in [(rebuilt, zipfile.ZIP_STORED), (bundled, zipfile.ZIP_DEFLATED)]:
                with zipfile.ZipFile(path, "w", compression) as archive:
                    archive.writestr("Voice.class", b"fixture")
                path.with_suffix(".pom").write_text("metadata")
            verify = BUILD["verify_bundled"]
            verify(rebuilt, bundled)
            bundled.with_suffix(".pom").write_text("changed")
            with self.assertRaisesRegex(RuntimeError, "POM differs"):
                verify(rebuilt, bundled)
            with zipfile.ZipFile(bundled, "w") as archive:
                archive.writestr("Voice.class", b"wrong")
            with self.assertRaisesRegex(RuntimeError, "Voice.class"):
                verify(rebuilt, bundled)
            with zipfile.ZipFile(bundled, "a") as archive:
                archive.writestr("unexpected.class", b"extra")
            with self.assertRaisesRegex(RuntimeError, "entry list"):
                verify(rebuilt, bundled)

    def test_handshake_candidate_does_not_overwrite_an_existing_repository(self):
        with tempfile.TemporaryDirectory() as temporary:
            baseline = Path(temporary) / "ts3j-source-build.json"
            baseline.write_text("existing repository\n")
            result = subprocess.run(
                [sys.executable, str(SCRIPT), "--fork", temporary, "--out", temporary, "--offline", "--handshake-width-fix"],
                capture_output=True, text=True, check=False,
            )
            self.assertEqual(2, result.returncode)
            self.assertIn("new or empty dedicated Maven output directory", result.stderr)
            self.assertEqual("existing repository\n", baseline.read_text())

    def test_offline_checks_bytes_not_cache_filename(self):
        with tempfile.TemporaryDirectory() as temporary:
            cache = Path(temporary)
            jar = cache / "fixture.group/fixture/1/metadata/fixture-1.jar"
            jar.parent.mkdir(parents=True)
            payload = b"synthetic jar bytes"
            digest = hashlib.sha256(payload).hexdigest()
            jar.write_bytes(payload)
            resolve = BUILD["dependency"]
            with patch.dict(resolve.__globals__, {"urlopen": lambda *args, **kwargs: self.fail("No network in offline mode")}):
                self.assertEqual(jar, resolve(("fixture.group", "fixture", "1"), digest, cache, cache, True))
                jar.write_bytes(b"replaced content")
                with self.assertRaisesRegex(RuntimeError, "No verified cached dependency"):
                    resolve(("fixture.group", "fixture", "1"), digest, cache, cache, True)

    def test_combined_candidate_includes_all_verified_patches_and_probes(self):
        candidates = BUILD["PERFORMANCE_CANDIDATES"]
        probes = BUILD["PERFORMANCE_PROBES"]
        self.assertEqual(
            (
                "0002-handshake-unsigned-width.patch",
                "0003-statistics-minute-window.patch",
                "0004-disabled-packet-logging.patch",
                "0005-statistics-queue.patch",
                "0006-monotonic-session-deadlines.patch",
                "0007-on-demand-voice-sender.patch",
            ),
            candidates["ts3mobile-2-candidate"],
        )
        self.assertEqual((), candidates["voice-packet-compat"])
        self.assertEqual(1, len(probes["voice-packet-compat"]))
        self.assertEqual(5, len(probes["ts3mobile-2-candidate"]))
        with tempfile.TemporaryDirectory() as temporary:
            baseline = Path(temporary) / "ts3j-source-build.json"
            baseline.write_text("existing repository\n")
            result = subprocess.run(
                [
                    sys.executable,
                    str(SCRIPT),
                    "--fork",
                    temporary,
                    "--out",
                    temporary,
                    "--offline",
                    "--performance-candidate",
                    "ts3mobile-2-candidate",
                ],
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(2, result.returncode)
            self.assertIn("new or empty dedicated Maven output directory", result.stderr)
