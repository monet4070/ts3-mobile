import json
from pathlib import Path
import runpy
import tempfile
import unittest


TOOL = runpy.run_path(str(Path(__file__).resolve().parents[1] / "compare-voice-bundles.py"))
summarize = TOOL["summarize"]
compare = TOOL["compare"]


def fixture(bundle=False, initial=None, **increments):
    keys = list(TOOL["COMMON"]) + (list(TOOL["BUNDLE"]) if bundle else [])
    if bundle:
        keys.reverse()
    initial = initial or {}
    rows = [
        {
            "session": 1, "generation": 9, "elapsedRealtimeMs": 1000 + t * 5000,
            "actualRoute": "SPEAKER", "networkGeneration": 2,
            "muted": False, "safetyMuted": False, "routeSwitching": False,
            "counters": [initial.get(k, 0) + increments.get(k, 0) * t // 2 for k in keys],
        }
        for t in range(3)
    ]
    return {
        "schema": "ts3-mobile-audio/v1", "sessions": [{"id": 1}],
        "samples": rows, "counterKeys": keys,
    }


class VoiceBundleComparisonTest(unittest.TestCase):
    def test_uses_each_exports_key_order_and_samples_not_packet_counts(self):
        old = fixture(PLC=1, PLC_SAMPLES=960, DECODED_SAMPLES=2880)
        new = fixture(
            True, WIRE_NONEMPTY_DATAGRAMS=5, BUNDLE_N2=1, BUNDLE_N3=1, BUNDLE_N4=1,
            BUNDLE_MATCHED=3, BUNDLE_SEGMENTS_DELIVERED=9, ACCEPTED=11,
            DECODED_SAMPLES=10560, ADJ_DIFF_FIRST=3,
        )
        result = compare(summarize({"schema": "ts3-mobile-report/v2", "audio": old}), summarize(new))
        self.assertIsNone(result["baseline"]["bundles"])
        self.assertEqual(-25, result["plcDeltaPercentagePoints"])
        self.assertEqual(220, result["candidate"]["decodedMs"])
        self.assertEqual([], result["candidate"]["notes"])
        bundle = result["candidate"]["bundles"]
        self.assertEqual(6, bundle["extraSegments"])
        self.assertEqual(11, bundle["expectedSegmentsBeforeAdmission"])
        self.assertEqual(0, bundle["expectedMinusAccepted"])

    def test_uses_retained_window_and_selected_session_only(self):
        report = fixture(initial={"PLC_SAMPLES": 4800}, PLC_SAMPLES=960, DECODED_SAMPLES=960)
        report["sessions"].append({"id": 2})
        report["samples"].append({"session": 2})
        for selection in (None, 3):
            with self.assertRaises(ValueError):
                summarize(report, selection)
        result = summarize(report, 1)
        self.assertEqual(50, result["plcPercent"])
        self.assertEqual(20, result["plcMs"])
        self.assertEqual(10000, result["observedMs"])
        self.assertIn("NONZERO_START_USING_OBSERVED_DELTAS", result["notes"])

    def test_missing_audio_and_upgraded_zero_filled_rows_are_not_negative_evidence(self):
        old = summarize(fixture(True, ACCEPTED=5, DECODED_SAMPLES=4800))
        self.assertIn("NO_WIRE_OBSERVATIONS", old["notes"])
        self.assertIsNone(old["bundles"])
        empty = summarize(fixture())
        self.assertIsNone(empty["plcPercent"])
        self.assertIsNone(compare(old, empty)["plcDeltaPercentagePoints"])
        single = summarize(fixture(True, WIRE_NONEMPTY_DATAGRAMS=2, BUNDLE_REJECT_HEADER=2))
        self.assertIn("NO_MATCHED_BUNDLES", single["notes"])
        self.assertIn("NO_COUNT_CHANGING_PAIRS", single["notes"])

    def test_reports_overlap_and_incomplete_delivery_without_calling_it_loss(self):
        result = summarize(fixture(
            True, WIRE_NONEMPTY_DATAGRAMS=3, BUNDLE_N3=1, BUNDLE_MATCHED=1,
            BUNDLE_SEGMENTS_DELIVERED=2, ACCEPTED=4, ADJ_DIFF_LAST=1, ADJ_SEQUENCE_OVERLAP=1,
        ))
        self.assertIn("CHECK_SEQUENCE_AND_LOSS", result["notes"])
        self.assertIn("CHECK_PARTIAL_BUNDLES_OR_SNAPSHOT_BOUNDARIES", result["notes"])
        self.assertIn("CHECK_ADMISSION_AND_SNAPSHOT_BOUNDARIES", result["notes"])
        self.assertEqual(1, result["bundles"]["expectedMinusAccepted"])

    def test_rejects_bad_rows_or_changing_generations(self):
        for key, value in (("generation", 10), ("elapsedRealtimeMs", 1), ("elapsedRealtimeMs", False), ("counters", [])):
            report = fixture()
            report["samples"][1][key] = value
            with self.assertRaises(ValueError):
                summarize(report)
        for value in (True, -1, 1.5, 100):
            report = fixture(SUBMITTED=5)
            report["samples"][1]["counters"][0] = value
            with self.assertRaises(ValueError):
                summarize(report)
        for key in ("WIRE_NONEMPTY_DATAGRAMS", "DECODED_SAMPLES"):
            report = fixture(True)
            report["counterKeys"][report["counterKeys"].index(key)] = "UNKNOWN"
            with self.assertRaises(ValueError):
                summarize(report)
        with self.assertRaises(ValueError):
            summarize(dict(fixture(), counterSemantics="per_window"))
        report = fixture()
        report["counterKeys"].append(report["counterKeys"][0])
        with self.assertRaises(ValueError):
            summarize(report)

    def test_output_only_contains_known_fields_and_warns_on_route_and_network_changes(self):
        report = fixture()
        report["samples"][1].update(actualRoute="private label", networkGeneration=3, muted=True)
        report["samples"][2]["actualRoute"] = "BLUETOOTH"
        report["private"] = "private label"
        result = compare(summarize(fixture()), summarize(report))
        self.assertNotIn("private label", json.dumps(result))
        self.assertFalse(result["sameObservedRoute"])
        for code in ("NETWORK_CHANGED", "ROUTE_CHANGED_OR_UNKNOWN", "MUTED_OR_SWITCHING"):
            self.assertIn(code, result["candidate"]["notes"])

    def test_limits_file_reads(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "test.json"
            path.write_text(json.dumps(fixture()))
            self.assertEqual(3, len(TOOL["load_export"](path)["samples"]))
            path.write_bytes(b" " * (TOOL["MAX_BYTES"] + 1))
            with self.assertRaises(ValueError):
                TOOL["load_export"](path)
