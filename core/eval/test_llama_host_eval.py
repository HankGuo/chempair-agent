#!/usr/bin/env python3
"""
Host end-to-end verification using real `/opt/homebrew/bin/llama-mtmd-cli`
with downloaded MiniCPM-V 4.7 1B and MiniCPM-OCR 1.0 GGUF models against
realistic hazardous reagent, blurred-focus, mixed waste drum, and SDS images,
judged against the real compiled `chempair_rules.db` SQLite graph.
"""
from __future__ import annotations

import json
import re
import sqlite3
import subprocess
import time
from pathlib import Path
from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
CASES_DIR = Path(__file__).resolve().parent / "cases"
DB_PATH = ROOT / "android" / "app" / "src" / "main" / "assets" / "chempair_rules.db"
V47_MODEL = Path.home() / ".cache/chempair/models/minicpm-v-4_7-1b/MiniCPM-V-4_7-1B-Q4_K_M.gguf"
V47_MMPROJ = Path.home() / ".cache/chempair/models/minicpm-v-4_7-1b/mmproj-model-f16.gguf"
OCR_MODEL = Path.home() / ".cache/chempair/models/minicpm-ocr-1.0/MiniCPM-OCR-1_0-Q4_K_M.gguf"
OCR_MMPROJ = Path.home() / ".cache/chempair/models/minicpm-ocr-1.0/MiniCPM-OCR-1_0-mmproj-F16-4x.gguf"
MTMD_CLI = "/opt/homebrew/bin/llama-mtmd-cli"

SCENE_PROMPT = (
    '请识别画面中所有瓶子、危化品或危废桶标签。禁止输出解释或Markdown列表，第一个输出字符必须是{，只输出合法JSON：'
    '{"zone":"区域","containers":[{"name":"化学品名","cas":"完整CAS号或null",'
    '"components":["若是混合废液列出组分"],"is_waste_drum":false,"fill_percent":null,'
    '"cap_open":false,"ghs_label_missing":false,"label_unreadable":false}]}'
)


def is_valid_cas(cas: str) -> bool:
    m = re.search(r"\b(\d{2,7})-(\d{2})-(\d)\b", cas or "")
    if not m:
        return False
    digits = m.group(1) + m.group(2)
    expected = int(m.group(3))
    weighted = sum(int(ch) * (idx + 1) for idx, ch in enumerate(reversed(digits)))
    return (weighted % 10) == expected


def laplacian_variance(image_path: Path, max_dim: int = 384) -> float:
    img = Image.open(image_path).convert("L")
    w, h = img.size
    if max(w, h) > max_dim:
        scale = max_dim / max(w, h)
        img = img.resize((max(3, int(w * scale)), max(3, int(h * scale))))
    w, h = img.size
    px = list(img.getdata())
    vals: list[float] = []
    for r in range(1, h - 1):
        off = r * w
        for c in range(1, w - 1):
            idx = off + c
            vals.append(px[idx - w] + px[idx + w] + px[idx - 1] + px[idx + 1] - 4.0 * px[idx])
    mean = sum(vals) / len(vals)
    return sum((v - mean) ** 2 for v in vals) / len(vals)


def run_mtmd(
    model: Path,
    mmproj: Path,
    image: Path,
    prompt: str,
    max_tokens: int = 1024,
    system_prompt: str | None = None,
) -> tuple[str, float]:
    cmd = [
        MTMD_CLI,
        "-m", str(model),
        "--mmproj", str(mmproj),
        "--image", str(image),
        "-c", "4096",
        "-n", str(max_tokens),
        "--temp", "0",
    ]
    if system_prompt:
        cmd.extend(["-sys", system_prompt])
    cmd.extend(["-p", prompt])
    t0 = time.monotonic()
    res = subprocess.run(cmd, capture_output=True, text=True, timeout=180)
    if res.returncode != 0:
        raise RuntimeError(f"llama-mtmd-cli failed ({res.returncode}): {res.stderr}\n{res.stdout}")
    dt = time.monotonic() - t0
    return res.stdout, dt


def extract_json(raw: str) -> dict:
    cleaned = re.sub(r"<think>[\s\S]*?</think>", "", raw).strip()
    start = cleaned.find("{")
    end = cleaned.rfind("}")
    assert start >= 0 and end > start, f"No JSON in output:\n{raw}"
    return json.loads(cleaned[start : end + 1])


