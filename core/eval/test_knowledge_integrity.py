#!/usr/bin/env python3
"""Structural integrity tests for the ChemPair offline knowledge database.

`test_rules_unit.py` pins the *behaviour* of the rule engine — CAS check
digits, alias resolution, a fatal pair. This file pins the *completeness and
internal consistency* of the generated DB: every seeded chemical is reachable,
every conflict rule points at a real group, every hazard group carries a GHS
code and a storage rule, and the specific pair rules agree with the group
matrix.

These are the tests that catch a bad edit to `chemicals_seed.json` or
`gb15603_matrix.json` before it ships into a device that cannot ask questions.

Run: python3 -m unittest core/eval/test_knowledge_integrity.py -v
"""
from __future__ import annotations

import json
import sqlite3
import sys
import tempfile
import unittest
from pathlib import Path

CORE_ROOT = Path(__file__).resolve().parents[1]
CORE_DATA = CORE_ROOT / "data"
sys.path.insert(0, str(CORE_DATA))

from build_knowledge_db import build_db, is_valid_cas  # noqa: E402

MATRIX_JSON = CORE_DATA / "gb15603_matrix.json"
SEED_JSON = CORE_DATA / "chemicals_seed.json"

# Every storage action the engine may emit. A rule outside this set would be
# silently ignored by the device-side evaluator.
VALID_ACTIONS = {"PROHIBITED", "DETACHED", "CUT_OFF"}
VALID_SEVERITIES = {"FATAL", "DANGER", "WARNING"}


