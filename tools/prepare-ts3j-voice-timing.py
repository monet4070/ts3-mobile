"""Build the timing QA variant on top of the same pinned TS3j voice fixes as Release."""

import argparse
import json
from pathlib import Path
import subprocess
import sys


def main():
    repository = Path(__file__).resolve().parent.parent
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--fork", type=Path, required=True, help="Local checkout containing the pinned source commit")
    parser.add_argument("--out", type=Path, default=repository / "build/ts3j-voice-timing-maven")
    args = parser.parse_args()
    subprocess.run([sys.executable, repository / "tools/build-ts3j-from-source.py", "--fork", args.fork,
                    "--out", args.out, "--voice-timing", "--offline"], check=True)
    # Preserve the existing timing tool's evidence file for consumers.
    build = json.loads((args.out / "ts3j-source-build.json").read_text())
    evidence = {"sourceCommit": build["sourceCommit"], "patchSha256": build["voiceTimingPatchSha256"],
                "jarSha256": build["jarSha256"]}
    (args.out / "voice-timing-build.json").write_text(json.dumps(evidence, indent=2) + "\n")
    print("Use only for local QA: -Pts3jVoiceTimingRepository=" + str(args.out.resolve()))


if __name__ == "__main__":
    main()
