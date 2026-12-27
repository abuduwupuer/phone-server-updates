#!/usr/bin/env bash
# Build a debug APK with only JDK + Android SDK build-tools (no Gradle).
# Dependencies: cloudflared (Apache-2.0) + ZXing core (Apache-2.0, QR codes)
# + JSch mwiede fork (BSD-style, SSH reverse tunnels for free providers)
# + PHP 8.3.38 php-cgi cross-compiled from official sources (PHP License),
# bundled as libphp.so. Rebuild it with scripts/build-php-android.sh.
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
TOOLCHAINS="${TOOLCHAINS:-$HOME/workspace/toolchains}"
export JAVA_HOME="${JAVA_HOME:-$TOOLCHAINS/jdk}"
ANDROID_HOME="${ANDROID_HOME:-$TOOLCHAINS/android-sdk}"
BT="$ANDROID_HOME/build-tools/35.0.0"
PLATFORM="$ANDROID_HOME/platforms/android-35/android.jar"
export PATH="$JAVA_HOME/bin:$PATH"

BUILD="$PROJECT_DIR/build"
OUT="$BUILD/outputs"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$OUT"
rm -rf "$BUILD/classes"/* "$BUILD/dex"/*

echo "==> compile resources"
"$BT/aapt2" compile --dir "$PROJECT_DIR/app/src/main/res" -o "$BUILD/res.zip"
"$BT/aapt2" link -o "$BUILD/app-unsigned.apk" \
  -I "$PLATFORM" \
  --manifest "$PROJECT_DIR/app/src/main/AndroidManifest.xml" \
  -A "$PROJECT_DIR/app/src/main/assets" \
  --java "$BUILD/gen" \
  --min-sdk-version 26 --target-sdk-version 35 \
  "$BUILD/res.zip"

echo "==> compile Java"
find "$PROJECT_DIR/app/src/main/java" "$BUILD/gen" -name '*.java' > "$BUILD/sources.txt"
ZXING="$PROJECT_DIR/third_party/zxing/core-3.5.3.jar"
JSCH="$PROJECT_DIR/third_party/jsch/jsch-2.28.10.jar"
XZ="$PROJECT_DIR/third_party/xz/xz-1.13.jar"
javac -source 11 -target 11 -encoding UTF-8 \
  -cp "$PLATFORM:$ZXING:$JSCH:$XZ" \
  -d "$BUILD/classes" @"$BUILD/sources.txt"

echo "==> dex"
"$BT/d8" --min-api 26 --lib "$PLATFORM" \
  --output "$BUILD/dex" $(find "$BUILD/classes" -name '*.class') "$ZXING" "$JSCH" "$XZ"

echo "==> package"
cd "$BUILD/dex" && zip -q "$BUILD/app-unsigned.apk" classes.dex && cd "$PROJECT_DIR"
# Bundle native components as .so libraries so Android extracts them
# to nativeLibraryDir, the only place an app may execute code from
# under W^X / SELinux rules on modern Android. v2.0 components, all
# cross-compiled from official sources (licenses in assets/licenses):
# PHP 7.3/7.4/8.2/8.3/8.5 + OPcache, MariaDB 10.11, nginx/lighttpd/
# apache, msmtp, cloudflared.
NATIVE_DIR="$PROJECT_DIR/app/src/main/jniLibs/arm64-v8a"
check_sha() { echo "$1  $2" | sha256sum -c - >/dev/null || { echo "ERROR: checksum mismatch: $2" >&2; exit 1; }; }
check_sha 39903a638a69000fd92bca9868e61b4225f594a44c43b5c09766233dd0369cdb "$NATIVE_DIR/libcloudflared.so"
check_sha 82031a3386f313504d6d8a8b38076957b5ad445175e00e6a823f2a8eb33bfca6 "$NATIVE_DIR/libhttpd.so"
check_sha f673b159eea785829ce81670a8d138b3a5e178111caffc239a8431df0bd1090b "$NATIVE_DIR/liblighttpd.so"
check_sha 0b60d232d2737064cc80de19e90e378f51dbd81f9d14f0d445f8641ae9b721df "$NATIVE_DIR/libmariadb-admin.so"
check_sha a61f69e3b548b124199eb895b02debf31cca7daf78b7dd1e3c3ec0a99190956a "$NATIVE_DIR/libmariadb-check.so"
check_sha 68abf7ab178d17e9953659cb615f4daf5a5a100ce9490e29b2bf2ec2430d3ae3 "$NATIVE_DIR/libmariadb-client.so"
check_sha f1e3fdb93b5739e24359b14d152f4d02991d76e83397d7362ca963d9ffff7af0 "$NATIVE_DIR/libmariadb-dump.so"
check_sha 864c34121e48a2c408b7f3cc684718f4039d748981270a847aec5521451fbc9a "$NATIVE_DIR/libmariadbd.so"
check_sha d4bcb7477a1388a6931bd39bf16de7a940895dc445ba032831f82d74b446eb85 "$NATIVE_DIR/libmsmtp.so"
check_sha 45b5b83ee079fdbd2ff8647cb0b510b7e73d219ecf350ffcdd2983b96b2878fa "$NATIVE_DIR/libnginx.so"
check_sha 4fa9ee4d7b0e8714373f84c5bc6f8b92372c704c20e905913c4e376249f4b41c "$NATIVE_DIR/libopcache.so"
check_sha b9f08bf5d6728ff03acd7e5308f4b8243ed87f9e893d70344b0f68a06dbc9f83 "$NATIVE_DIR/libopcache73.so"
check_sha 5e9f6705a83ca90a80625d3e250bc196f3cbcb80d82ca28f4806c108e690f1f7 "$NATIVE_DIR/libopcache74.so"
check_sha eb929183f1eaf1395d6af7c29c1c4ef950e1d5b6561c60e4cef10c6087e91101 "$NATIVE_DIR/libopcache82.so"
check_sha 14cb1891f90b24e00fceb22726c27a7cb390fcc2cf59af5c19b121890581e5f8 "$NATIVE_DIR/libphp.so"
check_sha 426d562c9ac3d0b72d20fc6536a593a35b2cef356c148434d3094c5c4832b077 "$NATIVE_DIR/libphp73.so"
check_sha 84d5a6a5c5e6964aa9951b35ee13aa20a76f0d79fa94751f2e13bb701eb0a00d "$NATIVE_DIR/libphp74.so"
check_sha 098482d28b4cd2aacbba48708a35e6852783a8768cfb35e2a8b86c75acc295a1 "$NATIVE_DIR/libphp82.so"
check_sha 101a5adc1ce32b2d047e09b9ab49ba7281f50808133ea4ac95c46534aa562635 "$NATIVE_DIR/libphp85.so"
check_sha 8d8064c1636fdaef7189dd9055c7d59950a8940a12f2293956446ec3c109fd82 "$PROJECT_DIR/third_party/zxing/core-3.5.3.jar"
check_sha df69bf8c042e9335fdd11542eab6f27413105f4b9789c56f0ffaf5c72a2abc38 "$PROJECT_DIR/third_party/jsch/jsch-2.28.10.jar"
check_sha 564e8ef1c09f08d3e3244b652e61379ee5153a8ea014debce0490ac9f81ec8de "$PROJECT_DIR/app/src/main/assets/tools/composer.phar"
# v2.3 Java: OpenJDK 17 (Termux build, GPLv2+CE) + Maven 3.9.16 in
# assets, Valkey 9.2.2 (BSD-3, Redis-compatible) as native lib,
# XZ for Java (public domain) for tar.xz extraction.
check_sha 56ae5b64154c5e9731def2682d592c3d5b1abb10391264e14f3223394e9e33ed "$NATIVE_DIR/libvalkey.so"
check_sha 16ff32423049f98c225a5521c9d81e067a8338221041e4f6dbb91819505de613 "$PROJECT_DIR/app/src/main/assets/jdk/openjdk17-android-arm64.tar.xz"
check_sha 894d31375a505aa53442b3d7dba77f929e89daeb433aad293f126c2b2123d016 "$PROJECT_DIR/app/src/main/assets/tools/maven.tar.xz"
check_sha f70ae2e4063c125d2eba65752e166445239162ba8f0cdc60230a08c1b6902e2c "$XZ"
rm -rf "$BUILD/native"
mkdir -p "$BUILD/native/lib/arm64-v8a"
for lib in "$NATIVE_DIR"/*.so; do
  # engines no longer offered in the app
  case "$(basename "$lib")" in libhttpd.so|liblighttpd.so) continue ;; esac
  echo "==> bundle $(basename "$lib") ($(du -h "$lib" | cut -f1))"
  cp "$lib" "$BUILD/native/lib/arm64-v8a/"
done
(cd "$BUILD/native" && zip -q -r "$BUILD/app-unsigned.apk" lib/arm64-v8a)
"$BT/zipalign" -f -p 4 "$BUILD/app-unsigned.apk" "$BUILD/app-aligned.apk"

# Set KEYSTORE to the ORIGINAL signing key to upgrade an installed app in place.
KS_PASS="${KS_PASS:-android}"
KEY_PASS="${KEY_PASS:-$KS_PASS}"
KS_ALIAS="${KS_ALIAS:-androiddebugkey}"
export KS_PASS KEY_PASS
if [ -z "${KEYSTORE:-}" ]; then
  KEYSTORE="$BUILD/debug.keystore"
  if [ ! -f "$KEYSTORE" ]; then
    echo "==> WARNING: new debug key; this APK cannot replace an installed one"
    keytool -genkeypair -keystore "$KEYSTORE" -storepass "$KS_PASS" -keypass "$KEY_PASS" \
      -alias "$KS_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 \
      -dname "CN=Android Debug,O=PhoneServer,C=CN" >/dev/null 2>&1
  fi
fi
[ -f "$KEYSTORE" ] || { echo "ERROR: keystore not found: $KEYSTORE" >&2; exit 1; }

APK="$OUT/phone-server-debug.apk"
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass env:KS_PASS \
  --ks-key-alias "$KS_ALIAS" --key-pass env:KEY_PASS \
  --out "$APK" "$BUILD/app-aligned.apk"
"$BT/apksigner" verify --verbose "$APK" > "$BUILD/verify.txt" && sed -n '1,5p' "$BUILD/verify.txt"
"$BT/apksigner" verify --print-certs "$APK" | grep -i "SHA-256"
echo "original cert SHA-256: 209166c1e7222416e4dc61d70b9499bd8ce2032378ee47629776f512b36f7f23"
echo "==> APK: $APK ($(du -h "$APK" | cut -f1))"
"$BT/aapt2" dump badging "$APK" > "$BUILD/badging.txt" && sed -n '1,4p' "$BUILD/badging.txt"
sha256sum "$APK"
