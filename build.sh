#!/usr/bin/env bash
# Сборка APK без Gradle: javac -> d8 -> aapt -> zip dex -> zipalign -> apksigner.
# Нужны Android SDK (build-tools 34, platform android-34), JDK 17 и python3.
# Пути можно переопределить: ANDROID_HOME (или ANDROID_SDK_ROOT), BUILD_TOOLS_VERSION,
# PLATFORM_JAR, JAVAC, JAVA, KEYTOOL, KEYSTORE.
# Зависимости FCM (Firebase Messaging) скачиваются tools/fetch_deps.py в third_party/ (кэш)
# и распаковываются в build/deps; значения из google-services.json генерируются
# tools/gen_google_services.py в ресурсы.
set -e
cd "$(dirname "$0")"

winpath() { if command -v cygpath >/dev/null 2>&1; then cygpath -w "$1"; else printf '%s' "$1"; fi; }
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) SEP=';' ;;
  *) SEP=':' ;;
esac

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ]; then
  for c in "$HOME/Android/Sdk" "$HOME/Library/Android/sdk" "/opt/android-sdk"; do
    [ -d "$c" ] && SDK="$c" && break
  done
fi
BTVER="${BUILD_TOOLS_VERSION:-34.0.0}"
BT="$SDK/build-tools/$BTVER"
PLAT_W="${PLATFORM_JAR:-$SDK/platforms/android-34/android.jar}"
JAVAC="${JAVAC:-javac}"
JAVA="${JAVA:-java}"
KEYTOOL="${KEYTOOL:-keytool}"
KS="${KEYSTORE:-$HOME/.android/debug.keystore}"
OUTPUT="homed.apk"
SRC=$(find src -name '*.java')

if [ ! -d "$BT" ]; then echo "Не найдены build-tools: $BT (задайте ANDROID_HOME / BUILD_TOOLS_VERSION)"; exit 1; fi
if [ ! -f "$PLAT_W" ]; then echo "Не найден android.jar: $PLAT_W (задайте PLATFORM_JAR)"; exit 1; fi

rm -rf build && mkdir -p build/classes build/dex build/res_all build/gen_res/values

# 1. Зависимости FCM (если нет кэша third_party/ — скачает; иначе офлайн из кэша)
python3 tools/fetch_deps.py

# 2. Ресурсы из google-services.json
python3 tools/gen_google_services.py google-services.json build/gen_res/values/googleservices.xml

# 3. Слить ресурсы приложения, AAR и google-services (дедуп values)
python3 tools/merge_res.py build/res_all res build/deps/res build/gen_res

# 4. Ресурсы/манифест (aapt1; для сборки без Gradle)
if [ -f "$BT/aapt.exe" ] || [ -x "$BT/aapt" ]; then
  "$BT/aapt" package -f -M AndroidManifest.xml -S build/res_all -I "$(winpath "$PLAT_W")" -F build/base.apk
else
  "$BT/aapt2" link -o build/base.apk -I "$(winpath "$PLAT_W")" --manifest AndroidManifest.xml -R build/res_all
fi

# 5. R-классы библиотек-зависимостей (GMS/Firebase/AndroidX), иначе NoClassDefFoundError
#    в FirebaseInitProvider (com.google.android.gms.common.R$string и т.п.)
if [ -f "$BT/aapt.exe" ] || [ -x "$BT/aapt" ]; then
  python3 tools/gen_r.py "$(winpath "$BT/aapt")" "$(winpath "$PLAT_W")" AndroidManifest.xml build/res_all build/deps/libs build/gen_r ru.community.homed || exit 1
else
  echo "gen_r: нужен aapt1 (build-tools aapt/aapt.exe)"; exit 1
fi

# 6. Компиляция (приложение + сгенерированные R)
SRC="$SRC $(find build/gen_r -name '*.java')"
LIBS_W="$(winpath "$PWD/build/deps/libs")"
if [ "$SEP" = ";" ]; then CP="$(winpath "$PLAT_W")${SEP}${LIBS_W}\\\\*"; else CP="$(winpath "$PLAT_W")${SEP}${LIBS_W}/*"; fi
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -classpath "$CP" -d build/classes $SRC

# 7. DEX (классы приложения + R + jar'ы зависимостей)
"$JAVA" -Xmx1g -cp "$(winpath "$BT/lib/d8.jar")" com.android.tools.r8.D8 --release --min-api 23 \
  --lib "$(winpath "$PLAT_W")" --output build/dex $(find build/classes -name '*.class') build/deps/libs/*.jar

# 7. Упаковать dex и нативные библиотеки (WebRTC) в APK
python3 - <<'EOF'
import glob, os, shutil, zipfile
shutil.copy("build/base.apk", "build/withdex.apk")
dexes = sorted(glob.glob("build/dex/*.dex"))
abis = os.environ.get("WEBRTC_ABIS", "arm64-v8a x86_64").split()
z = zipfile.ZipFile("build/withdex.apk", "a", zipfile.ZIP_DEFLATED)
for d in dexes:
    z.write(d, os.path.basename(d))
for abi in abis:
    for so in sorted(glob.glob(os.path.join("build", "deps", "jni", abi, "*.so"))):
        z.write(so, "lib/%s/%s" % (abi, os.path.basename(so)))
        print("lib:", abi, os.path.basename(so), os.path.getsize(so))
z.close()
print("dex:", [os.path.basename(x) for x in dexes], "abis:", abis)
EOF

if [ ! -f "$KS" ]; then
  mkdir -p "$(dirname "$KS")"
  "$KEYTOOL" -genkeypair -keystore "$(winpath "$KS")" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi

"$BT/zipalign" -f 4 build/withdex.apk build/aligned.apk
"$JAVA" -jar "$(winpath "$BT/lib/apksigner.jar")" sign \
  --ks "$(winpath "$KS")" --ks-pass pass:android --key-pass pass:android \
  --out "$OUTPUT" build/aligned.apk

VER=$(grep -o 'android:versionName="[^"]*"' AndroidManifest.xml | head -1 | sed 's/.*="//;s/"//')
NAMED="HAMSTERd-$VER.apk"
cp -f "$OUTPUT" "$NAMED"
ls -la "$OUTPUT" "$NAMED"
