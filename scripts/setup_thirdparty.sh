#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TARGET="$ROOT_DIR/thirdparty/MiniCPM-V-Apps"

if [ -d "$TARGET/llama.cpp-omni" ] && [ -f "$TARGET/llama.cpp-omni/CMakeLists.txt" ]; then
  echo "thirdparty/MiniCPM-V-Apps + llama.cpp-omni already present."
  exit 0
fi

mkdir -p "$ROOT_DIR/thirdparty"
git clone --depth 1 https://github.com/OpenBMB/MiniCPM-V-Apps.git "$TARGET"
git -C "$TARGET" submodule update --init --depth 1 llama.cpp-omni
echo "Pinned MiniCPM-V-Apps ($(git -C "$TARGET" rev-parse --short HEAD)) & llama.cpp-omni ($(git -C "$TARGET/llama.cpp-omni" rev-parse --short HEAD)) ready."
