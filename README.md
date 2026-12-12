# Sambhav Gallery

A gallery app for Android with a PIN-protected private folder.

## Features
- Photos, videos and albums, with photo and video editing
- Recycle bin or permanent delete, and clean-up tools
- Face albums
- Private folder with encrypted files, opened by PIN or biometrics

## Built with
Kotlin, Jetpack Compose, ONNX Runtime

## Build
The face models are not in this repository. Download `buffalo_s.zip` from the [InsightFace releases](https://github.com/deepinsight/insightface/releases/tag/v0.7) and copy `det_500m.onnx` and `w600k_mbf.onnx` into `app/src/main/assets/`. InsightFace models are for **non-commercial use only**.

Needs the Android SDK and JDK 17 or newer (Android 10+ phone). Open the project in Android Studio, or see `build-release.ps1` for a signed release build (adjust the paths at the top).

This is a personal project.
