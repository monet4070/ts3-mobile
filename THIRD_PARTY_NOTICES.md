# Third-Party Notices

TS3 Mobile incorporates or depends on the following third-party software. Each
component remains subject to its own license.

## ts3j

- Project: [Manevolent/ts3j](https://github.com/Manevolent/ts3j)
- Maintainer fork: [monet4070/ts3j](https://github.com/monet4070/ts3j)
- Bundled artifact: [`com.github.monet4070:ts3j:ts3mobile-1-voice.3`](https://github.com/monet4070/ts3j/releases/tag/ts3mobile-1-voice.3) ([manifest](libs/ts3j/ts3j-source-build.json))
- Pinned revision: `10a8696ffa8907395bb62c3977ef60ebf5f7b837`
- License: Apache License 2.0

The maintained fork includes the changes previously distributed as
[patch 0008](tools/ts3j-patches/0008-voice-packet-compat.patch) for voice
and whisper flags, body bounds, session markers and authenticated generation
recovery. It also normalizes legacy Opus prefixes and dispatches bundled
voice segments. The `ts3mobile-1` base tag remains unchanged.
See [source verification](CONTRIBUTING.md#verify-the-bundled-ts3j-dependency).

The Apache License 2.0 text is included in this repository as [LICENSE](LICENSE).

## libopus

- Project: [Xiph.Org Opus](https://opus-codec.org/)
- Version: 1.6.1, built from the official source archive with pinned SHA-256
- Source and comparison hashes: [Opus source lock](tools/opus-compat.lock.json)
- Build configuration: [source](audio-opus/src/main/cpp/opus-source.cmake) and
  [options](audio-opus/src/main/cpp/opus-options.cmake); DRED, deep PLC and OSCE disabled
- License: BSD 3-Clause
- License text: [app/src/main/assets/licenses/libopus.txt](app/src/main/assets/licenses/libopus.txt)

## RNNoise

- Project: [Xiph.Org RNNoise](https://gitlab.xiph.org/xiph/rnnoise)
- Model/source release: v0.2, vendored from revision `904a876d`
- License: BSD 3-Clause
- License text: [app/src/main/assets/licenses/rnnoise.txt](app/src/main/assets/licenses/rnnoise.txt)
- Vendored provenance: [audio-opus/src/main/cpp/third_party/rnnoise/VERSION.md](audio-opus/src/main/cpp/third_party/rnnoise/VERSION.md)

## Optional APM development experiment

- Project: [freedesktop webrtc-audio-processing](https://gitlab.freedesktop.org/pulseaudio/webrtc-audio-processing/), standalone release 1.3; WebRTC BSD 3-Clause with its PATENTS grant.
- Dependency: Abseil 20230125.1, Apache License 2.0; its Meson wrap patch is fixed separately.
- Exact source URLs and SHA-256 values: [experiment lock](tools/apm-experiment.lock.json).
- The [explicit development build](tools/build-apm-experiment.py) preserves WebRTC,
  PATENTS, Abseil, PFFFT, Ooura FFT, SPL sqrt, FFT and RNNoise VAD notices next to
  its outputs in `build/apm-experiment/notices/`. Distribute these with experimental binaries.
- This APM snapshot and its bundled VAD are separate from the existing RNNoise
  suppressor. AGC1/AGC2 are disabled in the prototype. Default builds contain no APM binary.
- Build tooling: Meson 1.5.2 (Apache License 2.0); the pinned wheel retains its license metadata.

## Lucide icons

- Project: [Lucide](https://lucide.dev/), [source](https://github.com/lucide-icons/lucide)
- Source package: `lucide-static` 0.468.0 from the npm registry
- License: ISC (includes the upstream Feather copyright attribution)
- License text: [app/src/main/assets/licenses/lucide.txt](app/src/main/assets/licenses/lucide.txt)
- Selected 24-unit SVGs are converted to Android vector drawables under
  `app/src/main/res/drawable/ic_lucide_*`, using 1.75-unit rounded strokes.
- Visual theme reference: [TailSync](https://github.com/monet4070/TailSync),
  warm Canvas palette; no TailSync artwork is bundled.

## Release-note Markdown

- Project: [Markwon](https://github.com/noties/Markwon), version 4.6.2
- Modules: core, tables, task lists and strikethrough; Apache License 2.0
  (license text: [LICENSE](LICENSE)). No HTML, image-loader or WebView plugin is included.
- Parser: [commonmark-java](https://github.com/atlassian/commonmark-java), version 0.13.0,
  including its GFM tables and strikethrough extensions; BSD 2-Clause.
- Parser license: [app/src/main/assets/licenses/commonmark.txt](app/src/main/assets/licenses/commonmark.txt).
- Exact resolved dependencies remain pinned in `app/gradle.lockfile`.

## Built-in English voice cue audio

- Voice model: [Kokoro-82M](https://huggingface.co/hexgrad/Kokoro-82M) (`kokoro-multi-lang-v1_0` FP32, speakers `af_kore` and `af_heart`)
- License: Apache License 2.0 (license text: [LICENSE](LICENSE))
- Assets: 7 pre-rendered 48 kHz mono Ogg/Opus clips under `app/src/main/res/raw/cue_voice_*.ogg` (~69 KiB total), decoded offline using the bundled `libopus` library. No proprietary TeamSpeak sound files are bundled.

## First-party artwork and documentation

The project's original poke, away and add icons are first-party artwork under
the repository's Apache License 2.0, distinct from the Lucide assets above.
Documentation screenshots use synthetic UI fixtures; no private server or
participant content is included. See [image provenance](docs/images/README.md).

## Android and Kotlin libraries

The project also depends on AndroidX (including ExifInterface), Jetpack Compose,
Kotlin, kotlinx.coroutines, and JSpecify components distributed under the Apache License 2.0.
Exact versions are declared in `gradle/libs.versions.toml` and resolved by
Gradle. Their copyright notices and source distributions are available from
their respective upstream projects.

No TeamSpeak artwork, logos, or proprietary client source code is included in
this repository.
