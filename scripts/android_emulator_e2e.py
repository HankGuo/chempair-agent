#!/usr/bin/env python3
"""
Automated ARM64 Android Emulator (`cg_api34`) end-to-end verification runner:
- Boots `cg_api34` headless if no emulator/device is currently online
- Installs `app-debug.apk` & `app-debug-androidTest.apk`
- Executes full JUnit4 + Espresso instrumentation suite (`EndToEndInstrumentationTest`)
- Exercises real UI screens via ADB, captures screenshots, verifies real generated PDF,
  and checks `logcat` for zero unhandled crashes / FATAL EXCEPTIONs.
"""
from __future__ import annotations

import os
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ANDROID_DIR = ROOT / "android"
SDK_DIR = Path(os.environ.get("ANDROID_HOME", str(Path.home() / "Library/Android/sdk")))
ADB = str(SDK_DIR / "platform-tools" / "adb")
EMULATOR = str(SDK_DIR / "emulator" / "emulator")
AVD_NAME = os.environ.get("CHEMPAIR_AVD", "cg_api34")
PKG = "com.chempair.agent"
ARTIFACT_DIR = ROOT / "core" / "eval" / "emulator_artifacts"


def run(cmd: list[str], timeout: int = 120, check: bool = True) -> subprocess.CompletedProcess[str]:
    return subprocess.run(cmd, capture_output=True, text=True, timeout=timeout, check=check)


def list_devices() -> list[str]:
    res = run([ADB, "devices"])
    out: list[str] = []
    for line in res.stdout.splitlines()[1:]:
        parts = line.split()
        if len(parts) >= 2 and parts[1] == "device":
            out.append(parts[0])
    return out


def avd_name_for(serial: str) -> str:
    res = run([ADB, "-s", serial, "emu", "avd", "name"], timeout=5, check=False)
    return res.stdout.splitlines()[0].strip() if res.stdout.strip() else ""


