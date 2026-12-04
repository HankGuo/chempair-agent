# Contributing to ChemPair Agent

Thank you for helping improve offline hazardous-chemical safety tooling built on OpenBMB MiniCPM!

## Development Workflow

1. Run `./scripts/setup_thirdparty.sh` to fetch pinned `OpenBMB/MiniCPM-V-Apps` and `llama.cpp-omni` sources.
2. Add or modify chemical compatibility matrices in `core/data/chemicals_seed.json` and `core/data/gb15603_matrix.json`, then run `python3 core/data/build_knowledge_db.py` to compile and check ACS CAS Mod-10 checksums.
3. Run all verification tiers before opening a pull request:
   ```bash
   ./scripts/run_all_tests.sh
   ```
4. For Android native JNI (`android/app/src/main/cpp/`) changes, validate with `CHEMPAIR_PUSH_REAL_MODELS=1 python3 scripts/android_emulator_e2e.py` on an ARM64 emulator or physical Android device (e.g., Nokia X6 6 GB or other ARM64 Android phones).

## Continuous integration

CI runs on every push and pull request:

| Job | What it does |
|---|---|
| `Rule engine (Python)` | Rebuilds the offline knowledge DB and runs `core/eval/test_rules_unit.py` — CAS check-digit validation, the GB 15603-2022 compatibility graph, multilingual alias resolution, and the GHS seed catalogue. |
| `Android unit tests` | Runs the Gradle JVM unit tests (optical quality gate, CAS validator, evidence ledger, compatibility agent integration) and uploads the reports as an artifact. |

The Python job needs nothing beyond the standard library, so it runs on any
runner and on an air-gapped machine.

## Design rules

- **Perception is neural, the verdict is deterministic.** The vision model
  extracts a container inventory; the rule engine decides whether a pair
  conflicts. Do not move a verdict into a prompt.
- **Fail closed.** A blurry label, a failed CAS checksum or a rejected optical
  gate must trigger a refusal and a re-capture request — never a guess.
- **The knowledge DB is generated.** Edit `core/data/build_knowledge_db.py` and
  its source data, then rebuild; `chempair_rules.db` is a build artifact.
- **Every rule needs a source** (`GB 15603-2022`, a GHS statement, a verified
  CAS pair). A rule without a source will not be accepted.
- **Do not weaken the fail-closed boundary** to make a test pass.
- New rules need a unit test in `core/eval/test_rules_unit.py`; new CAS
  validators need the checksum property test.

## Commit messages

Use conventional prefixes, e.g. `feat:`, `fix:`, `docs:`, `test:`, `refactor:`.
One logical change per commit.

## Reporting security issues

Please open a private security advisory rather than a public issue — see
[SECURITY.md](./SECURITY.md).

## License

Apache-2.0 — see [LICENSE](./LICENSE). This project is a derivative work of
OpenBMB/MiniCPM-V-Apps and tc-mb/llama.cpp-omni; keep `NOTICE` accurate when
you add or move upstream material.
