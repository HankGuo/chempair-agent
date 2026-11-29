#!/usr/bin/env python3
"""
Builds and mathematically validates the offline SQLite deterministic chemical
compatibility & GHS knowledge database (`chempair_rules.db`) for ChemPair Agent.

Data sources:
- PubChem GHS Classification Rev.11 (2025) TSV (`ghscode_11.txt`, public domain)
- GB 15603-2022《危险化学品仓库储存通则》 storage group & hazardous waste matrix
- Verified CAS Registry Number mathematical check-digit validation (`cas.org` spec)
"""
from __future__ import annotations

import csv
import json
import sqlite3
from pathlib import Path

ROOT = Path(__file__).resolve().parent


def is_valid_cas(cas: str) -> bool:
    """Validate CAS Registry Number using the official weighted check digit."""
    parts = cas.strip().split("-")
    if len(parts) != 3:
        return False
    p1, p2, check_str = parts
    if not (p1.isdigit() and 2 <= len(p1) <= 7 and p2.isdigit() and len(p2) == 2 and check_str.isdigit() and len(check_str) == 1):
        return False
    digits = p1 + p2
    weighted_sum = sum(int(ch) * (idx + 1) for idx, ch in enumerate(reversed(digits)))
    return (weighted_sum % 10) == int(check_str)


