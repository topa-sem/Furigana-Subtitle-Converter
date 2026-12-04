# Furigana Subtitle Converter for Android

The same converter as the desktop app, as an Android app: it turns Japanese `.srt` subtitles
into `.ass` subtitles with furigana, on the phone. It needs Android 8.0 or newer.

The conversion code is a Kotlin port of `furigana_ass`. It uses the same Sudachi dictionary and
reads fonts the same way, so for the same settings and font it writes **the same `.ass` file**
as the desktop version. The tests check this (see [Tests](#tests)).

## Install

On the phone, open the [latest release](https://github.com/topa-sem/Furigana-Subtitle-Converter/releases/latest),
download the `.apk` file under **Assets** and open it. The first time, Android asks you to allow
installing apps from your browser or file manager: allow it, then tap **Install**.

A newer version installs over the old one and keeps your settings and the dictionary.

## Build from source

Install [Android Studio](https://developer.android.com/studio) (or a JDK 17+ and the Android SDK),
then:

```
cd android
./gradlew :app:assembleDebug
```

(On Windows, `gradlew.bat`.) The APK is `app/build/outputs/apk/debug/app-debug.apk`. Install it
with `adb install app/build/outputs/apk/debug/app-debug.apk`, or copy it to the phone and open
it. You can also open the `android` folder in Android Studio and press Run.

## Make a release

1. In `app/build.gradle.kts`, raise `versionCode` (it must always go up: 1, 2, 3…) and set
   `versionName` to the new version, for example `"1.1"`. Commit and push to `main`.
2. Build the release APK:

   ```
   cd android
   ./gradlew :app:assembleRelease
   ```

   It is `app/build/outputs/apk/release/app-release.apk`. Rename it, for example to
   `FuriganaSubtitles-v1.1.apk`.
3. On GitHub, open **Releases → Draft a new release**. Under **Choose a tag**, type `v1.1` and
   pick **Create new tag on publish**, with `main` as the target. Add a title and notes, drag the
   APK into the box at the bottom, wait for the upload to finish, then click **Publish release**.

Release builds are signed with the debug key of the PC that builds them
(`~/.android/debug.keystore`, which Android Studio creates). Android installs an update over an
earlier version only if both are signed with the same key, so build every release on the same PC,
or copy that file to the new one. Otherwise people must uninstall the old version first, and lose
its settings and dictionary.

## Use

1. **Readings tab → Download.** The first time, the app downloads the Japanese dictionary
   (77 MB; 202 MB on the phone). It is the `sudachidict-core` package from PyPI, the same file
   the desktop version installs. Without internet, download that package's `.whl` file elsewhere
   and choose **Import a file…**.
2. **Files tab → Add files** or **Add folder**. A folder can hold a whole season; the app asks
   whether to include sub-folders. Subtitles that aren't Japanese are skipped and kept as
   candidates for the English track. You can also share `.srt` files to the app from a file
   manager.
3. **Convert.** By default each `.ass` is saved next to its `.srt`. Files added one by one (not
   from a folder) go to `Download/Furigana Subtitles`, because Android only lets the app write
   into folders you picked. You can also choose one output folder for everything. **Share**
   sends the new files to another app.

The other tabs match the desktop app's settings:

- **Style:** font, size, furigana size, outline, shadow, colours, resolution, with a live
  preview drawn with the real font metrics.
- **English:** adds a second subtitle (any language) at the top of the screen, found next to
  each Japanese file (`ep01.ja.srt` ↔ `ep01.en.srt`, episode numbers, `English/` sub-folders) or
  from a file or folder you choose. The Files tab shows each match.
- **Readings:** katakana furigana, and your own readings (word, then its reading), which always
  win. Paste them in, or load a `user_dict.tsv` like the desktop one.

## Fonts

As on the desktop, **the font must be installed where the video is played**, because the
furigana are placed for that exact font.

- To watch on the phone (mpv-android, VLC, MX Player…), keep the default: Noto Sans CJK JP,
  which every Android phone has.
- To watch on a PC or TV, pick a font that is installed there. Copy its `.ttf`/`.otf`/`.ttc`
  file to the phone and add it under **Style → Add a font file…** (for example `YuGothB.ttc`
  from `C:\Windows\Fonts` for Yu Gothic Bold).

Players find an `.ass` file that has the same name as the video and sits next to it, or you can
load it from the player's subtitle menu.

## Project layout

- `core/`: the converter in plain Kotlin (no Android code): SRT parsing, readings with
  [Sudachi](https://github.com/WorksApplications/Sudachi), number readings, font measurement
  (a small OpenType reader that matches fontTools), layout and ASS output. Each file names the
  Python module it ports.
- `app/`: the Android app (Jetpack Compose): files through the system file picker, dictionary
  download, the preview renderer and the settings.
- `tools/make_golden.py`: writes the reference results the tests compare against, using the
  Python converter.
- `tools/device_tests.sh`: runs the converter's tests on a connected phone or emulator.

## Tests

```
cd android
./gradlew :core:test -Pfurigana.dict=/path/to/system.dic -Pfurigana.fontDir=/path/to/fonts
```

The tests compare readings, number readings, file-name matching, font metrics and 63 complete
`.ass` files with the results of the Python converter in
`core/src/test/resources/golden/`. Tests that need the dictionary (`system.dic` from the
`sudachidict_core` Python package) or fonts are skipped when those aren't given. The fonts used
are listed in `tools/make_golden.py`; any of them that are found are compared.

To run the same tests on Android's runtime, whose regular expressions and character sets differ
from the desktop JVM's:

```
android/tools/device_tests.sh /path/to/system.dic /path/to/fonts
```

After changing the Python converter, regenerate the reference results with
`python android/tools/make_golden.py /path/to/fonts`.
