#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APK_PATH="${1:-$ROOT_DIR/android/app/build/outputs/apk/debug/app-debug.apk}"
CACHE_DIR="${CHEMPAIR_MODELS_DIR:-$HOME/.cache/chempair/models}"
PKG="com.chempair.agent"
DEVICE_MODEL_ROOT="/sdcard/Android/data/$PKG/files/models"

if ! command -v adb >/dev/null 2>&1; then
  echo "ERROR: adb not found in PATH" >&2
  exit 1
fi

DEVICES=$(adb devices | awk 'NR>1 && $2=="device" {print $1}')
if [ -z "$DEVICES" ]; then
  echo "ERROR: 未检测到已开启 USB 调试的安卓手机。"
  echo "请在手机（如 Nokia X6 或任意 6GB+ ARM64 安卓机）上：设置 -> 关于手机 -> 连续点击版本号开启开发者选项 -> 打开 USB 调试 -> 连接电脑并授权。"
  exit 2
fi

DEVICE_ARGS=()
if [ -n "${ANDROID_SERIAL:-}" ]; then
  DEVICE_ARGS=(-s "$ANDROID_SERIAL")
fi

echo "==> 检查 APK: $APK_PATH"
if [ ! -f "$APK_PATH" ]; then
  echo "ERROR: APK 不存在，请先运行 cd $ROOT_DIR/android && ./gradlew assembleDebug" >&2
  exit 1
fi

echo "==> 安装 ChemPair Agent APK (若华为鸿蒙弹出安全确认，请在手机屏幕点击「继续安装」)..."
adb "${DEVICE_ARGS[@]}" install -r "$APK_PATH" || {
  echo "WARN: adb install 被系统安装器拦截，已同步将 APK 备份至手机 /sdcard/Download/ChemPair-Agent-arm64-debug.apk，可在手机「文件管理 -> Download」直接点击安装。"
  adb "${DEVICE_ARGS[@]}" push "$APK_PATH" /sdcard/Download/ChemPair-Agent-arm64-debug.apk
}
adb "${DEVICE_ARGS[@]}" shell pm grant "$PKG" android.permission.CAMERA 2>/dev/null || true

push_if_needed() {
  local src="$1"
  local dst="$2"
  if [ ! -f "$src" ]; then
    echo "SKIP (本地未缓存): $src"
    return 0
  fi
  local local_sz remote_sz
  local_sz=$(stat -f%z "$src" 2>/dev/null || stat -c%s "$src")
  remote_sz=$(adb "${DEVICE_ARGS[@]}" shell "stat -c%s '$dst' 2>/dev/null || echo 0" | tr -d '\r')
  if [ "$local_sz" = "$remote_sz" ]; then
    echo "READY (已存在且大小一致): $dst ($local_sz bytes)"
  else
    echo "PUSH: $src -> $dst ($(($local_sz / 1024 / 1024)) MB)"
    adb "${DEVICE_ARGS[@]}" push "$src" "$dst"
  fi
}

adb "${DEVICE_ARGS[@]}" shell mkdir -p "$DEVICE_MODEL_ROOT/minicpm-v-4_7-1b" "$DEVICE_MODEL_ROOT/minicpm-ocr-1.0" /sdcard/Pictures/ChemPairEval

echo "==> 推送 MiniCPM-V 4.7 1B 主力视觉模型..."
push_if_needed "$CACHE_DIR/minicpm-v-4_7-1b/MiniCPM-V-4_7-1B-Q4_K_M.gguf" "$DEVICE_MODEL_ROOT/minicpm-v-4_7-1b/MiniCPM-V-4_7-1B-Q4_K_M.gguf"
push_if_needed "$CACHE_DIR/minicpm-v-4_7-1b/mmproj-model-f16.gguf" "$DEVICE_MODEL_ROOT/minicpm-v-4_7-1b/mmproj-model-f16.gguf"

echo "==> 推送 MiniCPM-OCR 1.0 (SDS 离线编译器)..."
push_if_needed "$CACHE_DIR/minicpm-ocr-1.0/MiniCPM-OCR-1_0-Q4_K_M.gguf" "$DEVICE_MODEL_ROOT/minicpm-ocr-1.0/MiniCPM-OCR-1_0-Q4_K_M.gguf"
push_if_needed "$CACHE_DIR/minicpm-ocr-1.0/MiniCPM-OCR-1_0-mmproj-F16-4x.gguf" "$DEVICE_MODEL_ROOT/minicpm-ocr-1.0/MiniCPM-OCR-1_0-mmproj-F16-4x.gguf"
push_if_needed "$CACHE_DIR/minicpm-ocr-1.0/PPDocLayoutV3_fix4.onnx" "$DEVICE_MODEL_ROOT/minicpm-ocr-1.0/PPDocLayoutV3_fix4.onnx"

echo "==> 推送 7 张离线路测验证样例图（含锂电六氟磷酸锂+盐酸、半导体电子级HF SDS）至手机相册 /sdcard/Pictures/ChemPairEval/..."
for img in "$ROOT_DIR/core/eval/cases/"*.jpg; do
  [ -f "$img" ] || continue
  adb "${DEVICE_ARGS[@]}" push "$img" "/sdcard/Pictures/ChemPairEval/$(basename "$img")" >/dev/null
done

echo "==> 触发媒体库刷新并启动 ChemPair Agent..."
adb "${DEVICE_ARGS[@]}" shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Pictures/ChemPairEval >/dev/null || true
adb "${DEVICE_ARGS[@]}" shell am start -n "$PKG/.ui.MainActivity"
echo "DONE: 全部安装与模型推送完成，可拔掉数据线纯离线赴户外/仓库测试！"
