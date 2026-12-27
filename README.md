# PetronusOperationalCentre

PetronusOperationalCentre (MCC) brings task management, local journals and eight small Python projects to Android. This source kit builds **0.8.38 (55)** for Android 10 and later. It contains no personal records, shared board address or release signing key.

Only English input is supported.

## Try it locally

Open Sport and select **Log workout**. Enter `10 burpees and 2 km walking`, tap **Run** and note the date in the result. Return to Sport, open **Workout summary**, select the `day` period and enter that date. Tap **Run** to see your daily totals.

Plate and Plate Core keep separate food diaries. In either diary you can add a dish by hand and attach a photo. Plate Core reads English labels using bundled resources. The Android app cannot download the Food-101 model, even with an internet connection. Enter the dish manually. The standalone browser builds can download the model on first use. The [WebView](android/app/src/main/kotlin/mcc/app/ui/screens/DigitalPlateWeb.kt) loads local assets only.

## Build the app

Install JDK 17, Android SDK Platform 35 and the Android build tools. Set `ANDROID_HOME` or add `sdk.dir` to a local `android/local.properties` **after** verifying the clean tree. The verifier only needs Python 3.11 or later.

Compare the ZIP's SHA-256 with a checksum obtained separately. Extract into an empty directory and run the commands below from the project root. Strict mode checks listed files, rejects extra files and symbolic links, and skips only a regular root `.git` directory. Once you have local settings or build output, omit `--strict` to verify just the listed files. An internal manifest alone cannot establish the origin of the archive.

### Linux and macOS

```sh
python3 verify.py --strict
cd android
bash gradlew --max-workers=2 :app:assembleDebug
```

### Windows PowerShell

```powershell
py -3 verify.py --strict
Set-Location android
.\gradlew.bat --max-workers=2 :app:assembleDebug
```

The wrapper downloads Gradle 8.11.1 and missing dependencies on the first run. Find the debug APK in `android/app/build/outputs/apk/debug/`. Without signing settings, `:app:assembleRelease` produces an unsigned APK under `release/`. Run `:core:test :fm:testDebugUnitTest` from the Android directory using the same wrapper.

Use an empty Android test profile with WebView. The package ID is `dev.mcc.app`. A build signed with another key cannot update an existing installation. Uninstalling the existing app can erase its local records.

### Offline Windows build

Set `JAVA_HOME` and `ANDROID_HOME` in a separate profile with an empty Android settings folder. Cache the wrapper distribution and dependencies in advance. If using a read-only dependency cache, set `GRADLE_RO_DEP_CACHE` to the directory containing `modules-2`. From `android`, run

```powershell
$jdk = $env:JAVA_HOME.Replace('\', '/')
.\gradlew.bat --offline --no-daemon --no-build-cache --no-watch-fs --max-workers=2 `
  "-Pkotlin.compiler.execution.strategy=in-process" `
  "-Porg.gradle.java.installations.auto-detect=false" `
  "-Porg.gradle.java.installations.auto-download=false" `
  "-Porg.gradle.java.installations.paths=$jdk" :app:assembleDebug
```

This disables automatic JDK downloads, file watching, build caching and daemon reuse. The Android Gradle plugin may generate a debug key in this profile. A new debug key changes the APK checksum.

## Project guide

- [Android](android) contains the app, core, file manager, adapters and built web assets. Building the APK does not require npm.
- [Modules](android/core/src/main/kotlin/mcc/core/ui/Modules.kt) lists the available screens. The [project catalogue](android/app/src/main/assets/projects/catalog.json) defines local actions for News, Sport, Navigation, Money, Goals, Documents, Learning and Digital Household.
- [Plate builds](web/plates/README.md) explains how to rebuild both food diaries and verify their combined assets.
- [Web modules](web/modules/README.md) covers Typing and Digital Plate, including the mobile adaptations.
- [Verification](verify.py) checks the [root manifest](SHA256SUMS), [dependency manifest](notices/misc/SHA256SUMS), [runtime manifest](notices/runtime/SHA256SUMS), web assets and eight project entries.

## Data and external services

Review the [Android permissions](android/app/src/main/AndroidManifest.xml) before enabling microphone, notifications, network, file access, Termux commands or package installation. Use sample records and photos for testing.

The [record list generator](android/tools/gen_whitelist.py) uses [whitelist.json](android/core/src/main/resources/mcc/whitelist.json) to keep the Kotlin and Python definitions consistent. To check the generated files without writing to the tree, run `python3 android/tools/gen_whitelist.py --check` from the repository root.

[Termux adapters](android/mcc-side/bridge) are included. Desktop services, external commands and the board publisher are separate. The [board reader](android/app/src/main/assets/mcc_agenda_board.py) sets `REMOTE = None` and stops before exchanging data until a trusted source is configured. Remote sync and external models require separate setup.

## Licence

[PolyForm Noncommercial 1.0.0](LICENSE) applies to our code. This licence does not grant commercial use. See [Third-party materials](THIRD_PARTY.md) for individual terms.

Required Notice: Copyright 2026 Maksim Barziankou (MxBv)

The PolyForm Noncommercial 1.0.0 licence in the root covers our own code only. Every library, font, data set and model in this repository belongs to its authors and is distributed on the terms its authors set. We do not change those terms and grant no rights to other people's code. THIRD_PARTY.md lists the components and their licences. Before you use this project, check the terms of every component. If the terms of a component do not suit you, or you are not prepared to meet them, remove or replace that component. You are responsible for meeting third-party licences in your use of this project.
