#!/usr/bin/env bash
set -euo pipefail

PROJECT="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"
JDK="${JAVA_HOME:-/opt/homebrew/opt/openjdk@17}"
BT="$SDK/build-tools/34.0.0"
AJAR="$SDK/platforms/android-34/android.jar"
OUT="$PROJECT/.build-apk"

rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

# Inject package attr only on the temp manifest so Gradle/AGP 8.7 source manifest stays clean
sed 's/<manifest /<manifest package="dev.t310companion" /' \
  "$PROJECT/app/src/main/AndroidManifest.xml" > "$OUT/AndroidManifest.xml"

"$BT/aapt2" compile --dir "$PROJECT/app/src/main/res" -o "$OUT/res.zip"
"$BT/aapt2" link \
  -I "$AJAR" \
  --manifest "$OUT/AndroidManifest.xml" \
  -A "$PROJECT/app/src/main/assets" \
  --java "$OUT/gen" \
  --min-sdk-version 28 \
  --target-sdk-version 34 \
  --version-code 5 \
  --version-name 1.2.1 \
  -o "$OUT/unsigned.apk" \
  "$OUT/res.zip"

"$JDK/bin/javac" -encoding UTF-8 -source 1.8 -target 1.8 \
  -cp "$AJAR" \
  -d "$OUT/classes" \
  "$OUT/gen/dev/t310companion/R.java" \
  "$PROJECT"/app/src/main/java/dev/t310companion/*.java

JAVA_HOME="$JDK" "$BT/d8" --lib "$AJAR" --min-api 28 --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')

cp "$OUT/unsigned.apk" "$OUT/with-dex.apk"
(cd "$OUT/dex" && zip -q "$OUT/with-dex.apk" classes.dex)

"$BT/zipalign" -f -p 4 "$OUT/with-dex.apk" "$OUT/aligned.apk"

KEYSTORE="${KEYSTORE:-$PROJECT/debug.keystore}"
if [ ! -f "$KEYSTORE" ]; then
  mkdir -p "$(dirname "$KEYSTORE")"
  "$JDK/bin/keytool" -genkeypair -noprompt \
    -keystore "$KEYSTORE" \
    -storepass android -keypass android \
    -alias androiddebugkey \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US"
fi

JAVA_HOME="$JDK" "$BT/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-pass pass:android \
  --key-pass pass:android \
  --ks-key-alias androiddebugkey \
  --out "$PROJECT/Realme-T310-X.apk" \
  "$OUT/aligned.apk"

JAVA_HOME="$JDK" "$BT/apksigner" verify "$PROJECT/Realme-T310-X.apk"
echo "Built: $PROJECT/Realme-T310-X.apk"
