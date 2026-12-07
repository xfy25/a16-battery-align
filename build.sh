#!/usr/bin/env bash
# Builds the Xposed module APK without Gradle: javac -> d8 -> aapt2 -> zipalign -> apksigner.
#
# The libxposed API is compiled once into a jar and used only as a compile-time classpath.
# It is NOT packaged: the framework supplies those classes at runtime. The API sources use
# Java 17 features (sealed interfaces, records) so they must not be compiled at --release 11.
set -euo pipefail

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ]; then
  echo "ANDROID_HOME is not set" >&2
  exit 1
fi
BT="$SDK/build-tools/35.0.0"
ANDROID_JAR="$SDK/platforms/android-35/android.jar"
LIBXPOSED_VER="102.0.0"
OUT=build

for p in "$BT/d8" "$BT/aapt2" "$BT/zipalign" "$BT/apksigner" "$ANDROID_JAR"; do
  [ -e "$p" ] || { echo "missing: $p" >&2; exit 1; }
done

rm -rf "$OUT" dist
mkdir -p "$OUT/api-classes" "$OUT/module-classes" "$OUT/libxposed-src" dist

echo "== fetching libxposed api sources"
curl -fsSL -o "$OUT/api-sources.jar" \
  "https://repo1.maven.org/maven2/io/github/libxposed/api/${LIBXPOSED_VER}/api-${LIBXPOSED_VER}-sources.jar"
( cd "$OUT/libxposed-src" && unzip -qo ../api-sources.jar )

echo "== compiling libxposed api (java 17)"
{ find src/stubs -name '*.java'; find "$OUT/libxposed-src" -name '*.java'; } > "$OUT/api-sources.txt"
javac -encoding UTF-8 --release 17 -nowarn -proc:none -cp "$ANDROID_JAR" \
  -d "$OUT/api-classes" @"$OUT/api-sources.txt"
( cd "$OUT/api-classes" && jar cf ../libxposed-api.jar . )
echo "api jar: $(du -h "$OUT/libxposed-api.jar" | cut -f1)"

echo "== compiling module (java 11)"
find src/main -name '*.java' > "$OUT/module-sources.txt"
javac -encoding UTF-8 --release 11 -nowarn -proc:none \
  -cp "$ANDROID_JAR:$OUT/libxposed-api.jar" -d "$OUT/module-classes" @"$OUT/module-sources.txt"

echo "== dexing module classes only"
find "$OUT/module-classes" -name '*.class' > "$OUT/classes.txt"
xargs "$BT/d8" --lib "$ANDROID_JAR" --min-api 31 --output "$OUT" < "$OUT/classes.txt"

echo "== resources"
"$BT/aapt2" compile --dir res -o "$OUT/res.zip"
# the compiled resources go in as a positional argument: -R is the overlay flag
"$BT/aapt2" link -o "$OUT/base.apk" -I "$ANDROID_JAR" \
  --manifest AndroidManifest.xml \
  --min-sdk-version 31 --target-sdk-version 35 \
  "$OUT/res.zip"

echo "== packaging"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
( cd "$OUT" && zip -q -j unsigned.apk classes.dex )
zip -q -r "$OUT/unsigned.apk" META-INF
"$BT/zipalign" -p -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

echo "== signing"
if [ ! -f keystore.jks ]; then
  keytool -genkeypair -keystore keystore.jks -alias a16 -keyalg RSA -keysize 2048 \
    -validity 10000 -storepass android -keypass android \
    -dname "CN=A16 Align, O=xfy, C=CN" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks keystore.jks --ks-pass pass:android --key-pass pass:android \
  --out dist/a16-battery-align.apk "$OUT/aligned.apk"
"$BT/apksigner" verify --print-certs dist/a16-battery-align.apk | head -3
ls -l dist/a16-battery-align.apk
echo "== done"
