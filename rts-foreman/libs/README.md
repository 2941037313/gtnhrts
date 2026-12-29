# libs

Reference-only jars from the time rtsforeman was a companion of gtnhrts. **They are no longer on the
compile classpath** (2026-12-24 M1: gtnhrts dependency removed).

- `gtnhrts-0.1.14.jar` — the old release jar the repo originally compiled against
  (https://github.com/2941037313/gtnhrts/releases/tag/v0.1.14), tracked in git for history.
  SHA-256: `9B6487D761D929C9A81266652D110752DD535BD393E6C04A593A917C2742A205`, 9,121,964 bytes. LGPL-3.0.
- `gtnhrts-0.1.8.29.jar` — the local dev build used as compileOnly during P0–P1a (2026-12-24),
  SHA-256 `DE62E9EA3B2F2673115FC7FA46C98B03E9A29814ED104CC10632AF031D8FBE75`, 24,238,769 bytes.
  Not tracked in git (23 MB); moved out to `.work/backup/2026-12-24-remove-gtnhrts-before/removed-libs/`.

Current compile-only deps live in `dependencies.gradle`: GT5U 5.09.54.265 dev + AE2 rv3-beta-1095-GTNH dev
+ ModularUI2 2.3.99 (all shipped by GTNH at runtime, none bundled).

History of the migration: `.work/briefs/2026-12-24-remove-gtnhrts-m1-report.md` (and the plan docs in
the same folder). rtsforeman no longer modifies or references gtnhrts.
