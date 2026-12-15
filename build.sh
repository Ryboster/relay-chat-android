#!/usr/bin/env bash
# Builds relay-chat.apk without Gradle, using the Android SDK build tools.
set -euo pipefail
cd "$(dirname "$0")"

if [ -n "${JAVA_HOME:-}" ]; then
  export PATH="$JAVA_HOME/bin:$PATH"
fi

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/tmp/opencode/android-sdk}}"
BT="$SDK/build-tools/34.0.0"
ANDROID_JAR="$SDK/platforms/android-33/android.jar"
OUT=build
LIBS=libs

if [ ! -f "$ANDROID_JAR" ]; then
  echo "Android SDK not found at $SDK (need platforms;android-33 and build-tools;34.0.0)" >&2
  exit 1
fi

rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex" "$OUT/lib-classes"

"$BT/aapt2" compile --dir res -o "$OUT/res.zip"

"$BT/aapt2" link \
  -o "$OUT/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest AndroidManifest.xml \
  -R "$OUT/res.zip" \
  --java "$OUT/gen" \
  --auto-add-overlay

CP="$ANDROID_JAR"
for j in "$LIBS"/*.jar; do
  [ -f "$j" ] || continue
  CP="$CP:$j"
done

javac -source 8 -target 8 -parameters -Xlint:-options \
  -classpath "$CP" \
  -d "$OUT/classes" \
  $(find src "$OUT/gen" -name '*.java')

# Dex app classes + third-party jars (Java-WebSocket, etc.)
D8_IN=()
while IFS= read -r -d '' f; do D8_IN+=("$f"); done < <(find "$OUT/classes" -name '*.class' -print0)
for j in "$LIBS"/*.jar; do
  [ -f "$j" ] || continue
  D8_IN+=("$j")
done

"$BT/d8" --lib "$ANDROID_JAR" --output "$OUT/dex" "${D8_IN[@]}"

cp "$OUT/base.apk" "$OUT/unaligned.apk"
(cd "$OUT" && zip -q -j unaligned.apk dex/classes.dex)
# Multidex if d8 emitted more
if ls "$OUT"/dex/classes*.dex >/dev/null 2>&1; then
  for dex in "$OUT"/dex/classes*.dex; do
    base=$(basename "$dex")
    (cd "$OUT" && zip -q -j unaligned.apk "dex/$base")
  done
fi

"$BT/zipalign" -f 4 "$OUT/unaligned.apk" "$OUT/aligned.apk"

if [ ! -f debug.keystore ]; then
  keytool -genkeypair -keystore debug.keystore -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US"
fi

"$BT/apksigner" sign \
  --ks debug.keystore --ks-pass pass:android --key-pass pass:android \
  --ks-key-alias androiddebugkey \
  --out "$OUT/relay-chat.apk" "$OUT/aligned.apk"

"$BT/apksigner" verify --print-certs "$OUT/relay-chat.apk" | head -3
ls -lh "$OUT/relay-chat.apk"
