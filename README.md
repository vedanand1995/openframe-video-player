# OpenFrame Video Player

OpenFrame is an original Android video/audio player. It uses Android's media library and document picker with AndroidX Media3 playback. The app has its own name, design, and implementation; it is not affiliated with or derived from MX Player.

## Implemented

- Browse local video and audio items that the user has granted media access to.
- Search the device library by file name and refresh the listing.
- Open a single video or audio file through Android's document picker.
- Play, pause, and seek with Media3's playback controls.
- Cycle playback speed through 1.00×, 1.25×, 1.50×, and 2.00×.
- Load an external SubRip (`.srt`) or WebVTT (`.vtt`) subtitle file.
- Save and restore the last playback position for a selected media URI.
- Android 6.0 (API 23) and newer.

The app requests Android media-library permissions to list device media. Choosing an individual document uses Android's system picker and does not require broad storage access.

## Offline auto-dubbing

The beta auto-dub workflow decodes the selected media locally, runs multilingual Whisper Tiny through sherpa-onnx, translates the recognized speech on-device, and speaks translated cues with Android TextToSpeech. It supports Hindi and Gujarati targets. Whisper translates the source speech to English first; ML Kit then translates English to the selected target. The app does not upload media or call a per-use speech or translation API.

First use requires an internet connection to download about 104 MB of Whisper model files and the on-device translation model. Wi-Fi-only downloads are enabled by default. The device must also have an offline Hindi or Gujarati TTS voice installed. Model download size, recognition quality, speed, and voice availability depend on the device.

Speech is currently processed in 10-second windows. Dub timing is approximate, and short speech near a window boundary may be less accurate. The feature has not yet been validated across physical Android devices.

## Build

1. Install Android Studio and Android SDK Platform 35.
2. Open this folder in Android Studio and allow Gradle sync.
3. Run the `app` configuration on a device or emulator.

From a terminal, with JDK 17 installed:

```bash
./gradlew :app:assembleDebug
```

On Windows, run `gradlew.bat :app:assembleDebug`. The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

A GitHub Actions workflow builds the debug APK on each push and pull request and uploads it as an artifact.

## Planned follow-up features

Gesture controls, folder views, phrase-level dub timing, speaker separation, translated subtitle export, subtitle styling/synchronization, audio/subtitle track selection, playlists, network streams, picture-in-picture, background playback, and a playback lock are not implemented yet. These require additional milestones; device codecs and formats can also vary by Android version and device.

## Dependencies

Playback uses AndroidX Media3 ExoPlayer and Media3 UI. AndroidX Activity provides the document-picker and permission contracts. sherpa-onnx runs the local speech model, and Google ML Kit provides on-device translation after model download. Third-party components retain their own licenses and notices.

## License

The original project code is released under the Apache License 2.0; see [LICENSE](LICENSE). Third-party components are governed by their own licenses.
