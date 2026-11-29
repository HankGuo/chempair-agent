#!/usr/bin/env bash
set -euo pipefail

CACHE_DIR="${CHEMPAIR_MODELS_DIR:-$HOME/.cache/chempair/models}"
V47_DIR="$CACHE_DIR/minicpm-v-4_7-1b"
OCR_DIR="$CACHE_DIR/minicpm-ocr-1.0"
mkdir -p "$V47_DIR" "$OCR_DIR"

fetch() {
  local url="$1"
  local out="$2"
  local tmp="${out}.tmp"
  if [ -f "$out" ] && [ -s "$out" ]; then
    echo "exists: $out ($(ls -lh "$out" | awk '{print $5}'))"
    return 0
  fi
  echo "downloading: $out"
  curl -fL --retry 3 --retry-delay 2 --max-time 3600 -C - -o "$tmp" "$url"
  mv "$tmp" "$out"
  echo "ready: $out ($(ls -lh "$out" | awk '{print $5}'))"
}

fetch "https://modelscope.cn/models/OpenBMB/MiniCPM-V-4.7-1B-gguf/resolve/master/MiniCPM-V-4_7-1B-Q4_K_M.gguf" "$V47_DIR/MiniCPM-V-4_7-1B-Q4_K_M.gguf"
fetch "https://modelscope.cn/models/OpenBMB/MiniCPM-V-4.7-1B-gguf/resolve/master/mmproj-model-f16.gguf" "$V47_DIR/mmproj-model-f16.gguf"

fetch "https://modelscope.cn/api/v1/models/zerg13/MiniCPM-V-Apps-gguf/repo?Revision=master&FilePath=MiniCPM-OCR-1.0/MiniCPM-OCR-1_0-Q4_K_M.gguf" "$OCR_DIR/MiniCPM-OCR-1_0-Q4_K_M.gguf"
fetch "https://modelscope.cn/api/v1/models/zerg13/MiniCPM-V-Apps-gguf/repo?Revision=master&FilePath=MiniCPM-OCR-1.0/MiniCPM-OCR-1_0-mmproj-F16-4x.gguf" "$OCR_DIR/MiniCPM-OCR-1_0-mmproj-F16-4x.gguf"
fetch "https://modelscope.cn/api/v1/models/zerg13/MiniCPM-V-Apps-gguf/repo?Revision=master&FilePath=MiniCPM-OCR-1.0/PPDocLayoutV3_fix4.onnx" "$OCR_DIR/PPDocLayoutV3_fix4.onnx"

ls -lh "$V47_DIR" "$OCR_DIR"
