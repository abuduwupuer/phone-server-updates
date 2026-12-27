#!/usr/bin/env bash
# Restore the binaries the source tree does not carry:
# native libs + assets from the original APK, jars from Maven Central.
# Usage: bash scripts/restore-from-apk.sh path/to/phone-server-debug.apk
set -euo pipefail
APK="$(realpath "${1:?usage: restore-from-apk.sh <apk>}")"
cd "$(dirname "$0")/.."
M=app/src/main
mkdir -p $M/jniLibs/arm64-v8a
unzip -qjo "$APK" 'lib/arm64-v8a/*' -d $M/jniLibs/arm64-v8a
unzip -qo "$APK" 'assets/jdk/*' 'assets/tools/*' 'assets/engines/*' \
  'assets/templates/*' 'assets/mariadb-share/*' -d $M
[ "${SKIP_JARS:-0}" = 1 ] && exit 0
get() { # dir file url  (build-apk.sh verifies the checksums)
  mkdir -p "third_party/$1"
  [ -f "third_party/$1/$2" ] || curl -fL --retry 3 -o "third_party/$1/$2" "$3"
}
R=https://repo1.maven.org/maven2
get zxing core-3.5.3.jar $R/com/google/zxing/core/3.5.3/core-3.5.3.jar
get jsch jsch-2.28.10.jar $R/com/github/mwiede/jsch/2.28.10/jsch-2.28.10.jar
get xz xz-1.13.jar $R/org/tukaani/xz/1.13/xz-1.13.jar
