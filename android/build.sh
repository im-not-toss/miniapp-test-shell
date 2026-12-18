#!/usr/bin/env bash
# 미니앱 테스트 셸 빌드 — Gradle 없이 aapt2 + javac + d8 파이프라인.
# 이 VM은 other_tcp 권한 문제로 Gradle 데몬이 뜨지 않아 boringmech와 같은
# 비Gradle 방식을 쓴다. 요구: JDK 17 (~/jdk-17), Android SDK 34 (~/android-sdk).
set -euo pipefail

cd "$(dirname "$0")"
export PATH="$HOME/jdk-17/bin:$PATH"
ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}"
BT="$ANDROID_HOME/build-tools/34.0.0"
JAR="$ANDROID_HOME/platforms/android-34/android.jar"
OUT=build
APK=miniapp-test-shell.apk
KS=keystore.jks
KS_PASS="${KEYSTORE_PASS:-miniapp-shell}"

rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

"$BT/aapt2" compile --dir res -o "$OUT/res.zip"

"$BT/aapt2" link \
  -o "$OUT/unsigned.apk" \
  -I "$JAR" \
  --manifest AndroidManifest.xml \
  "$OUT/res.zip" \
  -A assets \
  --java "$OUT/gen" \
  --min-sdk-version 26 --target-sdk-version 34 \
  --version-code 12 --version-name 0.7.1

find src "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
# 3-23 Play Core용 벤더 jar (android/libs/*.jar). 없으면 빈 클래스패스다.
LIB_JARS=$(ls libs/*.jar 2>/dev/null | tr '\n' ':' || true)
javac -encoding UTF-8 -cp "$JAR${LIB_JARS:+:$LIB_JARS}" -d "$OUT/classes" @"$OUT/sources.txt"

java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
  --min-api 26 --lib "$JAR" \
  --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class') \
  $(ls libs/*.jar 2>/dev/null || true)

cp "$OUT/unsigned.apk" "$OUT/with-dex.apk"
(cd "$OUT/dex" && zip -q ../with-dex.apk classes.dex)

"$BT/zipalign" -f 4 "$OUT/with-dex.apk" "$OUT/aligned.apk"

if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storepass "$KS_PASS" -keypass "$KS_PASS" \
    -alias miniapp-shell -keyalg RSA -keysize 2048 -validity 3650 \
    -dname "CN=miniapp-test-shell, O=miniapp-test-shell" > /dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --out "$APK" "$OUT/aligned.apk"
"$BT/apksigner" verify --print-certs "$APK" | head -3
echo "built: $APK"
