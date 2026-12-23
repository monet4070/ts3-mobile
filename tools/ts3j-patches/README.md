# TS3j production and QA patches

## Production voice compatibility

Default Debug and Release builds resolve [`com.github.monet4070:ts3j:ts3mobile-1-voice.3`](https://github.com/monet4070/ts3j/releases/tag/ts3mobile-1-voice.3)
from [the bundled Maven repository](../../libs/ts3j). The source builder checks
four compile dependencies by SHA-256, extracts the [pinned commit](../ts3j-source.lock.json)
and verifies its POM coordinates. The fork includes the former [0008](0008-voice-packet-compat.patch)
reader changes and the QA-v6 legacy Opus dispatch rules. Keep 0008 as historical
evidence. Applying it to this revision would duplicate changes.
It then runs `VoicePacketCompatProbe` over loopback. The probe stays outside the JAR.
Use JDK 17 and a fresh output directory for the independent production check.

```sh
python3 tools/build-ts3j-from-source.py --fork /path/to/ts3j --out build/ts3j-verify --verify-bundled
./gradlew -Pts3jSourceRepository="$PWD/build/ts3j-verify" :ts3-protocol:test --rerun :app:assembleRelease
python3 tools/check-release-codec.py --device emulator-5554 --check-voice
```

`--offline` uses the verified Gradle cache. The verification compares every decompressed
JAR entry and the POM. Default Gradle builds check the source revision and version
against the lock and validate both artifact hashes before compiling. Verification and QA builds must
write to a separate output directory. [The receive path](../../ARCHITECTURE.md)
describes the session marker check, authenticated rollover recovery and retry limits.
For a future revision, update the source lock and catalog to a fresh release, build with
`--out libs/ts3j` without QA flags, review the three module locks, and update the notices.
Keep the upstream tag immutable. Never publish local QA builds under the production coordinate.

## Voice timing QA

The optional `0001` modification timestamps voice and whisper after UDP receive
and normal voice after UDP send. Only the first segment of each bundle inherits
the receive timestamp, keeping the histogram at one sample per datagram. It does not measure arrival at the peer or acoustic
latency. To build the timing variant in a separate directory with cached dependencies,
run the following commands from the repository root.

```sh
python3 tools/prepare-ts3j-voice-timing.py --fork /path/to/ts3j
./gradlew -Pts3jVoiceTimingRepository="$PWD/build/ts3j-voice-timing-maven" :ts3-protocol:test :app:assembleRelease
```

The wrapper uses the full source builder and preserves `voice-timing-build.json`.
It runs the timing and compatibility probes. Omit the repository override to use the
bundled dependency without timestamps.

## Handshake-width fix candidate

Patch `0002` stays opt-in. The probe checks encoding locally. Promote only
after maintained-fork review and repeated real-server interoperability on a
separately tagged dependency; never replace `ts3mobile-1` in place.

`0002-handshake-unsigned-width.patch` adjusts only the fixed-width unsigned value
encoding in the existing handshake. The companion Java probe checks the numeric
encoder without running a network handshake. It is not packaged in the artifact.

```sh
python3 tools/build-ts3j-from-source.py --fork /path/to/ts3j \
  --out build/ts3j-width-candidate-maven --offline --handshake-width-fix
./gradlew --offline --no-build-cache \
  -Pts3jSourceRepository="$PWD/build/ts3j-width-candidate-maven" \
  :ts3-protocol:test :app:lintRelease :app:assembleRelease
```

Use a new or empty output directory. The build records the candidate patch and
JAR SHA-256 and verifies the same locked inputs. It does not change the default
artifact, rewrite the fork checkout, or publish anything. Do not combine it with
the voice timing variant or replace the immutable tag. Omit the Gradle property
to return to the default dependency.

## Independent mobile performance candidates

Run the same source builder with `--performance-candidate NAME` and a fresh
output directory. The builder verifies the pinned source and dependencies,
applies the listed changes on top of production voice compatibility, and runs the associated probes.

| Candidate | Patch inputs | Evidence |
| --- | --- | --- |
| `statistics-minute` | 0003 | Outgoing and incoming packet and byte windows after the one-second boundary |
| `packet-logging` | 0004 | Disabled hot-path packet logging avoids formatting |
| `statistics-queue` | 0003 + 0005 | Same packet and byte window probe. Compare with `statistics-minute` for write-path performance. |
| `monotonic-deadlines` | 0004 + 0006 | Connection wait across the signed monotonic clock boundary. Compare with `packet-logging` for the deadline change. |
| `voice-on-demand` | 0007 | Idle parking, first encoded frame, empty reads, one end marker and pacing after a stall |
| `voice-packet-compat` | Built into the fork | Production voice compatibility alone, including empty frames, flags and authenticated generation changes |
| `ts3mobile-2-candidate` | 0002 + 0003 + 0004 + 0005 + 0006 + 0007 | Combined local QA candidate running all five standalone Java probes (unsigned width, statistics window, monotonic deadlines/keepalive, on-demand voice sender, and voice packet compatibility). |

```sh
python3 tools/build-ts3j-from-source.py --fork /path/to/ts3j \
  --out build/ts3j-on-demand-maven --offline --performance-candidate voice-on-demand
./gradlew --offline -Pts3jSourceRepository="$PWD/build/ts3j-on-demand-maven" \
  -Pts3LocalFileProbePort=19987 :ts3-protocol:test --tests '*LocalOnDemandVoiceProbeTest'
./gradlew --offline -PperformanceQa=true -Pts3jSourceRepository="$PWD/build/ts3j-on-demand-maven" :app:assembleDebug
```

The optional local voice probe expects a fresh TeamSpeak fixture listening on
IPv4 loopback. For a device comparison, build the same Debug QA package without
the source-repository override first. Save each APK before building the other
one. The QA package is `io.github.ts3mobile.app.perfqa` and uses a separate
invite scheme and data directory. An on-demand build becomes a release
candidate only after short-press, release, route and screen-off device tests.
