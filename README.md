# Neo Player

Native Android music player written in Kotlin and XML.

## Features

- Separate portrait and landscape layouts; orientation changes recreate the activity.
- Audio selection through Android's document picker, playback, seek bar and elapsed/duration display.
- Optional looping video view with its enabled state persisted.
- Landscape artwork/avatar dragging with saved X/Y coordinates.
- FFT audio visualizer using `android.media.audiofx.Visualizer` and a preallocated particle pool.

## Build

Requirements: JDK 17, Android SDK Platform 35, Android Gradle Plugin 8.7.3 and Gradle 8.9 or compatible.

From the repository root:

```sh
gradle assembleDebug
```

APK output:

`app/build/outputs/apk/debug/app-debug.apk`

The Android Gradle Plugin uses `app/src/main/AndroidManifest.xml`. The root `AndroidManifest.xml` is retained as a reference copy for the requested project layout.

## Notes

- Grant the runtime microphone/audio permission for FFT visualization. Availability can depend on device audio-effect support.
- Video visibility and selected URI are persisted; video playback position is not.
- Audio URI and playback position are restored when the activity is recreated.
