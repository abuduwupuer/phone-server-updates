#!/usr/bin/env bash
# Compile the pure-Java core + tests and run them on the desktop JVM.
set -euo pipefail
PROJECT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
TOOLCHAINS="${TOOLCHAINS:-$HOME/workspace/toolchains}"
export JAVA_HOME="${JAVA_HOME:-$TOOLCHAINS/jdk}"
export PATH="$JAVA_HOME/bin:$PATH"
OUT="$PROJECT_DIR/build/test-classes"
# Always run dependency-free hardening tests first. This gives
# useful coverage even when the optional ZXing JAR is not present in a source-only checkout.
bash "$PROJECT_DIR/scripts/test-hardening.sh"
mkdir -p "$OUT"
ZXING="$PROJECT_DIR/third_party/zxing/core-3.5.3.jar"
javac -encoding UTF-8 -cp "$ZXING" -d "$OUT" \
  "$PROJECT_DIR"/app/src/main/java/com/phoneserver/app/core/*.java \
  "$PROJECT_DIR/tests/TestMain.java" \
  "$PROJECT_DIR/tests/TestV2Features.java" \
  "$PROJECT_DIR/tests/TestV2Integration.java" \
  "$PROJECT_DIR/tests/TestJavaProject.java" \
  "$PROJECT_DIR/tests/TestHttpSecurity.java" \
  "$PROJECT_DIR/tests/TestReliability.java" \
  "$PROJECT_DIR/tests/TestV41Stage2.java" \
  "$PROJECT_DIR/tests/TestSiteIcon.java" \
  "$PROJECT_DIR/tests/TestPhoneMove.java" \
  "$PROJECT_DIR/tests/TestPhoneMoveLan.java" \
  "$PROJECT_DIR/tests/TestFingerprint.java" \
  "$PROJECT_DIR/tests/TestHolo.java" \
  "$PROJECT_DIR/tests/TestAutoShop.java" \
  "$PROJECT_DIR/tests/TestAiButler2.java" \
  "$PROJECT_DIR/tests/TestAiEdit.java" \
  "$PROJECT_DIR/tests/TestUi610.java" \
  "$PROJECT_DIR/tests/TestV620.java" \
  "$PROJECT_DIR/tests/TestV621.java" \
  "$PROJECT_DIR/tests/TestV630.java" \
  "$PROJECT_DIR/tests/TestV640.java" \
  "$PROJECT_DIR/tests/TestV641.java" \
  "$PROJECT_DIR/tests/TestV642.java" \
  "$PROJECT_DIR/tests/TestV643.java" \
  "$PROJECT_DIR/tests/TestV650.java" \
  "$PROJECT_DIR/tests/TestV651.java" \
  "$PROJECT_DIR/tests/TestV652.java" \
  "$PROJECT_DIR/tests/TestV653.java" \
  "$PROJECT_DIR/tests/TestV654.java" \
  "$PROJECT_DIR/tests/TestV655.java" \
  "$PROJECT_DIR/tests/TestV656.java" \
  "$PROJECT_DIR/tests/TestV657.java" \
  "$PROJECT_DIR/tests/TestV658.java" \
  "$PROJECT_DIR/tests/TestV659.java" \
  "$PROJECT_DIR/tests/TestV660.java" \
  "$PROJECT_DIR/tests/TestV661.java" \
  "$PROJECT_DIR/tests/TestV662.java" \
  "$PROJECT_DIR/tests/TestV663.java" \
  "$PROJECT_DIR/tests/TestV664.java" \
  "$PROJECT_DIR/tests/TestV665.java" \
  "$PROJECT_DIR/tests/TestV666.java" \
  "$PROJECT_DIR/tests/TestV667.java" \
  "$PROJECT_DIR/tests/TestV668.java" \
  "$PROJECT_DIR/tests/TestV669.java" \
  "$PROJECT_DIR/tests/TestV670.java" \
  "$PROJECT_DIR/tests/TestV671.java" \
  "$PROJECT_DIR/tests/TestV672.java" \
  "$PROJECT_DIR/tests/TestV673.java" \
  "$PROJECT_DIR/tests/TestV674.java" \
  "$PROJECT_DIR/tests/TestV680.java" \
  "$PROJECT_DIR/tests/TestV681.java" \
  "$PROJECT_DIR/tests/TestV682.java" \
  "$PROJECT_DIR/tests/TestV683.java" \
  "$PROJECT_DIR/tests/TestV684.java" \
  "$PROJECT_DIR/tests/TestV685.java" \
  "$PROJECT_DIR/tests/TestV686.java" \
  "$PROJECT_DIR/tests/TestV687.java" \
  "$PROJECT_DIR/tests/TestV688.java" \
  "$PROJECT_DIR/tests/TestV690.java"
cd "$PROJECT_DIR"
env -u http_proxy -u https_proxy -u HTTP_PROXY -u HTTPS_PROXY -u all_proxy -u ALL_PROXY \
  LANG=C.UTF-8 java -Dfile.encoding=UTF-8 -Dsun.jnu.encoding=UTF-8 \
  -Dhttp.proxyHost= -Dhttps.proxyHost= -Dhttp.nonProxyHosts='*' -cp "$OUT:$ZXING" TestMain
env -u http_proxy -u https_proxy -u HTTP_PROXY -u HTTPS_PROXY -u all_proxy -u ALL_PROXY \
  LANG=C.UTF-8 java -Dfile.encoding=UTF-8 -Dsun.jnu.encoding=UTF-8 \
  -Dhttp.proxyHost= -Dhttps.proxyHost= -Dhttp.nonProxyHosts='*' -cp "$OUT:$ZXING" TestV2Features
env -u http_proxy -u https_proxy -u HTTP_PROXY -u HTTPS_PROXY -u all_proxy -u ALL_PROXY \
  LANG=C.UTF-8 java -Dfile.encoding=UTF-8 -Dsun.jnu.encoding=UTF-8 \
  -cp "$OUT:$ZXING" TestV2Integration
env -u http_proxy -u https_proxy -u HTTP_PROXY -u HTTPS_PROXY -u all_proxy -u ALL_PROXY \
  LANG=C.UTF-8 java -Dfile.encoding=UTF-8 -Dsun.jnu.encoding=UTF-8 \
  -cp "$OUT:$ZXING" TestJavaProject
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestHttpSecurity
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestReliability
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV41Stage2
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestSiteIcon
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestPhoneMove
env -u http_proxy -u https_proxy -u HTTP_PROXY -u HTTPS_PROXY -u all_proxy -u ALL_PROXY LANG=C.UTF-8 java -Dfile.encoding=UTF-8 -Dhttp.proxyHost= -Dhttps.proxyHost= -Dhttp.nonProxyHosts='*' -cp "$OUT:$ZXING" TestPhoneMoveLan
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestFingerprint
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestHolo
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestAutoShop
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestAiButler2
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestAiEdit
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestUi610
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV620
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV621
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV630
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV640
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV641
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV642
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV643
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV650
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV651
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV652
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV653
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV654
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV655
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV656
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV657
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV658
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV659
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV660
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV661
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV662
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV663
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV664
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV665
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV666
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV667
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV668
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV669
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV670
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV671
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV672
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV673
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV674
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV680
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV681
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV682
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV683
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV684
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV685
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV686
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV687
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV688
java -Dfile.encoding=UTF-8 -cp "$OUT:$ZXING" TestV690
