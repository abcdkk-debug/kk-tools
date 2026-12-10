#!/usr/bin/env bash
# Manual debug build without Gradle: needs JDK 17 + Android SDK
# (platforms;android-34 and build-tools;34.0.0), ANDROID_HOME set.
set -euo pipefail
cd "$(dirname "$0")"

SDK="${ANDROID_HOME:?set ANDROID_HOME to your Android SDK}"
BT="$SDK/build-tools/34.0.0"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
WORK="build/manual"
rm -rf "$WORK"
mkdir -p "$WORK/gen" "$WORK/classes" "$WORK/dex"

"$BT/aapt2" compile --dir app/src/main/res -o "$WORK/compiled.zip"
# aapt2 needs a package attribute; Gradle/AGP takes it from namespace instead,
# so inject it into a build copy and leave the source manifest untouched.
sed 's|<manifest |<manifest package="com.kwok.trialapp" |' \
    app/src/main/AndroidManifest.xml > "$WORK/AndroidManifest.xml"
"$BT/aapt2" link -o "$WORK/unsigned.apk" \
    -I "$ANDROID_JAR" \
    --manifest "$WORK/AndroidManifest.xml" \
    --java "$WORK/gen" \
    --min-sdk-version 26 --target-sdk-version 34 \
    --version-code 8 --version-name 1.7 \
    "$WORK/compiled.zip"

javac -encoding UTF-8 -source 8 -target 8 -cp "$ANDROID_JAR" \
    -d "$WORK/classes" \
    $(find app/src/main/java "$WORK/gen" -name '*.java')

"$BT/d8" --lib "$ANDROID_JAR" --min-api 26 --output "$WORK/dex" \
    $(find "$WORK/classes" -name '*.class')

(cd "$WORK/dex" && zip -q ../unsigned.apk classes.dex)
"$BT/zipalign" -f -p 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"

if [ ! -f "$WORK/debug.keystore" ]; then
    keytool -genkeypair -keystore "$WORK/debug.keystore" \
        -storepass android -keypass android \
        -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi

"$BT/apksigner" sign --ks "$WORK/debug.keystore" \
    --ks-pass pass:android --key-pass pass:android \
    --out android-trial-app.apk "$WORK/aligned.apk"
"$BT/apksigner" verify android-trial-app.apk
echo "Built android-trial-app.apk"
