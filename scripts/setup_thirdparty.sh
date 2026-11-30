#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TARGET="$ROOT_DIR/thirdparty/MiniCPM-V-Apps"

if [ -d "$TARGET/llama.cpp-omni" ] && [ -f "$TARGET/llama.cpp-omni/CMakeLists.txt" ]; then
  echo "thirdparty/MiniCPM-V-Apps + llama.cpp-omni already present."
  exit 0
fi

MINICPM_APPS_COMMIT="${MINICPM_APPS_COMMIT:-cd51d084fefa261870ba4f5cef5711f2faf14890}"
LLAMA_OMNI_COMMIT="${LLAMA_OMNI_COMMIT:-eefebf4e399a3cc99119cb097d6f4c9e8f329365}"

mkdir -p "$ROOT_DIR/thirdparty"
git clone https://github.com/OpenBMB/MiniCPM-V-Apps.git "$TARGET"
git -C "$TARGET" checkout "$MINICPM_APPS_COMMIT" || echo "WARN: fallback to default HEAD"
git -C "$TARGET" submodule update --init --depth 1 llama.cpp-omni
git -C "$TARGET/llama.cpp-omni" fetch --depth 1 origin "$LLAMA_OMNI_COMMIT" && git -C "$TARGET/llama.cpp-omni" checkout "$LLAMA_OMNI_COMMIT" || true
echo "Pinned MiniCPM-V-Apps ($(git -C "$TARGET" rev-parse --short HEAD)) & llama.cpp-omni ($(git -C "$TARGET/llama.cpp-omni" rev-parse --short HEAD)) ready."
