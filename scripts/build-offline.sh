#!/usr/bin/env bash
# Baut die APK ohne Gradle-Plugin und ohne Google-Server, nur mit Ubuntu-Paketen:
#   apt install aapt apksigner zipalign dalvik-exchange openjdk-21-jdk-headless
# Nötig sind außerdem:
#   ANDROID_JAR  android.jar der Plattform 34
#   KOTLIN_LIB   Ordner mit kotlin-compiler-embeddable, kotlin-stdlib usw. (liegt z. B. in gradle/lib)
#   KEYSTORE, KEY_PASS  Signaturschlüssel (Alias "nokyc")
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_JAR:?}" "${KOTLIN_LIB:?}" "${KEYSTORE:?}" "${KEY_PASS:?}"
VERSION_NAME=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts)
VERSION_CODE=$(sed -n 's/.*versionCode = \([0-9]*\).*/\1/p' app/build.gradle.kts)
OUT=build/offline
rm -rf "$OUT" && mkdir -p "$OUT"/{res,gen,classes,std,apk}
SRC=app/src/main
STDLIB=$(ls "$KOTLIN_LIB"/kotlin-stdlib-[0-9]*.jar | head -1)

aapt2 compile --dir $SRC/res -o "$OUT/res.zip"
sed 's/<manifest /<manifest package="de.nokyc.checker" /' $SRC/AndroidManifest.xml > "$OUT/AndroidManifest.xml"
aapt2 link -I "$ANDROID_JAR" --manifest "$OUT/AndroidManifest.xml" --java "$OUT/gen" -o "$OUT/base.apk" \
  --min-sdk-version 26 --target-sdk-version 34 --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" "$OUT/res.zip"

CP=$(ls "$KOTLIN_LIB"/{kotlin-compiler-embeddable,kotlin-stdlib,kotlin-script-runtime,kotlin-reflect,kotlin-daemon-embeddable,kotlinx-coroutines-core-jvm,trove4j,annotations}-[0-9]*.jar | tr '\n' ':')
java -Xmx2g -cp "$CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -no-jdk -jvm-target 1.8 \
  -Xlambdas=class -Xsam-conversions=class -Xstring-concat=inline \
  -cp "$STDLIB:$ANDROID_JAR" -d "$OUT/classes" $SRC/java "$OUT/gen"
javac -nowarn --release 8 -cp "$ANDROID_JAR:$OUT/classes" -d "$OUT/classes" $(find $SRC/java "$OUT/gen" -name '*.java') 2>&1 | grep -v -E 'warning|Picked up' || true

(cd "$OUT/std" && unzip -q "$STDLIB" -x 'META-INF/*' '*.kotlin_builtins')
# dx übersetzt kein invokedynamic: Der eigene Code darf es nicht enthalten und die betroffenen
# Kotlin-Funktionen (compareBy mit mehreren Kriterien, nullsFirst, then …) nicht aufrufen.
if find "$OUT/classes" -name '*.class' -print0 | xargs -0 javap -c -p 2>/dev/null \
  | grep -E 'invokedynamic|ComparisonsKt\.(compareBy:\(\[|nulls|then)|streams/jdk8/|kotlin/uuid'; then
  echo "Nicht übersetzbarer Code gefunden" >&2; exit 1
fi
dalvik-exchange -JXmx3g --dex --min-sdk-version=26 --output="$OUT/apk/classes.dex" "$OUT/classes" "$OUT/std"

for abi in arm64-v8a armeabi-v7a x86_64; do
  mkdir -p "$OUT/apk/lib/$abi"
  cp "$SRC/jniLibs/$abi/libtor.so" "$OUT/apk/lib/$abi/"
done
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/apk" && zip -q -9 -r ../unsigned.apk classes.dex lib)
zipalign -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
apksigner sign --ks "$KEYSTORE" --ks-key-alias nokyc --ks-pass env:KEY_PASS --key-pass env:KEY_PASS \
  --out "$OUT/noKYC-Checker-$VERSION_NAME.apk" "$OUT/aligned.apk"
apksigner verify --min-sdk-version 26 --print-certs "$OUT/noKYC-Checker-$VERSION_NAME.apk"
echo "Fertig: $OUT/noKYC-Checker-$VERSION_NAME.apk"
