# MuseScore PDF Browser for Android

An Android WebView browser with the MuseScore Downloader's **generated-PDF** feature built in.

## Download a generated score PDF

1. Install and open the APK.
2. Sign in to MuseScore in the app, then open a score page.
3. Tap **Download Generated PDF** in the app toolbar.
4. The app runs the same score-page image retrieval and `pdfmake` generation code used by the browser extension.
5. The generated PDF is saved to the device's **Downloads** folder.

This button does not follow MuseScore's own PDF download links. It builds the PDF from the score-page images available to the signed-in browser session. It does not unlock restricted scores or bypass MuseScore access controls.

The APK also keeps a normal browser address bar with Back, Forward, Refresh and Home controls.

## Build locally

Requirements: Node.js 22, JDK 17, Android SDK, and Gradle 8.9.

From the repository root:

    npm ci
    npm run build:android
    cd android-app
    gradle assembleDebug

The JavaScript bundle is generated at `android-app/app/src/main/assets/musescore-downloader.js` before the Android build.

APK output: `android-app/app/build/outputs/apk/debug/app-debug.apk`

## Build with GitHub Actions

The workflow at `.github/workflows/android-apk.yml` builds the JavaScript bundle and APK. It runs when the Android app, its PDF-generation code, or its build configuration changes, and can also be started manually from the Actions tab. Download the `musescore-pdf-browser-debug-apk` artifact from the completed run. This is a debug APK for testing, not a Play Store release.