def ensure_emulator_running() -> tuple[str, subprocess.Popen[bytes] | None]:
    for d in list_devices():
        if not d.startswith("emulator-") or avd_name_for(d) == AVD_NAME:
            return d, None

    used_ports = {int(d.split("-")[1]) for d in list_devices() if d.startswith("emulator-") and d.split("-")[1].isdigit()}
    port = 5558
    while port in used_ports:
        port += 2
    target_serial = f"emulator-{port}"

    print(f"Booting headless ARM64 emulator '{AVD_NAME}' on port {port}...")
    proc = subprocess.Popen(
        [
            EMULATOR,
            "-avd", AVD_NAME,
            "-port", str(port),
            "-memory", os.environ.get("CHEMPAIR_EMU_MEM_MB", "4096"),
            "-no-window",
            "-no-audio",
            "-no-boot-anim",
            "-no-snapshot-save",
            "-gpu", "swiftshader_indirect",
        ],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    deadline = time.monotonic() + 180
    ready = False
    while time.monotonic() < deadline:
        if target_serial in list_devices():
            booted = run([ADB, "-s", target_serial, "shell", "getprop", "sys.boot_completed"], check=False)
            if booted.stdout.strip() == "1":
                ready = True
                break
        time.sleep(2)
    if not ready:
        proc.terminate()
        raise RuntimeError(f"Emulator '{AVD_NAME}' failed to come online on {target_serial} within 180s")
    time.sleep(3)
    return target_serial, proc


def main() -> None:
    apk = ANDROID_DIR / "app/build/outputs/apk/debug/app-debug.apk"
    test_apk = ANDROID_DIR / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
    assert apk.exists(), f"Missing {apk}; build with ./gradlew assembleDebug"
    assert test_apk.exists(), f"Missing {test_apk}; build with ./gradlew assembleDebugAndroidTest"

    ARTIFACT_DIR.mkdir(parents=True, exist_ok=True)
    serial, started_proc = ensure_emulator_running()
    print(f"Using Android target: {serial}")

    try:
        run([ADB, "-s", serial, "logcat", "-c"], check=False)
        print("Installing app & androidTest APKs...")
        run([ADB, "-s", serial, "install", "-r", str(apk)], timeout=120)
        run([ADB, "-s", serial, "install", "-r", str(test_apk)], timeout=120)
        run([ADB, "-s", serial, "shell", "pm", "grant", PKG, "android.permission.CAMERA"], check=False)

        # Push real MiniCPM-V 4.7 1B & MiniCPM-OCR 1.0 weights when CHEMPAIR_PUSH_REAL_MODELS=1
        require_real_models = os.environ.get("CHEMPAIR_PUSH_REAL_MODELS") == "1"
        if require_real_models:
            cache = Path.home() / ".cache/chempair/models"
            model_specs = {
                "minicpm-v-4_7-1b": ["MiniCPM-V-4_7-1B-Q4_K_M.gguf", "mmproj-model-f16.gguf"],
                "minicpm-ocr-1.0": [
                    "MiniCPM-OCR-1_0-Q4_K_M.gguf",
                    "MiniCPM-OCR-1_0-mmproj-F16-4x.gguf",
                    "PPDocLayoutV3_fix4.onnx",
                ],
            }
            for model_id, files in model_specs.items():
                dst_dir = f"/sdcard/Android/data/{PKG}/files/models/{model_id}"
                run([ADB, "-s", serial, "shell", "mkdir", "-p", dst_dir])
                for fn in files:
                    src = cache / model_id / fn
                    assert src.exists(), f"Missing model artifact: {src}"
                    remote_sz = run([ADB, "-s", serial, "shell", f"stat -c%s '{dst_dir}/{fn}' 2>/dev/null || echo 0"]).stdout.strip()
                    if str(src.stat().st_size) != remote_sz:
                        print(f"Pushing {model_id}/{fn} ({src.stat().st_size // (1024 * 1024)} MB)...")
                        run([ADB, "-s", serial, "push", str(src), f"{dst_dir}/{fn}"], timeout=300)

        print("Running Instrumentation E2E suite (EndToEndInstrumentationTest)...")
        inst_cmd = [
            ADB, "-s", serial, "shell", "am", "instrument", "-w",
            "-e", "class", f"{PKG}.EndToEndInstrumentationTest",
        ]
        if require_real_models:
            inst_cmd.extend(["-e", "requireRealModels", "true"])
        inst_cmd.append(f"{PKG}.test/androidx.test.runner.AndroidJUnitRunner")
        inst = run(inst_cmd, timeout=1500, check=False)
        print(inst.stdout)
        e2e_logs = run([ADB, "-s", serial, "logcat", "-d", "-s", "CHEMPAIR_E2E:I", "NativeLlamaBridge:I"], check=False)
        if e2e_logs.stdout.strip():
            print("=== On-Device Real Inference Logs ===")
            print(e2e_logs.stdout)
        if inst.returncode != 0 or "FAILURES!!!" in inst.stdout or "OK (" not in inst.stdout:
            raise AssertionError(f"Instrumentation suite failed:\n{inst.stdout}\n{inst.stderr}")

        # Launch MainActivity & capture visual verification screenshot
        run([ADB, "-s", serial, "shell", "am", "start", "-W", "-n", f"{PKG}/.ui.MainActivity"])
        time.sleep(2)
        shot_main = ARTIFACT_DIR / "main_activity.png"
        png_main = subprocess.run([ADB, "-s", serial, "exec-out", "screencap", "-p"], capture_output=True, check=True)
        shot_main.write_bytes(png_main.stdout)
        print(f"Captured UI screenshot: {shot_main} ({shot_main.stat().st_size} bytes)")

        # Verify PDF report exists inside app internal storage
        pdf_list = run(
            [ADB, "-s", serial, "shell", "run-as", PKG, "ls", "-la", "files/reports"],
            check=False,
        )
        print("Generated on-device reports:\n" + pdf_list.stdout)
        assert "chempair_seal_" in pdf_list.stdout, f"No PDF report found in app files/reports: {pdf_list.stdout}"

        logs = run([ADB, "-s", serial, "logcat", "-d", "*:E"], check=False).stdout
        fatal_lines = [l for l in logs.splitlines() if "FATAL EXCEPTION" in l or "Fatal signal" in l]
        assert not fatal_lines, f"Detected native/JVM crash in logcat:\n" + "\n".join(fatal_lines)
        print("Emulator ARM64 E2E verification PASSED with zero crashes.")
    finally:
        if started_proc is not None:
            run([ADB, "-s", serial, "emu", "kill"], check=False)
            try:
                started_proc.wait(timeout=20)
            except subprocess.TimeoutExpired:
                started_proc.kill()


if __name__ == "__main__":
    main()
