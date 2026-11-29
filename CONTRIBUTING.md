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
