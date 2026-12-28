#!/usr/bin/env bash
# review-precheck-test.sh — ReviewPrecheck 순수 Java 규칙 엔진 단위 테스트 실행기.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ -d "$HOME/jdk-17/bin" ]; then
  export PATH="$HOME/jdk-17/bin:$PATH"
fi

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

SRC_DIR="$ROOT/android/src/dev/miniappshell"
javac -encoding UTF-8 -d "$WORK" \
  "$SRC_DIR/ReviewPrecheck.java" \
  "$ROOT/tools/ReviewPrecheckTest.java"

java -cp "$WORK" ReviewPrecheckTest
