# OpenFrame Video Player

OpenFrame is a small, original Android media-player starter. It lets you choose a video or audio file through Android's system document picker and play it with Media3. It is an independent project and is not affiliated with or derived from MX Player.

## Current features

- Pick one video or audio file using Android's document picker.
- Play, pause, seek, and use the playback controls provided by Media3.
- No broad storage permission is requested; access is granted only to the item you select.
- Android 6.0 (API 23) and newer.

This starter intentionally does not include network streaming, subtitle management, background playback, playlists, or codec-specific guarantees. Those can be added as separate features.

## Build

1. Install Android Studio and Android SDK Platform 35.
2. Open this folder in Android Studio and allow Gradle sync.
3. Run the `app` configuration on a device or emulator.

From a terminal, with JDK 17 installed:

```bash
./gradlew :app:assembleDebug
```

On Windows, run `gradlew.bat :app:assembleDebug`. The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## Dependencies

Playback uses AndroidX Media3 ExoPlayer and Media3 UI. AndroidX Activity provides the document-picker contract. Their licenses and notices remain with their respective projects.

## License

The original project code is released under the Apache License 2.0; see [LICENSE](LICENSE). Third-party components are governed by their own licenses.