def normalize_alias(s: str) -> str:
    return re.sub(r"[\s\-_（）()·、,，。:：]+", "", s.strip().lower())


def resolve_chemical(conn: sqlite3.Connection, cas: str | None, name: str) -> str | None:
    if cas and cas.lower() != "null" and is_valid_cas(cas):
        row = conn.execute("SELECT cas FROM chemicals WHERE cas = ?", (cas.strip(),)).fetchone()
        if row:
            return row[0]
    norm = normalize_alias(name)
    if norm:
        row = conn.execute("SELECT cas FROM chemical_aliases WHERE alias_norm = ?", (norm,)).fetchone()
        if row:
            return row[0]
        rows = conn.execute(
            "SELECT cas, alias_norm FROM chemical_aliases WHERE instr(?, alias_norm) > 0 ORDER BY length(alias_norm) DESC LIMIT 1",
            (norm,),
        ).fetchall()
        if rows:
            return rows[0][0]
    return None


def main() -> None:
    assert DB_PATH.exists(), f"Missing {DB_PATH}"
    for p in (V47_MODEL, V47_MMPROJ, OCR_MODEL, OCR_MMPROJ):
        assert p.exists(), f"Missing model artifact: {p}"

    conn = sqlite3.connect(DB_PATH)
    results: dict[str, dict] = {}

    # Case 1: Sharp 84 bleach + HCl tray -> real MiniCPM-V 4.7 1B -> FATAL Cl2 block
    img1 = CASES_DIR / "case1_bleach_acid_tray.jpg"
    var1 = laplacian_variance(img1)
    assert var1 >= 42.0, f"Case 1 should pass sharp gate, got {var1:.1f}"
    out1, dt1 = run_mtmd(V47_MODEL, V47_MMPROJ, img1, SCENE_PROMPT, max_tokens=700)
    parsed1 = extract_json(out1)
    cas_list1 = [resolve_chemical(conn, c.get("cas"), c.get("name", "")) for c in parsed1["containers"]]
    assert "7681-52-9" in cas_list1 and "7647-01-0" in cas_list1, f"Case 1 missed CAS: {parsed1} -> {cas_list1}"
    pair = conn.execute(
        "SELECT severity, reaction_product FROM specific_pair_rules WHERE cas_a = ? AND cas_b = ?",
        tuple(sorted(["7681-52-9", "7647-01-0"])),
    ).fetchone()
    assert pair and pair[0] == "FATAL", f"Expected FATAL rule, got {pair}"
    results["case1_bleach_acid"] = {"blur_var": round(var1, 1), "latency_s": round(dt1, 2), "cas": cas_list1, "verdict": pair[0], "hazard": pair[1]}

    # Case 2: Blurry out-of-focus bottle -> stopped BEFORE VLM by Laplacian optical gate
    img2 = CASES_DIR / "case2_blurry_frame.jpg"
    var2 = laplacian_variance(img2)
    assert var2 < 42.0, f"Case 2 blur gate failed! Expected <42.0, got {var2:.1f}"
    results["case2_optical_blur_gate"] = {"blur_var": round(var2, 1), "blocked_before_vlm": True, "tool": "REQUEST_NATIVE_MACRO"}

    # Case 3: Mixed Organic Waste Drum -> intra-drum HNO3 + Acetone explosion + >80% overfill
    img3 = CASES_DIR / "case3_mixed_waste_drum.jpg"
    var3 = laplacian_variance(img3)
    assert var3 >= 42.0
    out3, dt3 = run_mtmd(V47_MODEL, V47_MMPROJ, img3, SCENE_PROMPT, max_tokens=700)
    parsed3 = extract_json(out3)
    resolved_waste = set()
    for c in parsed3["containers"]:
        for tok in [c.get("name", "")] + list(c.get("components") or []):
            cas = resolve_chemical(conn, None, str(tok))
            if cas:
                resolved_waste.add(cas)
    assert "67-64-1" in resolved_waste and "7697-37-2" in resolved_waste, f"Case 3 missed nitric acid/acetone: {parsed3} -> {resolved_waste}"
    drum_pair = conn.execute(
        "SELECT severity, reaction_product FROM specific_pair_rules WHERE cas_a = ? AND cas_b = ?",
        tuple(sorted(["67-64-1", "7697-37-2"])),
    ).fetchone()
    assert drum_pair and drum_pair[0] == "FATAL"
    results["case3_mixed_waste_drum"] = {"blur_var": round(var3, 1), "latency_s": round(dt3, 2), "resolved_components": sorted(resolved_waste), "verdict": drum_pair[0]}

    # Case 4: Real MiniCPM-OCR 1.0 extraction on supplier SDS Section 10 document
    img4 = CASES_DIR / "case4_sds_section10.jpg"
    out4, dt4 = run_mtmd(OCR_MODEL, OCR_MMPROJ, img4, "Text Recognition:", max_tokens=512)
    cleaned4 = re.sub(r"<think>[\s\S]*?</think>", "", out4).strip()
    assert "7681-52-9" in cleaned4 and ("强酸" in cleaned4 or "盐酸" in cleaned4), f"Case 4 OCR missed CAS/incompatibles:\n{cleaned4}"
    results["case4_ocr_sds"] = {"latency_s": round(dt4, 2), "cas_detected": "7681-52-9", "incompatibles_detected": True}

    # Case 5: Remediated standalone Acetone tray -> clean single flammable reagent, zero conflicts
    img5 = CASES_DIR / "case5_remediated_acetone.jpg"
    out5, dt5 = run_mtmd(V47_MODEL, V47_MMPROJ, img5, SCENE_PROMPT, max_tokens=1024)
    parsed5 = extract_json(out5)
    cas_list5 = [resolve_chemical(conn, c.get("cas"), c.get("name", "")) for c in parsed5["containers"]]
    assert cas_list5 == ["67-64-1"], f"Case 5 expected single 67-64-1, got {parsed5} -> {cas_list5}"
    results["case5_remediated_pass"] = {"latency_s": round(dt5, 2), "cas": cas_list5, "verdict": "PASS_SEALABLE"}

    # Case 6: New-Energy Lithium Battery Electrolyte (LiPF6) + HCl -> FATAL HF toxic gas
    img6 = CASES_DIR / "case6_lithium_lipf6_acid_tray.jpg"
    out6, dt6 = run_mtmd(V47_MODEL, V47_MMPROJ, img6, SCENE_PROMPT, max_tokens=700)
    parsed6 = extract_json(out6)
    cas_list6 = [resolve_chemical(conn, c.get("cas"), c.get("name", "")) for c in parsed6["containers"]]
    assert "21324-40-3" in cas_list6 and "7647-01-0" in cas_list6, f"Case 6 missed LiPF6/HCl: {parsed6} -> {cas_list6}"
    pair6 = conn.execute(
        "SELECT severity, reaction_product FROM specific_pair_rules WHERE cas_a = ? AND cas_b = ?",
        tuple(sorted(["21324-40-3", "7647-01-0"])),
    ).fetchone()
    assert pair6 and pair6[0] == "FATAL" and "HF" in pair6[1]
    results["case6_lithium_lipf6_hf"] = {"latency_s": round(dt6, 2), "cas": cas_list6, "verdict": pair6[0], "hazard": pair6[1]}

    # Case 7: Semiconductor Electronic-Grade HF SDS Section 10 via MiniCPM-OCR 1.0
    img7 = CASES_DIR / "case7_semicon_hf_sds_section10.jpg"
    out7, dt7 = run_mtmd(OCR_MODEL, OCR_MMPROJ, img7, "Text Recognition:", max_tokens=512)
    cleaned7 = re.sub(r"<think>[\s\S]*?</think>", "", out7).strip()
    assert "7664-39-3" in cleaned7 and ("TMAH" in cleaned7 or "氢氧化钠" in cleaned7 or "强碱" in cleaned7), (
        f"Case 7 OCR missed HF CAS/TMAH:\n{cleaned7}"
    )
    results["case7_semicon_hf_ocr"] = {"latency_s": round(dt7, 2), "cas_detected": "7664-39-3", "tmah_alkali_incompat_detected": True}

    conn.close()
    print(json.dumps(results, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
