"""Build and verify a separate TS3 Mobile Performance QA APK from the maintained TS3j fork."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import runpy
import shutil
import subprocess
import sys
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
BUILDER = ROOT / "tools/build-ts3j-from-source.py"
CANDIDATE = "ts3mobile-2-candidate"
QA_ID = "io.github.ts3mobile.app.perfqa"


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def verify_source(repository):
    spec = runpy.run_path(str(BUILDER))
    evidence = json.loads((repository / "ts3j-source-build.json").read_text())
    patches = {
        name: digest(BUILDER.parent / "ts3j-patches" / name)
        for name in spec["PERFORMANCE_CANDIDATES"][CANDIDATE]
    }
    probes = [name for _, name in spec["PERFORMANCE_PROBES"][CANDIDATE]]
    jar, = repository.rglob("ts3j-*.jar")
    if (evidence.get("performanceCandidate") != CANDIDATE
            or evidence.get("sourceCommit") != spec["BASE"]
            or evidence.get("performancePatchSha256") != patches
            or evidence.get("performanceProbes") != probes
            or evidence.get("jarSha256") != digest(jar)):
        raise RuntimeError("TS3j candidate source, patches, probes or artifact do not match")
    return evidence


def verify_apk(apk):
    # The adapter references signalMicrophone even with the old JAR. Check private implementation
    # symbols unique to the maintained fork too, and only in DEX (never assets or resource strings).
    missing = {b"signalMicrophone", b"eventDrivenMicrophone", b"runOnDemand", b"monotonicNanos"}
    with zipfile.ZipFile(apk) as archive:
        for name in archive.namelist():
            if name.startswith("classes") and name.endswith(".dex") and "/" not in name:
                dex = archive.read(name)
                missing = {symbol for symbol in missing if symbol not in dex}
    if missing:
        raise RuntimeError("Candidate sender or clock missing from APK DEX")


def build(fork, offline):
    output = ROOT / "build/mobile-candidate"
    output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output) as folder:
        repository = Path(folder) / "maven"
        options = ["--offline"] if offline else []
        subprocess.run([sys.executable, BUILDER, "--fork", fork.resolve(), "--out", repository,
                        "--performance-candidate", CANDIDATE, *options], cwd=ROOT, check=True)
        evidence = verify_source(repository)
        gradle = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
        subprocess.run([gradle, *options, "-PperformanceQa=true", f"-Pts3jSourceRepository={repository}",
                        ":ts3-protocol:test", ":app:assembleDebug", ":app:assembleDebugAndroidTest"],
                       cwd=ROOT, check=True)
        products = ROOT / "app/build/outputs/apk"
        metadata = json.loads((products / "debug/output-metadata.json").read_text())
        if metadata["applicationId"] != QA_ID:
            raise RuntimeError("Refusing to export a non-QA application")
        apk = products / "debug/app-debug.apk"
        tests = products / "androidTest/debug/app-debug-androidTest.apk"
        verify_apk(apk)
        evidence.update(applicationId=QA_ID, apkSha256=digest(apk), androidTestSha256=digest(tests))
        for source, name in [(apk, "TS3-Mobile-Performance-QA.apk"), (tests, "androidTest.apk")]:
            staged = Path(folder) / name
            shutil.copyfile(source, staged)
            staged.replace(output / name)
        manifest = Path(folder) / "evidence.json"
        manifest.write_text(json.dumps(evidence, indent=2) + "\n")
        manifest.replace(output / manifest.name)
        print(f"Verified {output / 'TS3-Mobile-Performance-QA.apk'}  SHA-256 {evidence['apkSha256']}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--fork", type=Path, required=True, help="Local TS3j Git checkout containing the pinned source commit")
    parser.add_argument("--offline", action="store_true", help="Require previously cached and verified dependencies")
    args = parser.parse_args()
    build(args.fork, args.offline)
