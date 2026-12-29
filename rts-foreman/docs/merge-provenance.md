# Merge provenance — gtnhrts kernel merged into rtsforeman (2026-12-24)

This repository now contains the former **gtnhrts** kernel (all work up to 2026-12-24) merged into
**rtsforeman** as `com.rtsforeman.legacy.*`, plus rtsforeman's own code in `com.rtsforeman.*`.
One jar, one `@Mod` (`com.rtsforeman.RtsForeman`, modid `rtsforeman`).

## Source snapshots

| Side | Source | Commit / state |
| --- | --- | --- |
| Kernel | `.work/gtnhrts-src` (github `2941037313/gtnhrts`) | local commit **`3a9d404`** = all 12-23/12-24 work incl. `craftGoal` / W6 / RtsForemanBridge compat |
| Shell (rtsforeman) | this repo, pre-merge | **`5f77897`** (M1: standalone camera/ledger/telemetry, gtnhrts dependency removed) |
| Merge commit | this repo, branch `merge-gtnhrts-kernel` | see `git log` |

## What was copied (verbatim, then package-renamed by script)

- `gtnhrts src/main/java/com/gtnhrts/**` → `src/main/java/com/rtsforeman/legacy/**` (1462 java files)
- `gtnhrts src/uiCore/java/com/gtnhrts/**` → `src/uiCore/java/com/rtsforeman/legacy/**` (106)
- `gtnhrts src/uiKit/java/com/gtnhrts/**` → `src/uiKit/java/com/rtsforeman/legacy/**` (108)
- `gtnhrts src/main/resources/**` → `src/main/resources/**` (assets/gtnhrts, assets/rtsbuilding,
  `workflow-defaults.json`, mixin jsons, pack.mcmeta, logo.png, META-INF licenses; **not** gtnhrts's
  `mcmod.info`)
- `gtnhrts libs/sqlite-jdbc-3.46.1.3.jar` → `libs/` (bundled into the jar, 14 MB)
- `gtnhrts dependencies.gradle` + `repositories.gradle` → this repo's files (plus the MUI2 2.3.99 line
  kept for rtsforeman's own UI host)
- `gtnhrts build.gradle.kts` custom bits → `build.gradle.kts` (sourceSets uiCore/uiKit + excludes,
  `-Xmaxerrs 500`, manifest `MixinConfigs`, sqlite-jdbc bundling, sourcesJar duplicatesStrategy)

**Not copied:** `src/test/**`, `src/minecraftTest/java/**` (tests/harness; stay in `.work/gtnhrts-src`),
`docs/`, `autobuild-web/` (web console stays outside the jar, still pointed at 3010/25575),
`package.ps1`, `VERSION`, `AGENTS.md`, `tmp-*`.

## Package rename (regex + script)

`Node` script over the copied java trees + the three copied mixin json files:

- `com.gtnhrts` → `com.rtsforeman.legacy` (13k+ occurrences: package decls, imports, strings, `Class.forName`, mixin `"package"`)
- `com/gtnhrts` → `com/rtsforeman/legacy` (mixin method descriptors, if any)
- directories `com/gtnhrts` → `com/rtsforeman/legacy` (main, uiCore, uiKit)

`gtnhrts` **strings that are not the java package** (modid-ish keys, lang keys `gtnhrts.*`, config dir
`config/gtnhrts`, json fields, `autobuild_*` tool names, css classes, …) were **not** renamed — they keep
working against the existing `config/gtnhrts/` data and the web console.

## Intentional file-level deviations (the complete whitelist)

Parity check: **1675 / 1676 copied java files are byte-identical to gtnhrts 3a9d404 after applying the
same rename**; the only differing file is `GtnhRtsMod.java`. Other edits are outside the copied trees.

| File | Change | Why |
| --- | --- | --- |
| `com/rtsforeman/legacy/GtnhRtsMod.java` | removed the `@Mod(...)` class annotation (kept methods, fields, `@Mod.Instance`/`@SidedProxy` annotations inert) | only one `@Mod` may exist: `RtsForeman` (modid `rtsforeman`) is the single entry |
| `com/rtsforeman/RtsForeman.java` | `preInit` now also instantiates `GtnhRtsMod`, assigns its `INSTANCE` + `proxy` (`ClientProxy` on client, `CommonProxy` on server) and calls legacy `preInit`; added `init`/`postInit` handlers forwarding to legacy | FML no longer drives the legacy entry; it must be wired manually |
| `com/rtsforeman/legacy/Tags.java` | **new** hand-written stand-in (`VERSION = "0.0.3"`) | the build generates `com.rtsforeman.Tags`; renamed legacy code references `com.rtsforeman.legacy.Tags`. Keep in sync with `VERSION` |
| `build.gradle.kts` | merged kernel build bits (see above) | compile uiCore/uiKit, bundle sqlite, load legacy mixin configs |
| `dependencies.gradle` | = gtnhrts's list + `compileOnly ModularUI2:2.3.99-1.7.10` | kernel deps; MUI2 2.3.99 because rtsforeman's own `ui/host/SingleWindowHost` was compiled against it (2.3.94 in kernel list lacks the NEA/lwjgl3ify classes) |
| `repositories.gradle` | = gtnhrts's | same artifact repos |
| `src/main/resources/mixins.gtnhrts.json`, `mixins.gtnhrts_late.json`, `mixins.rtsbuilding_gtnh_early.json` | `package` → `com.rtsforeman.legacy...`; `refmap` → `mixins.rtsforeman.refmap.json` | the rtsforeman Gradle build emits one refmap name; verified it contains legacy mixin entries |
| `src/main/resources/mixins.rtsforeman.json` | unchanged (still 5 own camera/input mixins) | — |
| `README.md`, `docs/merge-provenance.md`, `libs/README.md` | docs | state description |

