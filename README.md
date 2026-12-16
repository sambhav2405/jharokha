# Jharokha

A gallery app for Android with a PIN-protected private folder.

**[Download the APK](https://github.com/sambhav2405/jharokha/releases/latest)**

## Features
- Photos, videos and albums, with photo and video editing
- Recycle bin or permanent delete, and clean-up tools
- Face albums
- Private folder with encrypted files, opened by PIN or biometrics

## Under the hood
- Private folder files are encrypted with AES-256-GCM, streamed in 1 MB segments so large videos work
- The key is protected by the PIN and the Android Keystore, with an optional recovery key
- Android backup is turned off

## Built with
Kotlin, Jetpack Compose, ONNX Runtime

## Build
The face models are not in this repository. Download `buffalo_s.zip` from the [InsightFace releases](https://github.com/deepinsight/insightface/releases/tag/v0.7) and copy `det_500m.onnx` and `w600k_mbf.onnx` into `app/src/main/assets/`. InsightFace models are for **non-commercial use only**.

Needs the Android SDK and JDK 17 or newer (Android 10+ phone). Open the project in Android Studio, or see `build-release.ps1` for a signed release build (adjust the paths at the top).

This is a personal project.
