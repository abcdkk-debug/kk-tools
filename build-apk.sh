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
    --version-code 11 --version-name 1.10 \
    "$WORK/compiled.zip"

javac -encoding UTF-8 -source 8 -target 8 -cp "$ANDROID_JAR" \
    -d "$WORK/classes" \
    $(find app/src/main/java "$WORK/gen" -name '*.java')

"$BT/d8" --lib "$ANDROID_JAR" --min-api 26 --output "$WORK/dex" \
    $(find "$WORK/classes" -name '*.class')

(cd "$WORK/dex" && zip -q ../unsigned.apk classes.dex)
"$BT/zipalign" -f -p 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"

# Sign with the persistent kk tools key (kept outside the repo, never
# committed). Every build must use this same key: Android refuses to
# install a new version over an older one signed with a different key,
# which is what per-build debug keys caused before v1.8.
KEYSTORE="${KK_TOOLS_KEYSTORE:-../../hidden_files/kk-tools-signing.keystore}"
KEY_ALIAS="${KK_TOOLS_KEY_ALIAS:-kk-tools}"
if [ ! -f "$KEYSTORE" ]; then
    echo "Signing keystore not found: $KEYSTORE" >&2
    echo "Generate it once and keep it safe; do not commit it." >&2
    exit 1
fi
: "${KK_TOOLS_KEYSTORE_PASSWORD:?set KK_TOOLS_KEYSTORE_PASSWORD}"
: "${KK_TOOLS_KEY_PASSWORD:?set KK_TOOLS_KEY_PASSWORD}"

"$BT/apksigner" sign --ks "$KEYSTORE" --ks-key-alias "$KEY_ALIAS" \
    --ks-pass "pass:$KK_TOOLS_KEYSTORE_PASSWORD" \
    --key-pass "pass:$KK_TOOLS_KEY_PASSWORD" \
    --out android-trial-app.apk "$WORK/aligned.apk"
"$BT/apksigner" verify android-trial-app.apk
echo "Built android-trial-app.apk"
