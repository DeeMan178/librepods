# Building LibrePods (Android) from source

Short version of the build instructions. See [BUILD-ru.md](BUILD-ru.md) for the
full Russian walkthrough.

## Requirements

- JDK **21**
- Android SDK with `compileSdk = 37`
- NDK **30.0.14904198**
- Python 3.8+ (translation check only)

## Steps

```bash
# 1. SDK / NDK (adjust the path to your setup)
export ANDROID_HOME="$HOME/Android/Sdk"
yes | sdkmanager --licenses
sdkmanager "platforms;android-37" "build-tools;37.0.0" "ndk;30.0.14904198"

# 2. Build a debug APK
cd android
./gradlew assembleFossDebug
# -> android/app/build/outputs/apk/foss/debug/app-foss-debug.apk

# 3. Install on a device
adb install -r app/build/outputs/apk/foss/debug/app-foss-debug.apk
```

Flavors: `foss` (GitHub/F-Droid, used by most people) and `play` (Google Play).
Build every artifact the same way CI does with `./gradlew packageReleaseArtifacts`
(output goes to `../release`).

Release signing is optional; without `RELEASE_STORE_FILE` and friends in
`android/local.properties` the release APK is unsigned.

## Translation check

```bash
python3 scripts/check_translations.py          # exits 1 on any error
python3 scripts/check_translations.py --strict # also fails on incomplete translations
```

Run it after editing any `values-*/strings.xml`. It reports missing keys,
mismatched `%s`/`%d` placeholders, invalid `value-<lang>` directory names and
`R.string.*` references that do not exist.
# touch
