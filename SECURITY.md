# Security Policy

ChemPair Agent makes safety decisions about **hazardous chemical storage**. It
is a compliance-audit tool, not a certified safety system, and it is designed
to run **entirely offline** — on devices and in facilities where the network
must not be trusted.

## Supported versions

| Version | Supported |
|---|---|
| `main` (latest release) | ✅ |
| Older commits | ❌ |

## Reporting a vulnerability

Please open a **private security advisory** on GitHub (Security → Report a
vulnerability) rather than a public issue. Please do not include real chemical
inventory, facility layouts or proprietary formulations in a public issue.

For a **model failure that could produce a false PASS** — a container pair that
should have been flagged as incompatible but was cleared — include the image,
the model checkpoint and the exact verdict. Those cases are added to the
adversarial evaluation set and documented.

You can expect an acknowledgement within 72 hours and an assessment within 7
days.

## Scope and threat model

The app reads container labels on camera and turns them into a structured
inventory, then applies a deterministic compatibility graph. The highest-value
bugs are the ones that make it **clear something that should have been blocked**.

In scope:

- **A false PASS in the compatibility engine** — a pair that conflicts under
  `GB 15603-2022` but is cleared by the rule graph. This includes an edge case
  introduced by alias resolution, a unit-conversion mistake, or a missing
  storage-group mapping.
- **A false PASS in the CAS checksum validator** — accepting an invalid CAS
  number, or rejecting a valid one in a way that silently drops a container.
- **Bypassing the fail-closed boundary.** If unreadable input, a rejected
  optical-quality frame or a failed checksum can still produce a release, that
  is a critical finding.
- **SDS Section 10 compilation emitting a wrong incompatibility statement**, or
  omitting a statement that is present in the source SDS.
- **Evidence tampering** — the SHA-256 seal not covering what it claims to
  cover, or a seal being re-issuable without a new inspection.
- **Local data exposure**: captured photos, chemical inventories or audit
  records leaking outside the device (no network calls should exist in the
  inspection path).

Out of scope:

- Findings that require modifying the device or the APK.
- Model quality complaints that do not change a verdict. Use the adversarial
  evaluation route above instead.
- Physical facility safety, ventilation, or fire-code compliance — this tool
  does not assess those.

## Deployment guidance

- **The app must run offline.** If you enable any network capability in the
  inspection path, that is a security regression, not a feature: patent
  formulas and site inventories must not leave the device.
- The audit output and the captured images are stored in the app's private
  storage. Treat that storage as confidential operational data and restrict
  access to it.
- The offline knowledge DB (`chempair_rules.db`) is generated from
  `core/data/build_knowledge_db.py`. If you rebuild it, verify that the source
  data is unchanged — an altered rule set changes safety outcomes.

## Scope disclaimer

ChemPair Agent is an **audit and blocking aid** for store managers and lab
staff. It is not a substitute for a qualified chemical safety officer, and a
cleared result is not a compliance certificate.
