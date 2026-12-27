#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

SDK_JAR="sdk/android-34-ext12/android.jar"
R8="dl/r8.jar"
VERSION="0.2.0"
OUT="CaptionLite-${VERSION}.apk"

need_setup=0
for f in "$SDK_JAR" "$R8" \
  libs/vosk/classes.jar libs/vosk/jni/arm64-v8a/libvosk.so \
  libs/jna/classes.jar libs/jna/jni/arm64-v8a/libjnidispatch.so \
  dl/model-cn.zip dl/model-en.zip dl/model-ja.zip; do
  [ -f "$f" ] || need_setup=1
done
if [ "$need_setup" = 1 ]; then
  ./setup.sh
fi

for t in javac java keytool aapt apksigner zipalign zip unzip sha256sum; do
  command -v "$t" >/dev/null || { echo "missing build tool: $t"; exit 1; }
done

rm -rf build/classes build/dex build/stage
mkdir -p build/classes build/dex build/stage/lib/arm64-v8a assets

javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options \
  -classpath "$SDK_JAR:libs/vosk/classes.jar:libs/jna/classes.jar" \
  -d build/classes src/com/yg/captionlite/*.java

(cd build/classes && unzip -o -q ../../libs/vosk/classes.jar && unzip -o -q ../../libs/jna/classes.jar)
find build/classes -name '*.class' > build/classlist.txt

java -Xmx3g -cp "$R8" com.android.tools.r8.D8 --release --min-api 24 \
  --lib "$SDK_JAR" \
  --classpath libs/vosk/classes.jar --classpath libs/jna/classes.jar \
  --output build/dex @build/classlist.txt

cp dl/model-cn.zip dl/model-en.zip dl/model-ja.zip assets/
aapt package -f -M AndroidManifest.xml -S res -A assets \
  -I "$SDK_JAR" -F build/base.apk -0 zip

cp build/dex/classes.dex build/stage/classes.dex
cp libs/vosk/jni/arm64-v8a/libvosk.so build/stage/lib/arm64-v8a/libvosk.so
cp libs/jna/jni/arm64-v8a/libjnidispatch.so build/stage/lib/arm64-v8a/libjnidispatch.so
(cd build/stage && zip -q -u ../base.apk classes.dex lib/arm64-v8a/libvosk.so lib/arm64-v8a/libjnidispatch.so)

zipalign -f -p 4 build/base.apk build/aligned.apk

if [ ! -f keystore.jks ]; then
  keytool -genkeypair -keystore keystore.jks -alias captionlite -keyalg RSA -keysize 2048 \
    -validity 10000 -storepass caption123 -keypass caption123 \
    -dname "CN=YG CaptionLite, OU=Dev, O=YG, L=Local, ST=Local, C=CN" >/dev/null 2>&1
fi

apksigner sign --ks keystore.jks --ks-key-alias captionlite \
  --ks-pass pass:caption123 --key-pass pass:caption123 \
  --out "$OUT" build/aligned.apk

apksigner verify --verbose "$OUT" | head -12
sha256sum "$OUT" | tee build/apk.sha256
ls -lh "$OUT"
