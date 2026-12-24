"""Summarize one Issue 36 audio export or compare two selected sessions offline."""

import argparse
import json
from pathlib import Path


MAX_BYTES = 2 * 1024 * 1024
ROUTES = {"SPEAKER", "EARPIECE", "WIRED", "BLUETOOTH", "USB"}
COMMON = (
    "SUBMITTED", "ACCEPTED", "WIRE_0X10", "PREFIX_REMOVED", "INVALID", "DECODE_FAILURES",
    "DECODED_SAMPLES", "PLC_SAMPLES", "PLC", "DUPLICATES", "LATE", "STALE",
    "BUDGET_RESETS", "SEQUENCE_SKIPPED", "OUTPUT_UNDERRUNS", "ZERO_WRITES",
)
BUNDLE = (
    "WIRE_NONEMPTY_DATAGRAMS", "BUNDLE_MATCHED", "BUNDLE_N2", "BUNDLE_N3", "BUNDLE_N4",
    "BUNDLE_SEGMENTS_DELIVERED", "BUNDLE_REJECT_COUNT", "BUNDLE_REJECT_DIVISIBILITY",
    "BUNDLE_REJECT_WIDTH", "BUNDLE_REJECT_HEADER", "ADJ_DIFF_FIRST", "ADJ_DIFF_LAST",
    "ADJ_DIFF_NEITHER", "ADJ_INDETERMINATE", "ADJ_REORDERED", "ADJ_SEQUENCE_OVERLAP",
)


def load_export(path):
    with path.open("rb") as stream:
        raw = stream.read(MAX_BYTES + 1)
    if len(raw) > MAX_BYTES:
        raise ValueError("Export is too large")
    return json.loads(raw)


def selected_rows(report, session):
    if report["schema"] == "ts3-mobile-report/v2":
        report = report["audio"]
    if report["schema"] != "ts3-mobile-audio/v1":
        raise ValueError("Unsupported diagnostic format")
    if report.get("counterSemantics") not in (None, "cumulative_within_session_not_network_loss"):
        raise ValueError("Unexpected counter semantics")
    selected = [s["id"] for s in report["sessions"] if session is None or s["id"] == session]
    if len(selected) != 1 or type(selected[0]) is not int:
        raise ValueError("Select exactly one audio session")
    rows = [r for r in report["samples"] if r["session"] == selected[0]]
    if len(rows) < 2 or len({r["generation"] for r in rows}) != 1:
        raise ValueError("Need two or more samples from one playback generation")
    keys = report["counterKeys"]
    if len(keys) != len(set(keys)) or not set(COMMON).issubset(keys):
        raise ValueError("Missing or duplicate QA counter keys")
    if set(BUNDLE).intersection(keys) and not set(BUNDLE).issubset(keys):
        raise ValueError("Incomplete bundle diagnostics")
    for row in rows:
        if any(type(row[k]) is not int or row[k] < 0 for k in ("elapsedRealtimeMs", "generation")):
            raise ValueError("Invalid sample timing or generation")
        values = row["counters"]
        if len(values) != len(keys) or any(type(v) is not int or v < 0 for v in values):
            raise ValueError("Invalid counter row")
    for prev, cur in zip(rows, rows[1:]):
        if cur["elapsedRealtimeMs"] < prev["elapsedRealtimeMs"]:
            raise ValueError("Samples out of order")
        if any(a > b for a, b in zip(prev["counters"], cur["counters"])):
            raise ValueError("Cumulative counter decreased")
    return keys, rows