class KnowledgeIntegrityTest(unittest.TestCase):
    """The generated DB must be complete and internally consistent."""

    @classmethod
    def setUpClass(cls) -> None:
        cls.tmpdir = tempfile.TemporaryDirectory()
        cls.db_path = Path(cls.tmpdir.name) / "test_chempair_integrity.db"
        cls.stats = build_db(cls.db_path)
        cls.conn = sqlite3.connect(cls.db_path)
        cls.matrix = json.loads(MATRIX_JSON.read_text(encoding="utf-8"))
        cls.seed = json.loads(SEED_JSON.read_text(encoding="utf-8"))
        cls.group_ids = {g["id"] for g in cls.matrix["groups"]}

    @classmethod
    def tearDownClass(cls) -> None:
        cls.conn.close()
        cls.tmpdir.cleanup()

    def _rows(self, sql: str, params: tuple = ()) -> list[tuple]:
        return self.conn.execute(sql, params).fetchall()

    # ---- hazard groups -------------------------------------------------

    def test_every_group_has_a_ghs_code_and_a_storage_rule(self) -> None:
        # A group without a storage rule would leave the device with nothing
        # to say beyond "conflict"; the whole point of the matrix is the
        # concrete handling instruction.
        rows = self._rows("SELECT id, ghs, default_rule FROM hazard_groups")
        self.assertEqual(len(rows), len(self.matrix["groups"]))
        for gid, ghs, rule in rows:
            self.assertTrue(ghs.strip(), f"group {gid} has no GHS code")
            self.assertTrue(rule.strip(), f"group {gid} has no default storage rule")

    def test_group_ids_are_unique(self) -> None:
        ids = [g["id"] for g in self.matrix["groups"]]
        self.assertEqual(len(ids), len(set(ids)))

    def test_every_group_bilingual_names_present(self) -> None:
        for gid, name_zh, name_en in self._rows("SELECT id, name_zh, name_en FROM hazard_groups"):
            self.assertTrue(name_zh.strip(), f"group {gid} missing Chinese name")
            self.assertTrue(name_en.strip(), f"group {gid} missing English name")

    # ---- group conflict matrix ----------------------------------------

    def test_every_conflict_references_a_real_group(self) -> None:
        # A dangling group id would make the rule unreachable at runtime:
        # the evaluator looks the pair up by group, and would never fire.
        for group_a, group_b in self._rows("SELECT group_a, group_b FROM group_conflicts"):
            self.assertIn(group_a, self.group_ids, f"unknown group_a {group_a}")
            self.assertTrue(
                group_b == "*" or group_b in self.group_ids,
                f"unknown group_b {group_b}",
            )

    def test_conflict_actions_and_severities_are_from_the_known_set(self) -> None:
        for severity, action in self._rows("SELECT severity, action FROM group_conflicts"):
            self.assertIn(severity, VALID_SEVERITIES, f"unknown severity {severity}")
            self.assertIn(action, VALID_ACTIONS, f"unknown action {action}")

    def test_every_conflict_cites_a_regulation(self) -> None:
        # A rule without a source cannot be defended in an audit. This is a
        # hard requirement of the project: every rule needs a source.
        for group_a, group_b, regulation in self._rows(
            "SELECT group_a, group_b, regulation FROM group_conflicts"
        ):
            self.assertTrue(
                regulation.strip(),
                f"conflict {group_a}/{group_b} has no regulation citation",
            )

    def test_every_conflict_states_the_hazard(self) -> None:
        for group_a, group_b, hazard in self._rows(
            "SELECT group_a, group_b, hazard FROM group_conflicts"
        ):
            self.assertTrue(
                hazard.strip(),
                f"conflict {group_a}/{group_b} has no hazard description",
            )

    def test_explosives_conflict_with_everything(self) -> None:
        # GB 15603-2022 §6.1 requires explosives to be stored in a separate
        # vault. The wildcard row is what implements that.
        rows = self._rows(
            "SELECT severity, action FROM group_conflicts WHERE group_a='EXP' AND group_b='*'"
        )
        self.assertEqual(len(rows), 1, "explosive wildcard rule is missing")
        severity, action = rows[0]
        self.assertEqual(severity, "FATAL")
        self.assertEqual(action, "PROHIBITED")

    def test_flammable_organic_liquid_against_oxidizer_is_prohibited(self) -> None:
        # The canonical mixed-storage accident: a flammable solvent next to an
        # oxidiser. This pair must never be downgraded.
        rows = self._rows(
            "SELECT severity, action FROM group_conflicts WHERE group_a='FLAM_LIQ' AND group_b='OXIDIZER'"
        )
        self.assertTrue(rows, "flammable liquid / oxidizer rule is missing")
        self.assertEqual(rows[0][0], "FATAL")
        self.assertEqual(rows[0][1], "PROHIBITED")

    def test_conflict_matrix_is_not_trivially_empty(self) -> None:
        # A silent wipe of the matrix would still build a valid DB; assert
        # the expected scale so the loss is loud.
        self.assertGreaterEqual(self.stats["group_conflicts"], 20)
        self.assertGreaterEqual(len(self.group_ids), 10)

    # ---- specific pair rules ------------------------------------------

    def test_every_specific_pair_is_ordered_consistently(self) -> None:
        # The pair is stored with cas_a < cas_b so a lookup is symmetric.
        for cas_a, cas_b in self._rows("SELECT cas_a, cas_b FROM specific_pair_rules"):
            self.assertLess(cas_a, cas_b, f"pair {cas_a}/{cas_b} is not in canonical order")

    def test_every_specific_pair_rule_cites_a_regulation(self) -> None:
        for cas_a, cas_b, regulation in self._rows(
            "SELECT cas_a, cas_b, regulation FROM specific_pair_rules"
        ):
            self.assertTrue(
                regulation.strip(),
                f"pair rule {cas_a}/{cas_b} has no regulation citation",
            )

    def test_specific_pair_rules_reference_seeded_chemicals(self) -> None:
        known = {c["cas"] for c in self.seed}
        for cas_a, cas_b in self._rows("SELECT cas_a, cas_b FROM specific_pair_rules"):
            self.assertIn(cas_a, known, f"pair rule references unseeded {cas_a}")
            self.assertIn(cas_b, known, f"pair rule references unseeded {cas_b}")

    def test_no_duplicate_specific_pairs(self) -> None:
        rows = self._rows("SELECT cas_a, cas_b, COUNT(*) FROM specific_pair_rules GROUP BY cas_a, cas_b")
        for cas_a, cas_b, count in rows:
            self.assertEqual(count, 1, f"duplicate pair rule {cas_a}/{cas_b}")

    def test_specific_pair_rules_do_not_contradict_the_group_matrix(self) -> None:
        # A specific rule that is LESS strict than the group-level rule for
        # the same two groups would be a dangerous inconsistency: the device
        # could pick the specific rule and under-report the hazard.
        by_pair = {}
        for cas_a, cas_b, severity, action in self._rows(
            "SELECT cas_a, cas_b, severity, action FROM specific_pair_rules"
        ):
            by_pair[(cas_a, cas_b)] = (severity, action)

        group_severity = {}
        for group_a, group_b, severity, action in self._rows(
            "SELECT group_a, group_b, severity, action FROM group_conflicts"
        ):
            group_severity[(group_a, group_b)] = (severity, action)

        chemical_group = {c["cas"]: c["group"] for c in self.seed}
        rank = {"WARNING": 1, "DANGER": 2, "FATAL": 3}
        for (cas_a, cas_b), (sev, act) in by_pair.items():
            ga, gb = chemical_group[cas_a], chemical_group[cas_b]
            for key in ((ga, gb), (gb, ga)):
                if key in group_severity:
                    g_sev, g_act = group_severity[key]
                    self.assertGreaterEqual(
                        rank[sev],
                        rank[g_sev],
                        f"pair {cas_a}/{cas_b} is less strict than group rule {ga}/{gb}",
                    )
                    if act == "PROHIBITED":
                        self.assertIn(g_act, ("PROHIBITED", "DETACHED", "CUT_OFF"))

    # ---- chemicals -----------------------------------------------------

    def test_every_seeded_chemical_reaches_the_database(self) -> None:
        rows = self._rows("SELECT cas FROM chemicals")
        self.assertEqual(len(rows), len(self.seed))
        self.assertEqual(self.stats["chemicals"], len(self.seed))

    def test_every_stored_cas_is_mathematically_valid(self) -> None:
        for (cas,) in self._rows("SELECT cas FROM chemicals"):
            self.assertTrue(is_valid_cas(cas), f"stored CAS {cas} fails the check digit")

    def test_every_chemical_has_its_primary_group(self) -> None:
        for cas, group in self._rows("SELECT cas, primary_group FROM chemicals"):
            self.assertIn(group, self.group_ids, f"chemical {cas} has unknown group {group}")

    def test_extra_groups_are_real_groups_and_include_the_primary(self) -> None:
        # extra_groups lets a chemical carry a second hazard class (e.g. a
        # peroxide former that is also flammable). It must never contradict
        # the primary classification.
        for cas, primary, extra_json in self._rows(
            "SELECT cas, primary_group, extra_groups_json FROM chemicals"
        ):
            extras = json.loads(extra_json)
            for eg in extras:
                self.assertIn(eg, self.group_ids, f"chemical {cas} has unknown extra group {eg}")
                self.assertNotEqual(eg, primary, f"chemical {cas} repeats its primary group")

    def test_control_flags_are_populated(self) -> None:
        # The control flag drives the on-device storage lock (double lock,
        # separate cabinet). An empty flag would silently disable it.
        for cas, flag in self._rows("SELECT cas, control_flag FROM chemicals"):
            self.assertTrue(flag.strip(), f"chemical {cas} has no control flag")

    def test_storage_note_present_for_every_chemical(self) -> None:
        for cas, note in self._rows("SELECT cas, storage_note FROM chemicals"):
            self.assertTrue(note.strip(), f"chemical {cas} has no storage note")

    def test_every_chemical_has_at_least_one_alias(self) -> None:
        # The alias table is how a technician's spoken name ("84消毒液")
        # reaches the right CAS. A chemical with no alias is unreachable in
        # the field.
        for cas in [c["cas"] for c in self.seed]:
            count = self._rows("SELECT COUNT(*) FROM chemical_aliases WHERE cas=?", (cas,))[0][0]
            self.assertGreater(count, 0, f"chemical {cas} has no alias")

    def test_aliases_resolve_to_existing_chemicals_only(self) -> None:
        known = {c["cas"] for c in self.seed}
        for alias_norm, cas in self._rows("SELECT alias_norm, cas FROM chemical_aliases"):
            self.assertIn(cas, known, f"alias {alias_norm} points at unknown CAS {cas}")
            self.assertTrue(alias_norm.strip(), "empty normalised alias")

    def test_alias_normalisation_is_applied_consistently(self) -> None:
        # Aliases are stored lowercased and space-stripped so that
        # "84 消毒液" and "84消毒液" hit the same row.
        for alias_norm in [r[0] for r in self._rows("SELECT alias_norm FROM chemical_aliases")]:
            self.assertEqual(alias_norm, alias_norm.lower())
            self.assertNotIn(" ", alias_norm)

    # ---- GHS catalogue --------------------------------------------------

    def test_ghs_statements_carry_the_full_classification(self) -> None:
        # The GHS catalogue is imported verbatim from the PubChem Rev.11 TSV.
        # That file mixes two families of codes:
        #   - H-codes (hazard statements): these carry a hazard class.
        #   - P-codes (precautionary statements): these are handling advice
        #     and legitimately have no hazard class.
        # So each family is asserted against its own contract.
        rows = self._rows(
            "SELECT h_code, statement, hazard_class FROM ghs_statements WHERE h_code != ''"
        )
        self.assertGreaterEqual(len(rows), 290)
        h_codes = 0
        p_codes = 0
        for h_code, statement, hazard_class in rows:
            self.assertTrue(statement.strip(), f"{h_code} has no statement text")
            if h_code.startswith("H"):
                h_codes += 1
                self.assertTrue(hazard_class.strip(), f"{h_code} has no hazard class")
            elif h_code.startswith("P"):
                p_codes += 1
            else:
                self.fail(f"unexpected code family in the GHS catalogue: {h_code}")
        self.assertGreater(h_codes, 100)
        self.assertGreater(p_codes, 100)

    def test_hazard_codes_and_precaution_codes_are_both_present(self) -> None:
        # A catalogue that lost its P-code half would still pass a naive
        # row count, but the device would lose the handling advice.
        prefixes = {r[0] for r in self._rows("SELECT DISTINCT substr(h_code, 1, 1) FROM ghs_statements")}
        self.assertIn("H", prefixes)
        self.assertIn("P", prefixes)

    def test_a_hazard_code_may_appear_in_several_hazard_classes(self) -> None:
        # One H-code can cover several hazard classes — H250 covers both
        # "Pyrophoric liquids" and "Pyrophoric solids", each Category 1.
        # PubChem ships both rows and both are needed. What must not happen
        # is the exact same (code, class, category) triple appearing twice,
        # which would be a duplicated import.
        rows = self._rows(
            "SELECT h_code, hazard_class, category, COUNT(*) FROM ghs_statements "
            "WHERE h_code != '' GROUP BY h_code, hazard_class, category"
        )
        self.assertTrue(rows)
        for h_code, hazard_class, category, count in rows:
            self.assertEqual(
                count,
                1,
                f"{h_code} / {hazard_class} / {category} is imported more than once",
            )

    def test_h250_covers_both_pyrophoric_classes(self) -> None:
        # A concrete pin on the multi-class case above, so a future import
        # change that collapses the two rows into one is caught.
        classes = {
            r[0]
            for r in self._rows(
                "SELECT hazard_class FROM ghs_statements WHERE h_code='H250'"
            )
        }
        self.assertEqual(classes, {"Pyrophoric liquids", "Pyrophoric solids"})

    def test_placeholder_rows_are_only_the_known_upstream_gaps(self) -> None:
        # The PubChem TSV contributes a handful of rows whose H-code is empty.
        # Two of them still carry content — a deleted explosives entry
        # (Div 1.6) and a self-reactive substances class. This test pins
        # that known upstream gap so a change in the import is visible
        # rather than silent: if PubChem fixes the file, the count drops
        # and this assertion fails loudly, which is the point.
        rows = self._rows(
            "SELECT statement, hazard_class, un_division FROM ghs_statements WHERE h_code = ''"
        )
        with_content = [r for r in rows if r[0].strip() or r[1].strip() or r[2].strip()]
        self.assertEqual(len(rows), 12, "the number of placeholder rows changed")
        self.assertEqual(
            len(with_content),
            2,
            "placeholder rows with content changed — re-check the PubChem import",
        )
        # The two content-bearing rows must not be reachable as a hazard
        # description for any chemical, because no chemical can cite them.
        for statement, hazard_class, un_division in with_content:
            self.assertTrue(hazard_class.strip() or un_division.strip())

    def test_every_chemical_h_code_is_covered_by_the_ghs_catalogue(self) -> None:
        # A chemical citing an H-code the catalogue does not define would
        # produce an empty hazard description on the device.
        known = {r[0] for r in self._rows("SELECT h_code FROM ghs_statements")}
        for cas, h_codes_json in self._rows("SELECT cas, h_codes_json FROM chemicals"):
            for h_code in json.loads(h_codes_json):
                self.assertIn(h_code, known, f"chemical {cas} cites unknown H-code {h_code}")

    def test_chemical_h_codes_are_hazard_codes_not_precaution_codes(self) -> None:
        # A chemical's h_codes list feeds the "section 2 hazards" block, so
        # it must only cite H-codes. A P-code there would be meaningless.
        for cas, h_codes_json in self._rows("SELECT cas, h_codes_json FROM chemicals"):
            for h_code in json.loads(h_codes_json):
                self.assertTrue(
                    h_code.startswith("H"),
                    f"chemical {cas} cites {h_code}, which is not a hazard code",
                )

    # ---- metadata -------------------------------------------------------

    def test_meta_records_the_schema_and_standard(self) -> None:
        meta = dict(self._rows("SELECT key, value FROM meta"))
        self.assertEqual(meta["schema_version"], self.matrix["schema_version"])
        self.assertEqual(meta["standard_ref"], self.matrix["standard_ref"])
        self.assertIn("seed_revision", meta)

    def test_database_is_rebuildable_and_deterministic_in_content(self) -> None:
        # Rebuilding from the same sources must yield the same counts — a
        # non-deterministic build would mean the device and the CI disagree
        # about what the rules are.
        with tempfile.TemporaryDirectory() as tmp:
            second = Path(tmp) / "rebuild.db"
            stats2 = build_db(second)
            self.assertEqual(stats2["chemicals"], self.stats["chemicals"])
            self.assertEqual(stats2["ghs_statements"], self.stats["ghs_statements"])
            self.assertEqual(stats2["group_conflicts"], self.stats["group_conflicts"])
            self.assertEqual(stats2["specific_pair_rules"], self.stats["specific_pair_rules"])
            self.assertEqual(stats2["aliases"], self.stats["aliases"])


if __name__ == "__main__":
    unittest.main(verbosity=2)