def build_db(out_path: Path) -> dict:
    ghs_tsv = ROOT / "ghscode_11.txt"
    matrix_json = ROOT / "gb15603_matrix.json"
    seed_json = ROOT / "chemicals_seed.json"

    assert ghs_tsv.exists(), f"Missing {ghs_tsv}"
    assert matrix_json.exists(), f"Missing {matrix_json}"
    assert seed_json.exists(), f"Missing {seed_json}"

    matrix = json.loads(matrix_json.read_text(encoding="utf-8"))
    chemicals = json.loads(seed_json.read_text(encoding="utf-8"))

    # Strict validation before generating DB
    group_ids = {g["id"] for g in matrix["groups"]}
    seen_cas: set[str] = set()
    for item in chemicals:
        cas = item["cas"]
        assert is_valid_cas(cas), f"Invalid CAS check digit in seed: {cas} ({item['name_zh']})"
        assert cas not in seen_cas, f"Duplicate CAS in seed: {cas}"
        seen_cas.add(cas)
        assert item["group"] in group_ids, f"Unknown group {item['group']} on {cas}"
        for eg in item.get("extra_groups", []):
            assert eg in group_ids, f"Unknown extra_group {eg} on {cas}"

    for rule in matrix["specific_pair_rules"]:
        assert is_valid_cas(rule["cas_a"]) and rule["cas_a"] in seen_cas, f"Unseeded or invalid cas_a: {rule['cas_a']}"
        assert is_valid_cas(rule["cas_b"]) and rule["cas_b"] in seen_cas, f"Unseeded or invalid cas_b: {rule['cas_b']}"

    for gc in matrix["group_conflicts"]:
        assert gc["group_a"] in group_ids
        assert gc["group_b"] == "*" or gc["group_b"] in group_ids

    if out_path.exists():
        out_path.unlink()
    out_path.parent.mkdir(parents=True, exist_ok=True)

    conn = sqlite3.connect(out_path)
    cur = conn.cursor()

    cur.executescript(
        """
        PRAGMA journal_mode = DELETE;

        CREATE TABLE meta (
            key TEXT PRIMARY KEY,
            value TEXT NOT NULL
        );

        CREATE TABLE hazard_groups (
            id TEXT PRIMARY KEY,
            name_zh TEXT NOT NULL,
            name_en TEXT NOT NULL,
            ghs TEXT NOT NULL,
            default_rule TEXT NOT NULL
        );

        CREATE TABLE chemicals (
            cas TEXT PRIMARY KEY,
            un_number TEXT,
            name_zh TEXT NOT NULL,
            name_en TEXT NOT NULL,
            formula TEXT NOT NULL,
            primary_group TEXT NOT NULL,
            extra_groups_json TEXT NOT NULL,
            ghs_pictograms_json TEXT NOT NULL,
            h_codes_json TEXT NOT NULL,
            control_flag TEXT NOT NULL,
            storage_note TEXT NOT NULL,
            source_type TEXT NOT NULL DEFAULT 'BUILTIN_SEED'
        );

        CREATE TABLE chemical_aliases (
            alias_norm TEXT NOT NULL,
            alias_raw TEXT NOT NULL,
            cas TEXT NOT NULL,
            PRIMARY KEY (alias_norm, cas),
            FOREIGN KEY (cas) REFERENCES chemicals(cas) ON DELETE CASCADE
        );
        CREATE INDEX idx_alias_norm ON chemical_aliases(alias_norm);

        CREATE TABLE group_conflicts (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            group_a TEXT NOT NULL,
            group_b TEXT NOT NULL,
            severity TEXT NOT NULL,
            action TEXT NOT NULL,
            hazard TEXT NOT NULL,
            regulation TEXT NOT NULL
        );

        CREATE TABLE specific_pair_rules (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            cas_a TEXT NOT NULL,
            cas_b TEXT NOT NULL,
            severity TEXT NOT NULL,
            action TEXT NOT NULL,
            reaction_product TEXT NOT NULL,
            explanation TEXT NOT NULL,
            regulation TEXT NOT NULL,
            source_type TEXT NOT NULL DEFAULT 'BUILTIN_SEED'
        );

        CREATE TABLE ghs_statements (
            h_code TEXT NOT NULL,
            statement TEXT NOT NULL,
            hazard_class TEXT NOT NULL,
            category TEXT NOT NULL,
            un_division TEXT NOT NULL,
            pictogram TEXT NOT NULL,
            signal_word TEXT NOT NULL,
            p_code TEXT NOT NULL
        );
        CREATE INDEX idx_ghs_hcode ON ghs_statements(h_code);

        CREATE TABLE sds_documents (
            id TEXT PRIMARY KEY,
            cas TEXT,
            chemical_name TEXT NOT NULL,
            section2_hazards TEXT NOT NULL,
            section7_storage TEXT NOT NULL,
            section10_incompatibles TEXT NOT NULL,
            raw_ocr_markdown TEXT NOT NULL,
            sha256_hash TEXT NOT NULL,
            created_at INTEGER NOT NULL
        );
        """
    )

    cur.execute("INSERT INTO meta VALUES (?, ?)", ("schema_version", matrix["schema_version"]))
    cur.execute("INSERT INTO meta VALUES (?, ?)", ("seed_revision", "20261129-r2"))
    cur.execute("INSERT INTO meta VALUES (?, ?)", ("standard_ref", matrix["standard_ref"]))

    for g in matrix["groups"]:
        cur.execute(
            "INSERT INTO hazard_groups VALUES (?, ?, ?, ?, ?)",
            (g["id"], g["name_zh"], g["name_en"], g["ghs"], g["default_rule"]),
        )

    alias_count = 0
    for c in chemicals:
        cas = c["cas"]
        cur.execute(
            "INSERT INTO chemicals VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'BUILTIN_SEED')",
            (
                cas,
                c.get("un", ""),
                c["name_zh"],
                c["name_en"],
                c["formula"],
                c["group"],
                json.dumps(c.get("extra_groups", []), ensure_ascii=False),
                json.dumps(c.get("ghs_pictograms", []), ensure_ascii=False),
                json.dumps(c.get("h_codes", []), ensure_ascii=False),
                c.get("control_flag", "NONE"),
                c["storage_note"],
            ),
        )
        candidates = [c["name_zh"], c["name_en"], c["formula"], cas] + c.get("aliases", [])
        if c.get("un"):
            candidates.append(f"UN {c['un']}")
            candidates.append(f"UN{c['un']}")
        for raw in candidates:
            norm = raw.strip().lower().replace(" ", "")
            if norm:
                cur.execute(
                    "INSERT OR IGNORE INTO chemical_aliases VALUES (?, ?, ?)",
                    (norm, raw.strip(), cas),
                )
                alias_count += 1

    for gc in matrix["group_conflicts"]:
        cur.execute(
            "INSERT INTO group_conflicts (group_a, group_b, severity, action, hazard, regulation) VALUES (?, ?, ?, ?, ?, ?)",
            (gc["group_a"], gc["group_b"], gc["severity"], gc["action"], gc["hazard"], gc["regulation"]),
        )

    for rule in matrix["specific_pair_rules"]:
        a, b = sorted([rule["cas_a"], rule["cas_b"]])
        cur.execute(
            "INSERT INTO specific_pair_rules (cas_a, cas_b, severity, action, reaction_product, explanation, regulation, source_type) VALUES (?, ?, ?, ?, ?, ?, ?, 'BUILTIN_SEED')",
            (a, b, rule["severity"], rule["action"], rule["reaction_product"], rule["explanation"], rule["regulation"]),
        )

    ghs_rows = 0
    raw_bytes = ghs_tsv.read_bytes()
    try:
        ghs_text = raw_bytes.decode("utf-8")
    except UnicodeDecodeError:
        ghs_text = raw_bytes.decode("cp1252")
    reader = csv.DictReader(ghs_text.splitlines(), delimiter="\t")
    for row in reader:
        cur.execute(
            "INSERT INTO ghs_statements VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            (
                row["H-Code"].strip(),
                row["Hazard Statement"].strip(),
                row["GHS Hazard Class"].strip(),
                row["GHS Hazard Category"].strip(),
                row["UN Model Regulations class or Division"].strip(),
                row["GHS Pictogram"].strip(),
                row["GHSSignalWord"].strip(),
                row["P-Code"].strip(),
            ),
        )
        ghs_rows += 1

    conn.commit()
    unique_aliases = cur.execute("SELECT COUNT(*) FROM chemical_aliases").fetchone()[0]
    conn.close()
    return {
        "chemicals": len(chemicals),
        "aliases": unique_aliases,
        "group_conflicts": len(matrix["group_conflicts"]),
        "specific_pair_rules": len(matrix["specific_pair_rules"]),
        "ghs_statements": ghs_rows,
        "db_bytes": out_path.stat().st_size,
    }


if __name__ == "__main__":
    db_file = ROOT.parent.parent / "android" / "app" / "src" / "main" / "assets" / "chempair_rules.db"
    stats = build_db(db_file)
    print(f"Built {db_file}: {json.dumps(stats, ensure_ascii=False)}")