def bundle_summary(counts, notes):
    if "BUNDLE_MATCHED" not in counts:
        notes.append("BUNDLE_COUNTERS_UNAVAILABLE")
        return None
    n2, n3, n4 = (counts[key] for key in ("BUNDLE_N2", "BUNDLE_N3", "BUNDLE_N4"))
    extra = n2 + 2 * n3 + 3 * n4
    expected = counts["WIRE_NONEMPTY_DATAGRAMS"] + extra
    if not counts["WIRE_NONEMPTY_DATAGRAMS"]:
        # A newer APK can export older saved rows with zero-filled new columns.
        notes.append("NO_WIRE_OBSERVATIONS")
        return None
    if not counts["BUNDLE_MATCHED"]:
        notes.append("NO_MATCHED_BUNDLES")
    if not (counts["ADJ_DIFF_FIRST"] + counts["ADJ_DIFF_LAST"] + counts["ADJ_DIFF_NEITHER"]):
        notes.append("NO_COUNT_CHANGING_PAIRS")
    if counts["ADJ_SEQUENCE_OVERLAP"] or counts["ADJ_DIFF_LAST"] or counts["ADJ_DIFF_NEITHER"]:
        notes.append("CHECK_SEQUENCE_AND_LOSS")
    if n2 + n3 + n4 != counts["BUNDLE_MATCHED"] or (
        n2 + n3 + n4 + extra != counts["BUNDLE_SEGMENTS_DELIVERED"]
    ):
        notes.append("CHECK_PARTIAL_BUNDLES_OR_SNAPSHOT_BOUNDARIES")
    if expected != counts["ACCEPTED"]:
        notes.append("CHECK_ADMISSION_AND_SNAPSHOT_BOUNDARIES")
    return {
        "counters": {k: counts[k] for k in BUNDLE},
        "extraSegments": extra,
        "expectedSegmentsBeforeAdmission": expected,
        "expectedMinusAccepted": expected - counts["ACCEPTED"],
    }


def summarize(report, session=None):
    keys, rows = selected_rows(report, session)
    first, last = rows[0], rows[-1]
    counts = {k: b - a for k, a, b in zip(keys, first["counters"], last["counters"])}
    notes = []
    if any(first["counters"]):
        notes.append("NONZERO_START_USING_OBSERVED_DELTAS")
    routes = sorted({r["actualRoute"] for r in rows if r["actualRoute"] in ROUTES})
    if len(routes) != 1:
        notes.append("ROUTE_CHANGED_OR_UNKNOWN")
    if len({r["networkGeneration"] for r in rows}) > 1:
        notes.append("NETWORK_CHANGED")
    if any(r["muted"] or r["safetyMuted"] or r["routeSwitching"] for r in rows):
        notes.append("MUTED_OR_SWITCHING")
    decoded, concealed = counts["DECODED_SAMPLES"], counts["PLC_SAMPLES"]
    total = decoded + concealed
    if not total:
        notes.append("NO_AUDIO_SAMPLES")
    return {
        "observedMs": last["elapsedRealtimeMs"] - first["elapsedRealtimeMs"],
        "rows": len(rows),
        "routes": routes,
        "counters": {k: counts[k] for k in COMMON},
        "decodedMs": decoded / 48,
        "plcMs": concealed / 48,
        "plcPercent": 100 * concealed / total if total else None,
        "bundles": bundle_summary(counts, notes),
        "notes": notes,
    }


def compare(baseline, candidate):
    before, after = baseline["plcPercent"], candidate["plcPercent"]
    return {
        "baseline": baseline,
        "candidate": candidate,
        "plcDeltaPercentagePoints": None if before is None or after is None else round(after - before, 4),
        "sameObservedRoute": len(baseline["routes"]) == 1 and baseline["routes"] == candidate["routes"],
        "limitations": "Descriptive sample ratios only. Check sender, channel, profile, notes and listening results.",
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("candidate", type=Path, nargs="?")
    parser.add_argument("--baseline-session", type=int)
    parser.add_argument("--candidate-session", type=int)
    args = parser.parse_args()
    if args.candidate is None and args.candidate_session is not None:
        parser.error("--candidate-session requires a candidate export")
    try:
        result = summarize(load_export(args.baseline), args.baseline_session)
        if args.candidate is not None:
            result = compare(result, summarize(load_export(args.candidate), args.candidate_session))
    except (OSError, KeyError, TypeError, ValueError, RecursionError):
        parser.error("Check export format, session selection, generation and cumulative counters")
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()
