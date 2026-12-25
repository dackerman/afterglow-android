# Afterglow for Android

Build and edit live wallpapers on Android 10 or later. The Android client is free and MIT licensed. You can build, modify, and use it locally without an account. The hosted Studio and cloud storage service are separate.

[Download the official APK](https://afterglow.ackermansoftware.com/afterglow.apk) · [Release verification](https://afterglow.ackermansoftware.com/android) · [Agent API](https://afterglow.ackermansoftware.com/llms.txt)

## Audit before installation

Start with [AndroidManifest.xml](app/src/main/AndroidManifest.xml), [build-apk.sh](build-apk.sh), and the [Java sources](app/src/main/java/com/afterglow/wallpaper). The build uses Bash, the JDK, zip and Android SDK command-line tools. The included web/public files are the four graphics assets packaged in the APK.

- StudioActivity handles the system picker, editing, wallpaper confirmation, and shared transfers. WallpaperGallery fetches public demos on opening the library. This sends network requests even when signed out.
- IconMapView processes screenshots locally. Saved maps contain coordinates. WallpaperTilt and WallpaperEngineService handle sensors and touch input.
- CloudSyncClient makes HTTPS calls for demos, temporary transfers and optional private sync. A transfer requires a download confirmation. Its token goes only to the built-in service.
- CloudSession stores credentials encrypted using Android Keystore. CloudUploads queues new and edited wallpapers, including selected original media, for the paired account. Pending local creations may upload at pairing. Disconnect to stop sync. Internet, network status and boot permissions support downloads and persisted background jobs.
- PresetStore keeps media and settings in app storage. The app uses system pickers instead of requesting broad photo access.

If you ask an agent to review the app, give it the matching release tag. Ask it to inspect permissions, exported components, data flows, network destinations and the build script, then compare a clean rebuild with the downloaded APK. A code review cannot guarantee safety.

## Build and compare

Use Bash 4+, JDK 17, Android SDK Build Tools 36.0.0, Android platform android-37.0, zip and Python 3. Point ANDROID_SDK_ROOT at the SDK. Override WALLPAPER_ANDROID_JAR if your SDK path differs. Use the tool versions recorded in RELEASE.txt for comparisons.

```sh
./build-apk.sh
curl -fSLo official.apk https://afterglow.ackermansoftware.com/afterglow.apk
sha256sum official.apk
"$ANDROID_SDK_ROOT/build-tools/36.0.0/apksigner" verify --print-certs official.apk
python3 compare-apks.py official.apk build/afterglow.apk
```

Compare the downloaded file hash and signing certificate SHA-256 with RELEASE.txt at the matching tag. The URL serves the latest release. The comparison script checks every uncompressed entry except the APK signing metadata. A different toolchain may change the compiled files. Investigate any mismatch before installing.

## Make your own version

Edit the Java, XML or shader files, rebuild, and install on a test device with `adb install -r build/afterglow.apk`. The script creates a local development key with a public development password. Never publish that key or use it as a production credential. Android requires the same signing key to update an installation. A self-signed build cannot update the official app. Uninstalling clears local drafts, so use an emulator or a separate test device.

Only share media you have permission to distribute. The license covers this repository, not other users’ wallpapers or the hosted service.
