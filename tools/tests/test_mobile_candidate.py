import json
from pathlib import Path
import runpy
import tempfile
import unittest
import zipfile


MODULE = runpy.run_path(str(Path(__file__).resolve().parents[1] / "build-mobile-candidate.py"))


class MobileCandidateTest(unittest.TestCase):
    def test_adapter_reference_and_non_dex_decoys_do_not_count_as_the_new_sender(self):
        with tempfile.TemporaryDirectory() as directory:
            apk = Path(directory) / "fixture.apk"
            with zipfile.ZipFile(apk, "w") as output:
                output.writestr("classes.dex", b"signalMicrophone")
                output.writestr("assets/classes.dex", b"eventDrivenMicrophone runOnDemand monotonicNanos")
            with self.assertRaisesRegex(RuntimeError, "APK DEX"):
                MODULE["verify_apk"](apk)
            with zipfile.ZipFile(apk, "a") as output:
                output.writestr("classes2.dex", b"eventDrivenMicrophone runOnDemand")
                output.writestr("classes3.dex", b"monotonicNanos")
            MODULE["verify_apk"](apk)

    def test_rejects_tampered_jar_or_incomplete_probe_evidence(self):
        spec = runpy.run_path(str(MODULE["BUILDER"]))
        key = MODULE["CANDIDATE"]
        with tempfile.TemporaryDirectory() as directory:
            repo = Path(directory)
            jar = repo / "ts3j-fixture.jar"
            jar.write_bytes(b"fixture")
            evidence = {
                "sourceCommit": spec["BASE"],
                "performanceCandidate": key,
                "performancePatchSha256": {
                    name: MODULE["digest"](MODULE["BUILDER"].parent / "ts3j-patches" / name)
                    for name in spec["PERFORMANCE_CANDIDATES"][key]
                },
                "performanceProbes": [name for _, name in spec["PERFORMANCE_PROBES"][key]],
                "jarSha256": MODULE["digest"](jar),
            }
            manifest = repo / "ts3j-source-build.json"
            manifest.write_text(json.dumps(evidence))
            self.assertEqual(evidence, MODULE["verify_source"](repo))
            jar.write_bytes(b"changed")
            with self.assertRaises(RuntimeError):
                MODULE["verify_source"](repo)
            jar.write_bytes(b"fixture")
            evidence["performanceProbes"].pop()
            manifest.write_text(json.dumps(evidence))
            with self.assertRaises(RuntimeError):
                MODULE["verify_source"](repo)
