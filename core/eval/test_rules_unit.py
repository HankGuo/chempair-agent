#!/usr/bin/env python3
"""Comprehensive unit tests for ChemPair core rule database, CAS validator, and GB 15603-2022 compatibility graph."""
from __future__ import annotations

import sqlite3
import tempfile
import unittest
from pathlib import Path
import sys

CORE_DATA = Path(__file__).resolve().parents[1] / "data"
sys.path.insert(0, str(CORE_DATA))

from build_knowledge_db import build_db, is_valid_cas  # noqa: E402


class ChemPairRulesTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.tmpdir = tempfile.TemporaryDirectory()
        cls.db_path = Path(cls.tmpdir.name) / "test_chempair_rules.db"
        cls.stats = build_db(cls.db_path)
        cls.conn = sqlite3.connect(cls.db_path)

    @classmethod
    def tearDownClass(cls) -> None:
        cls.conn.close()
        cls.tmpdir.cleanup()

    def test_cas_check_digit_validation(self) -> None:
        valid = ["7664-93-9", "7647-01-0", "7681-52-9", "67-64-1", "64-17-5", "7789-78-8", "107-07-3"]
        for c in valid:
            self.assertTrue(is_valid_cas(c), f"Expected valid CAS: {c}")

        invalid = ["7664-93-8", "7681-52-0", "67-64-2", "1-22-3", "7664939", "abc-12-3", "7664-933-9"]
        for c in invalid:
            self.assertFalse(is_valid_cas(c), f"Expected invalid CAS: {c}")

    def test_seed_catalog_and_ghs_populated(self) -> None:
        self.assertGreaterEqual(self.stats["chemicals"], 40)
        self.assertEqual(self.stats["ghs_statements"], 304)
        cur = self.conn.cursor()
        cur.execute("SELECT name_zh, primary_group FROM chemicals WHERE cas = '7681-52-9'")
        row = cur.fetchone()
        self.assertEqual(row, ("次氯酸钠", "HYPOCHLORITE"))

    def test_alias_resolution_multilingual(self) -> None:
        cur = self.conn.cursor()
        for q, expected_cas in [
            ("84消毒液", "7681-52-9"),
            ("洁厕灵", "7647-01-0"),
            ("hno3", "7697-37-2"),
            ("un1090", "67-64-1"),
            ("烧碱", "1310-73-2"),
        ]:
            cur.execute("SELECT cas FROM chemical_aliases WHERE alias_norm = ?", (q.lower().replace(" ", ""),))
            res = cur.fetchone()
            self.assertIsNotNone(res, f"Missing alias: {q}")
            self.assertEqual(res[0], expected_cas)

    def test_fatal_specific_pairs_present(self) -> None:
        cur = self.conn.cursor()
        a, b = sorted(["7681-52-9", "7647-01-0"])
        cur.execute(
            "SELECT severity, reaction_product FROM specific_pair_rules WHERE cas_a=? AND cas_b=?",
            (a, b),
        )
        row = cur.fetchone()
        self.assertIsNotNone(row)
        self.assertEqual(row[0], "FATAL")
        self.assertIn("Cl", row[1])


if __name__ == "__main__":
    unittest.main(verbosity=2)
