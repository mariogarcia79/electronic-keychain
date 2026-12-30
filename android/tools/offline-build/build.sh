#!/usr/bin/env bash
# APK build WITHOUT Gradle or the Android Gradle Plugin (for environments without access to Google Maven).
# The normal path is Android Studio or `./gradlew assembleDebug`; this script produces the same APK
# with standalone tools:
#   aapt2, dalvik-exchange (dx), zipalign and apksigner  -> Debian/Ubuntu packages
#   android.jar API 35 (compile) and API 34 (link resources with Debian's aapt2)
#   Kotlin 2.0.x compiler, kotlin-stdlib and kotlinx-coroutines-core
#
# Variables:
#   ANDROID_JAR      android.jar of API 35
#   ANDROID_RES_JAR  android.jar the installed aapt2 can read (API 34 with Debian's)
#   KOTLIN_LIB       folder with kotlin-compiler-embeddable, kotlin-stdlib, etc. (e.g. Gradle 8.14's lib/)
#   COROUTINES_JAR   kotlinx-coroutines-core-jvm
#   KEYSTORE         signing keystore (a debug one is created if missing)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
APP="$ROOT/app"
OUT="${OUT:-$ROOT/build-offline}"
ANDROID_JAR="${ANDROID_JAR:?indica ANDROID_JAR}"
ANDROID_RES_JAR="${ANDROID_RES_JAR:-$ANDROID_JAR}"
KOTLIN_LIB="${KOTLIN_LIB:?indica KOTLIN_LIB}"
COROUTINES_JAR="${COROUTINES_JAR:?indica COROUTINES_JAR}"
KEYSTORE="${KEYSTORE:-$OUT/debug.keystore}"

PKG=io.github.mariogarcia79.oledlink
VERSION_CODE=17
VERSION_NAME=2.6.2
MIN_SDK=28
TARGET_SDK=35

STDLIB_JAR="$(ls "$KOTLIN_LIB"/kotlin-stdlib-[0-9]*.jar | head -1)"
KOTLINC_CP="$(ls "$KOTLIN_LIB"/kotlin-compiler-embeddable-*.jar "$KOTLIN_LIB"/kotlin-stdlib-[0-9]*.jar \
  "$KOTLIN_LIB"/kotlin-script-runtime-*.jar "$KOTLIN_LIB"/kotlin-reflect-*.jar \
  "$KOTLIN_LIB"/kotlin-daemon-embeddable-*.jar "$KOTLIN_LIB"/trove4j-*.jar "$KOTLIN_LIB"/annotations-*.jar \
  "$COROUTINES_JAR" | tr '\n' ':')"
# No invokedynamic in our own code: dx cannot translate LambdaMetafactory.
KFLAGS=(-jvm-target 1.8 -Xlambdas=class -Xsam-conversions=class -no-stdlib -no-reflect -module-name app)

quiet() { grep -v -e '^Picked up' -e '^warning: unable to find kotlin-stdlib' || true; }

rm -rf "$OUT/gen" "$OUT/classes" "$OUT/res" "$OUT/dex" "$OUT/manifest" "$OUT/libs"
mkdir -p "$OUT/gen" "$OUT/classes/r" "$OUT/classes/app" "$OUT/res" "$OUT/dex" "$OUT/manifest" "$OUT/libs"

echo "== 1. Recursos (aapt2)"
aapt2 compile --dir "$APP/src/main/res" -o "$OUT/res/res.zip"
# AGP takes the package from `namespace`; here it is injected into a copy of the manifest.
sed "s|<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">|<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" package=\"$PKG\">|" \
  "$APP/src/main/AndroidManifest.xml" > "$OUT/manifest/AndroidManifest.xml"
aapt2 link -I "$ANDROID_RES_JAR" \
  --manifest "$OUT/manifest/AndroidManifest.xml" \
  --min-sdk-version $MIN_SDK --target-sdk-version $TARGET_SDK \
  --version-code $VERSION_CODE --version-name $VERSION_NAME \
  --java "$OUT/gen" --auto-add-overlay \
  -o "$OUT/app-res.apk" "$OUT/res/res.zip"

echo "== 2. R.java"
javac -nowarn --release 8 -d "$OUT/classes/r" $(find "$OUT/gen" -name '*.java') 2>&1 | quiet

echo "== 3. Kotlin"
java -cp "$KOTLINC_CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -cp "$ANDROID_JAR:$STDLIB_JAR:$COROUTINES_JAR:$OUT/classes/r" \
  -d "$OUT/classes/app" "${KFLAGS[@]}" "$APP/src/main/java" 2>&1 | quiet
test -f "$OUT/classes/app/io/github/mariogarcia79/oledlink/OledLinkApp.class" || { echo "ERROR: falló la compilación de Kotlin"; exit 1; }

echo "== 4. Comprobación: sin invokedynamic en el código propio"
if find "$OUT/classes" -name '*.class' -print0 | xargs -0 javap -c -p 2>/dev/null | grep -q invokedynamic; then
  echo "ERROR: hay invokedynamic en el código de la app"; exit 1
fi

echo "== 5. DEX (dx)"
# Libraries without META-INF (dx does not understand the multi-release classes in META-INF/versions).
# The few stdlib/coroutines classes with invokedynamic are translated to invoke-custom (minSdk >= 26)
# and the app never runs them (varargs comparators, Uuid, Streams, newFixedThreadPoolContext).
for jar in "$STDLIB_JAR" "$COROUTINES_JAR"; do
  dir="$OUT/libs/$(basename "$jar" .jar)"
  mkdir -p "$dir" && (cd "$dir" && unzip -q -o "$jar" -x 'META-INF/*')
done
rm -rf "$OUT/libs"/kotlinx-coroutines-core-*/kotlinx/coroutines/debug
dalvik-exchange --dex --min-sdk-version=$MIN_SDK --output="$OUT/dex/classes.dex" \
  "$OUT/classes/r" "$OUT/classes/app" "$OUT"/libs/*

echo "== 6. Empaquetado, alineado y firma"
cp "$OUT/app-res.apk" "$OUT/app-unsigned.apk"
(cd "$OUT/dex" && zip -q -j "$OUT/app-unsigned.apk" classes.dex)
zipalign -f -p 4 "$OUT/app-unsigned.apk" "$OUT/app-aligned.apk"
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -keystore "$KEYSTORE" -storepass android -keypass android -alias oledlink \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=OLED Link Debug,O=stealthdebug,C=ES" 2>&1 | quiet
fi
apksigner sign --ks "$KEYSTORE" --ks-pass pass:android --key-pass pass:android --ks-key-alias oledlink \
  --out "$OUT/oled-link-$VERSION_NAME.apk" "$OUT/app-aligned.apk"
apksigner verify --print-certs "$OUT/oled-link-$VERSION_NAME.apk" | head -3
echo "APK: $OUT/oled-link-$VERSION_NAME.apk"
