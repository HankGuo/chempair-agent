#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
export JAVA_HOME="${JAVA_HOME:-/Library/Java/JavaVirtualMachines/jdk-17.jdk/Contents/Home}"

echo "=== [1/5] Rebuild offline SQLite DB & Python rules unit tests ==="
python3 "$ROOT_DIR/core/data/build_knowledge_db.py"
python3 -m unittest "$ROOT_DIR/core/eval/test_rules_unit.py" -v

echo "=== [2/5] Real MiniCPM-V 4.7 1B & OCR 1.0 host E2E evaluation ==="
/opt/homebrew/bin/python3.14 "$ROOT_DIR/core/eval/test_llama_host_eval.py"

echo "=== [3/5] Android JVM unit & real-SQLite integration tests ==="
cd "$ROOT_DIR/android"
./gradlew testDebugUnitTest --no-daemon

echo "=== [4/5] Build ARM64 Android APK & AndroidTest APK (including C++ JNI/llama.cpp-omni) ==="
./gradlew assembleDebug assembleDebugAndroidTest --no-daemon

if [ "${1:-}" = "--with-emulator" ]; then
  echo "=== [5/5] ARM64 Android 14 Emulator E2E Instrumentation verification ==="
  /opt/homebrew/bin/python3.14 "$ROOT_DIR/scripts/android_emulator_e2e.py"
else
  echo "=== [5/5] Skipped emulator run (pass --with-emulator to run live AVD E2E) ==="
fi

echo "ALL SELECTED CHECKS PASSED."
