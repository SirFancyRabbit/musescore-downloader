# MuseScore PDF Browser for Android

A separate Kotlin Android app. It does not package or execute the Chrome extension.

## First-version features
- Opens MuseScore in an Android WebView.
- Address bar, Back, Forward, Refresh and Home controls.
- Uses Android DownloadManager for PDF links exposed by the page.
- Saves completed PDFs to the device Downloads folder.
- Uses the WebView user agent and page cookies for normal authenticated downloads.

The app only handles PDF links exposed to the browser and that the signed-in user is permitted to download. It does not extract private media URLs, defeat access controls, or unlock restricted scores. JavaScript/blob-based or app-specific download flows are not supported by this basic version.

## Build locally
Requirements: Android Studio or Android SDK, JDK 17, and Gradle 8.9.
From the android-app directory run:

    gradle assembleDebug

APK output: app/build/outputs/apk/debug/app-debug.apk

## Build with GitHub Actions
The workflow at .github/workflows/android-apk.yml runs when the Android project changes, or can be started manually from the Actions tab. Download the musescore-pdf-browser-debug-apk artifact from the completed run. This is a debug APK for testing, not a Play Store release.