Manifest after merge: `MixinConfigs: mixins.rtsforeman.json,mixins.gtnhrts.json,mixins.rtsbuilding_gtnh_early.json`.
Jar (2026-12-24 23:49:50): 24,503,923 B, sha256
`C32F00AC5994B3056BA2A41ADCF825C7B109E62309DFBFA3EC939ADF6624E7E0`, 3769 classes
(3572 legacy + 197 rtsforeman), 224 asset entries, sqlite `org/sqlite/**` 192 entries bundled.

## Behaviour deltas introduced by the merge (all deliberate / accepted)

1. **modid is now `rtsforeman`** (was `gtnhrts`). FML mod list shows `RTS Foreman 0.0.3`.
   Legacy code that looks up its own mod container by the old id (`Loader.instance().getIndexedModList().get("gtnhrts")`
   in help/knowledge/onboarding text) gets `null` → version text shows `unknown`; no crash (null handled).
2. **Legacy `@SubscribeEvent` discovery** goes through `ClientEventRegistrar.discover(event.getAsmData(), event.getSourceFile())`
   where `event` is now the event passed from `RtsForeman.preInit` → source = rtsforeman jar → the
   `com.rtsforeman.legacy.*` listener classes in the same jar are discovered (same mechanism as before).
3. **Two cameras**: legacy gtnhrts topdown (`G`) camera + rtsforeman cursor view (`/rtsforeman view`).
   Both kept; rtsforeman view is off by default. Input interaction needs in-game verification.
4. **Two station concepts**: legacy `StationRegistry` (auto-scan as in gtnhrts) and rtsforeman
   `ForemanStations` ledger (own JSON). Initial version: independent, no injection either way.
   (The M1 `MixinStationRegistry`/`StationRegistryAccess` interception was NOT restored.)
5. **Telemetry**: 25576 (rtsforeman) = own snapshot only (no gtnhrts fields, as in M1);
   gtnhrts's 25575 API (`autobuild_*` tools) is back via legacy `ClientProxy`, so 8787 web console works again.
6. **`RtsForemanBridge`** (legacy gtnhrts → rtsforeman ledger bind/use-time) resolves again (same jar).
7. **No tests copied** → `gradlew build -x test`; test sources remain in `.work/gtnhrts-src`.

## Known-quirky logic that was preserved on purpose (NOT fixed during merge)

These are 12-24 known limitations/bugs; they were carried over verbatim (see `.work/briefs/2026-12-24-*.md`):

- `WorkflowRuntime` W6: `progressTotal = max(1, take)` — "take" is the requested bucket count, not guaranteed
  delivered; REFUEL/CLEAR_ASH same shape; water-level-reached no-op unchanged.
- `craftGoal` semantics: root N = craft N new; retry after mid-run failure crafts N again (no delta deduction);
  `countStock` only `equals` (ore-dict/wildcard targets); target being furnace fuel can be burned.
- `fluidConflict` residual old fluid in a single-block input tank still defers (MachineProcessAction).
- `AutoInputGuard` still drains physical mouse in auto container GUIs.
- `MachineDispatch.externallyBusy` reads client world.
- Dead code: `ActiveMachineRun.shouldVisitForSolidOutputSlot`, `singleblockOutputCountTruth`.
- (fuller list in gtnhrts `docs/2026-12-24-session-handover.md` / briefs)

## Reproduce

- Sources: gtnhrts `.work/gtnhrts-src` @3a9d404; script: rename `com.gtnhrts`→`com.rtsforeman.legacy`
  and `com/gtnhrts`→`com/rtsforeman/legacy`; move dirs; copy per above; only `GtnhRtsMod.java` differs.
- Build: `gradlew build -x test` (JDK17 toolchain / JDK25 gradle daemon as configured).
- Rollback: this repo `git reset --hard 5f77897` (pre-merge M1) + restore the M1 jar backup
  (`.work/backup/2026-12-24-merge-gtnhrts-before/rtsforeman-0.0.3.m1.mods.before.jar`, 144,225 B).
  The gtnhrts repo at `3a9d404` is untouched.
