#!/usr/bin/env bash
# Dependency-free regression tests for security-sensitive payment parsing.
set -euo pipefail
PROJECT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
if [[ -n "${JAVA_HOME:-}" && -x "$JAVA_HOME/bin/javac" && -x "$JAVA_HOME/bin/java" ]]; then
  JAVA="$JAVA_HOME/bin/javac"
  RUN="$JAVA_HOME/bin/java"
else
  JAVA="$(command -v javac)"
  RUN="$(command -v java)"
fi
if [[ -z "$JAVA" || -z "$RUN" ]]; then
  echo "ERROR: JDK not found; install JDK 11+ or set JAVA_HOME." >&2
  exit 2
fi
OUT="$PROJECT_DIR/build/hardening-test-classes"
mkdir -p "$OUT"
rm -rf "$OUT"/*
"$JAVA" -encoding UTF-8 -d "$OUT" \
  "$PROJECT_DIR/app/src/main/java/com/phoneserver/app/core/PayWatchCore.java" \
  "$PROJECT_DIR/app/src/main/java/com/phoneserver/app/core/AttemptGate.java" \
  "$PROJECT_DIR/tests/TestHardening.java"
"$RUN" -Dfile.encoding=UTF-8 -cp "$OUT" TestHardening
