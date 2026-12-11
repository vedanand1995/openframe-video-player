# Offline auto-dubbing in OpenFrame

## Processing flow

OpenFrame decodes the selected media with Android `MediaExtractor` and `MediaCodec`. It downmixes the audio to mono 16 kHz PCM and sends bounded 10-second chunks to sherpa-onnx. The app uses the multilingual Whisper Tiny int8 model with Whisper’s local translate task, which returns English text for the recognized speech. Google ML Kit then translates English into Hindi or Gujarati on the device. Android `TextToSpeech` speaks the translated cues with a matching offline voice.

| Stage | Component | Runtime behavior |
|---|---|---|
| Audio decode | Android `MediaExtractor` and `MediaCodec` | Decode the selected URI locally and stream mono 16 kHz chunks; the full soundtrack is not kept in memory. |
| Speech recognition | sherpa-onnx Android AAR 2.0.2 with multilingual Whisper Tiny int8 | Run inference locally on CPU and return English text from each 10-second audio window. |
| Translation | Google ML Kit Translation | Download the English-to-Hindi or English-to-Gujarati model on demand; run translations locally afterward. |
| Voice output | Android `TextToSpeech` | Use an installed non-network voice for the selected target language and cue it against Media3 playback. |

## Model download and privacy

The ASR files are pinned to Hugging Face revision `65176e2deb88badc814a94058666cadccc29b61c`. The encoder is 12,937,772 bytes, the decoder is 89,855,401 bytes, and the token file is 816,730 bytes. Together they total 103,609,903 bytes, or about 104 MB. The app verifies the exact file sizes and SHA-256 hashes for the encoder and decoder before accepting those files. It stores model files in private app storage and does not include them in the APK or repository.

First use requires internet access to fetch missing ASR and translation models. The Wi-Fi-only option is enabled by default and applies to both model downloads. The Android TTS engine may need a separate voice-data installation. After setup, speech recognition, translation, and voice generation run locally. OpenFrame does not upload the user's media or call a per-use speech or translation API.

## Current behavior and limits

Each 10-second recognition window becomes a dub cue. This keeps memory use bounded but makes synchronization approximate. Speech near a window boundary can be less accurate, and translation may be split mid-sentence. The dub scheduler reduces original player volume while it speaks. Voice quality and speed depend on device hardware, installed offline voices, and the source speech. The feature still needs testing on physical Android devices.

ML Kit lists Hindi and Gujarati as translation targets. Malayalam is not on its supported-language list, so OpenFrame uses Whisper’s local translate-to-English task before ML Kit translation. This route also gives the other multilingual source languages a common English intermediate.

## References

- sherpa-onnx Android local processing and prebuilt app list: https://k2-fsa.github.io/sherpa/onnx/android/prebuilt-apk.html
- sherpa-onnx Android build/model setup and native library notes: https://k2-fsa.github.io/sherpa/onnx/android/build-sherpa-onnx.html
- sherpa-onnx Kotlin offline recognizer configuration and result API: https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/master/sherpa-onnx/kotlin-api/OfflineRecognizer.kt
- sherpa-onnx offline stream waveform API: https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/master/sherpa-onnx/kotlin-api/OfflineStream.kt
- pinned multilingual Whisper Tiny model metadata and files: https://huggingface.co/api/models/csukuangfj/sherpa-onnx-whisper-tiny
- multilingual Whisper Tiny model repository: https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny/tree/main
- Google ML Kit Android on-device translation and model downloads: https://developers.google.com/ml-kit/language/translation/android
- Google ML Kit supported translation languages: https://developers.google.com/ml-kit/language/translation/translation-language-support
- Android `TextToSpeech` API and locale availability: https://developer.android.com/reference/android/speech/tts/TextToSpeech
- sherpa-onnx 2.0.2 public Android release: https://github.com/k2-fsa/sherpa-onnx/releases/tag/v2.0.2
- sherpa-onnx 2.0.2 JitPack POM: https://jitpack.io/com/github/k2-fsa/sherpa-onnx/v2.0.2/sherpa-onnx-v2.0.2.pom
