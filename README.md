# Anilili Hebrew TV

An English-language Android TV player based on [Anilili](https://github.com/sanilili/Anilili) and its MIT-0 TV code. This edition uses the application ID `com.anilili.hebrewtv` and installs alongside Anilili. Android TV OS 7.0 or later is required.

## Add an episode

Open **Add episode**, then choose a video and its English subtitle file or enter authorized direct HTTPS URLs. An HTTPS VOD HLS manifest can also provide a separate, unencrypted English WebVTT rendition. Choose **Play subtitle demo** to try the original bundled example without a network connection.

Enter the AniList media ID, season and episode to match your subtitle library. A name such as `anilist-123-S01E02.mp4` supplies those fields automatically. Each season should use its listing's AniList ID and the same numbering used by your packs. An optional video version helps choose among releases with the same episode identity.

Open **Captions** to switch between original English and Hebrew, start or cancel translation, or adjust timing in quarter-second steps. A reliable library match selects Hebrew automatically. When no library match qualifies, English remains selected. **Translate to Hebrew** uses the installed on-device OPUS-MT model as needed. **Automatic Hebrew** also prepares the next queued episode while playback is ready. It pauses with the app.

The first OPUS-MT use downloads about 143 MiB of public, SHA-256-pinned model files. Subtitle inference runs on the TV with two worker threads, one translation job at a time and a bounded local cache. There is no translation API key or per-use charge. The app contacts the selected media hosts and the model's Hugging Face download host as needed.

## Subtitle packs

Choose **Import subtitle pack** and open an `.ahtvpack` file using a TV file picker. The Android system file picker must be available. The app stores paired dialogue and original timings in SQLite. A subtitle version with identical normalized dialogue reuses the Hebrew lines directly with the current source's cue times. Other versions use anchored sequence alignment with text similarity and split/merge handling. Low-confidence or ambiguous matches stay in English. Alignment only supports recognized English sidecars or supported HLS renditions.

The public APK contains an original synthetic demo pack. Import your own authorized packs or bundle packs for which you have distribution rights. See [prepare a season with Codex](docs/hebrew-subtitle-packs.md) for the manifest, prompts, glossary and pack format.

## Build and test

Use JDK 17, Android SDK 36 and Android Build Tools 35.0.1.

```sh
./gradlew :app:testTvDebugUnitTest :app:assembleTvRelease --no-configuration-cache
python3 -m unittest discover -s scripts -p 'test_hebrew_pack.py'
```

The TV release task produces a universal APK with ARMv7, ARM64, x86 and x86-64 native libraries. The release APK is signed separately. Keep your release keystore outside the repository and use the same key for updates. The GitHub Actions workflow is **Anilili_Hebrew_TV_CI**.

The offline engine uses [Helsinki-NLP OPUS-MT](https://huggingface.co/Helsinki-NLP/opus-mt-en-he), a pinned [Apache-2.0 quantized export](https://huggingface.co/sivelsguy/opus-mt-en-he-onnx/tree/fc3befc3af12cd004ae65e9c36ea77858c19157c) and [ONNX Runtime](https://onnxruntime.ai/). The English demo text, translations and generated video are original and dedicated under CC0. Use only media and subtitle files you have permission to access and translate.
