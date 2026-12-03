#!/bin/sh
# Run the converter's tests (core/src/test) on a connected phone or emulator, so they check the
# Android runtime too (its regex engine and character sets differ from the desktop JVM's).
#
#   android/tools/device_tests.sh [path/to/system_core.dic [folder/with/fonts]]
#
# Without a dictionary or fonts, the tests that need them are skipped, as on the desktop; with
# both, a test that cannot find its inputs fails instead.
set -e
cd "$(dirname "$0")/.."
DICT=$1
FONTS=$2
D=/data/local/tmp/furigana-tests

./gradlew :app:assembleDebug -Pfurigana.deviceTests --console=plain -q
adb shell "rm -rf $D && mkdir -p $D/samples $D/fonts"
adb push app/build/outputs/apk/debug/app-debug.apk $D/app.apk >/dev/null
adb push ../samples/sample.srt ../samples/sample.en.srt $D/samples/ >/dev/null
[ -n "$FONTS" ] && adb push "$FONTS"/. $D/fonts/ >/dev/null
[ -n "$DICT" ] && adb push "$DICT" $D/system.dic >/dev/null
REQUIRE=
[ -n "$DICT" ] && [ -n "$FONTS" ] && REQUIRE="FURIGANA_REQUIREALL=1"
adb shell "cd $D && $REQUIRE FURIGANA_DICT=$D/system.dic FURIGANA_FONTDIR=$D/fonts CLASSPATH=$D/app.apk" \
  "app_process / org.junit.runner.JUnitCore" \
  "io.github.topasem.furigana.core.CoreTest io.github.topasem.furigana.core.GoldenTest"
