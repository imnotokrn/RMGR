# RootWatch

Offline root toolkit for LineageOS 24 (Android 17): real per-app battery share, live sockets per app, and an audit of apps holding accessibility, notification listener or device admin access.

* Kotlin, Jetpack Compose, Material 3, libsu 6.0.0
* No INTERNET permission, no services, receivers or workers. Shell commands run only when the app opens, on Refresh, or on Reset.
* Uses QUERY_ALL_PACKAGES to resolve every UID to its real app name and icon.
* Toolchain: AGP 9.5.0, Gradle 9.6.0, Kotlin 2.3.0, JDK 17, compileSdk and targetSdk 37.

## One-time signing setup

```
keytool -genkeypair -v -keystore release.jks -alias rootwatch \
  -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 release.jks        # macOS: base64 -i release.jks
```

Add four repository secrets (Settings, Secrets and variables, Actions):

| Secret | Value |
|---|---|
| KEYSTORE_BASE64 | output of the base64 command |
| STORE_PASSWORD | keystore password |
| KEY_ALIAS | rootwatch (or the alias you chose) |
| KEY_PASSWORD | key password (same as the store password for PKCS12 keystores) |

Push to `main` (or run the workflow manually). The signed APK is uploaded as the `rootwatch-release-apk` artifact.

## Local build

Put your keystore at `app/release.jks` and export the three env vars:

```
export STORE_PASSWORD=... KEY_ALIAS=... KEY_PASSWORD=...
./gradlew assembleRelease
```

Without `app/release.jks` the release build is simply unsigned.

## Check the offline claim

```
aapt2 dump permissions app/build/outputs/apk/release/app-release.apk
```

Only QUERY_ALL_PACKAGES (plus the generated DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION) should be listed.

## Notes

* If gradlew is not executable after cloning on Windows: `git update-index --chmod=+x gradlew`.
* The dumpsys parsers are tolerant but their output format varies between Android releases. If a tab shows nothing, run the command in a root shell and compare with the patterns in `data/Parsers.kt`.
