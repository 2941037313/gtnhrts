package com.gtnhrts.rts.architect.build.diag;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Severity;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.architect.build.place.PlacementOutcome;
import com.gtnhrts.rts.architect.build.place.PlacementReceipt;
import java.util.*;

/**
 * Read-only diagnosis from plan, projection and fresh world observations. Never writes the world,
 * plan, task, inventory or ledger; never calls a placement/demolition/repair executor.
 */
public final class BuildDiagnostics {
    private static final Set<String> ORIENTATION_KEYS = Set.of("orientation", "facing");
    private final BuildWorldProbe probe;
    private final BuildAcceptanceVerifier acceptance;
    public BuildDiagnostics(BuildWorldProbe probe, FormationVerifier formation, BuildWorldView world) {
        this.probe = Objects.requireNonNull(probe, "probe");
        this.acceptance = new BuildAcceptanceVerifier(formation, world);
    }
    public BuildDiagnosticSnapshot diagnose(String sourceOrderId, BuildPlan plan, BuildSite site,
            ProjectionState projection, String activePlanHash, long currentRevision, long tick,
            Collection<PlacementReceipt> receipts, Set<GridPos> blockedNow, Set<GridPos> failedNow,
            List<StructureSpec> structures, List<BuildFinding> observed) {
        return diagnoseWithConfirmations(sourceOrderId, plan, site, projection, activePlanHash, currentRevision,
                tick, receipts, List.of(), blockedNow, failedNow, structures, observed);
    }
    public BuildDiagnosticSnapshot diagnoseWithConfirmations(String sourceOrderId, BuildPlan plan, BuildSite site,
            ProjectionState projection, String activePlanHash, long currentRevision, long tick,
            Collection<PlacementReceipt> receipts, Collection<BuildProgressTracker.Confirmation> confirmations,
            Set<GridPos> blockedNow, Set<GridPos> failedNow, List<StructureSpec> structures,
            List<BuildFinding> observed) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(site, "site");
        Objects.requireNonNull(projection, "projection");
        Objects.requireNonNull(receipts, "receipts");
        Objects.requireNonNull(confirmations, "confirmations");
        Objects.requireNonNull(blockedNow, "blockedNow");
        Objects.requireNonNull(failedNow, "failedNow");
        Objects.requireNonNull(structures, "structures");
        if (currentRevision < 0 || tick < 0) throw new IllegalArgumentException("negative revision or tick");
        if (sourceOrderId == null || sourceOrderId.isBlank()) sourceOrderId = plan.planId();
        BuildEvidence projectionEvidence = new BuildEvidence("projection", "plan:" + plan.planHash(),
                "read", currentRevision, tick);
        boolean stale = projection.stale() || !plan.planId().equals(projection.planId())
                || activePlanHash == null || !plan.planHash().equals(activePlanHash)
                || currentRevision != plan.worldRevision() || site.worldRevision() != plan.worldRevision()
                || site.dimension() != plan.dimension();
        List<BuildFinding> found = new ArrayList<>();
        if (observed != null) for (BuildFinding f : observed) if (f != null) found.add(f);
        Set<GridPos> matchedRead = new LinkedHashSet<>();
        LinkedHashMap<GridPos, PlacementCell> cells = new LinkedHashMap<>();
        for (BuildStep step : plan.steps()) for (PlacementCell cell : step.cells()) cells.putIfAbsent(cell.target(), cell);
        BuildProgress progress;
        if (stale) {
            if (site.dimension() != plan.dimension()) {
                found.add(BuildFinding.of("RTS-BLD-015", -1, Optional.empty(), "dim:" + plan.dimension(),
                        "dim:" + site.dimension(), "dimension-mismatch", projectionEvidence));
            }
            found.add(BuildFinding.of("RTS-BLD-035", -1, Optional.empty(), "current-plan-and-revision", "stale",
                    "plan-hash-revision-or-projection-stale", projectionEvidence));
            int total = cells.size();
            progress = new BuildProgress(plan.planId(), plan.planHash(), plan.steps().size(), total, 0, 0, total,
                    0, 0, true, currentRevision, tick);
        } else {
            for (Map.Entry<GridPos, PlacementCell> entry : cells.entrySet()) {
                cellScope:
                {
                    GridPos pos = entry.getKey();
                    PlacementCell cell = entry.getValue();
                    ProjectionStatus projected = projection.cells().get(pos);
                    if (projected == ProjectionStatus.BLOCKED) {
                        found.add(BuildFinding.of("RTS-BLD-032", stepOf(plan, pos), Optional.of(pos), expected(cell),
                                "blocked", "projection-cell-blocked", projectionEvidence));
                    } else if (projected == ProjectionStatus.OUT_OF_RANGE) {
                        found.add(BuildFinding.of("RTS-BLD-016", stepOf(plan, pos), Optional.of(pos), expected(cell),
                                "OUT_OF_RANGE", "projection-cell-out-of-range", projectionEvidence));
                    }
                    BuildWorldProbe.Observation obs = probe.probe(pos);
                    if (obs == null || obs.state() == BuildWorldProbe.ReadState.UNLOADED) {
                        found.add(BuildFinding.of("RTS-BLD-016", stepOf(plan, pos), Optional.of(pos), expected(cell),
                                "UNLOADED", "chunk-unloaded-not-air", projectionEvidence));
                        break cellScope;
                    }
                    if (obs.state() == BuildWorldProbe.ReadState.UNSUPPORTED || obs.identity().isEmpty()) {
                        found.add(BuildFinding.of("RTS-BLD-014", stepOf(plan, pos), Optional.of(pos), expected(cell),
                                "UNSUPPORTED", "world-identity-unreadable", projectionEvidence));
                        break cellScope;
                    }
                    BlockIdentity actual = obs.identity().get();
                    boolean expectedAir = isAir(cell.expectedBlockId());
                    boolean actualAir = isAir(actual.blockId());
                    boolean identityOk = cell.expectedBlockId().equals(actual.blockId())
                            && cell.expectedMeta() == actual.meta();
                    String expectedMachine = cell.expectedConfig().get("machineId");
                    if (expectedMachine != null && !expectedMachine.equals(actual.machineId())) identityOk = false;
                    if (!identityOk) {
                        if (!expectedAir && actualAir) {
                            found.add(BuildFinding.of("RTS-BLD-012", stepOf(plan, pos), Optional.of(pos),
                                    expected(cell), actual(actual), "block-missing", projectionEvidence));
                        } else {
                            found.add(BuildFinding.of("RTS-BLD-019", stepOf(plan, pos), Optional.of(pos),
                                    expected(cell), actual(actual), "identity-or-machine-mismatch",
                                    projectionEvidence));
                        }
                        break cellScope;
                    }
                    Optional<String> expectedOrientation = Optional.empty();
                    for (String key : ORIENTATION_KEYS) if (cell.expectedConfig().containsKey(key)) {
                        expectedOrientation = Optional.of(cell.expectedConfig().get(key));
                        break;
                    }
                    if (expectedOrientation.isPresent()) {
                        String actualOrientation = obs.orientation().orElse(obs.config().get("orientation"));
                        if (actualOrientation == null) {
                            found.add(BuildFinding.of("RTS-BLD-014", stepOf(plan, pos), Optional.of(pos),
                                    "orientation:" + safe(expectedOrientation.get()), "orientation:unknown",
                                    "orientation-unreadable", projectionEvidence));
                            break cellScope;
                        }
                        if (!expectedOrientation.get().equals(actualOrientation)) {
                            found.add(BuildFinding.of("RTS-BLD-013", stepOf(plan, pos), Optional.of(pos),
                                    "orientation:" + safe(expectedOrientation.get()), "orientation:" + safe(actualOrientation),
                                    "orientation-mismatch", projectionEvidence));
                            break cellScope;
                        }
                    }
                    for (Map.Entry<String, String> cfg : new TreeMap<>(cell.expectedConfig()).entrySet()) {
                        if (ORIENTATION_KEYS.contains(cfg.getKey()) || "machineId".equals(cfg.getKey())) continue;
                        String actualValue = obs.config().get(cfg.getKey());
                        if (actualValue == null) {
                            found.add(BuildFinding.of("RTS-BLD-014", stepOf(plan, pos), Optional.of(pos),
                                    "config:" + safe(cfg.getKey()), "config:unknown", "config-unreadable",
                                    projectionEvidence));
                            break cellScope;
                        }
                        if (!cfg.getValue().equals(actualValue)) {
                            found.add(BuildFinding.of("RTS-BLD-019", stepOf(plan, pos), Optional.of(pos),
                                    "config:" + safe(cfg.getKey()), "config-differs", "configured-state-mismatch",
                                    projectionEvidence));
                            break cellScope;
                        }
                    }
                    if (projected != ProjectionStatus.BLOCKED && projected != ProjectionStatus.OUT_OF_RANGE) {
                        matchedRead.add(pos);
                    }
                }
            }
            List<Map.Entry<ItemKey, Integer>> missing = new ArrayList<>(projection.missing().entrySet());
            missing.sort(Comparator.comparing(e -> e.getKey().canonical()));
            for (Map.Entry<ItemKey, Integer> e : missing) if (e.getValue() != null && e.getValue() > 0) {
                found.add(BuildFinding.of("RTS-BLD-033", -1, Optional.empty(), safe(e.getKey().canonical()),
                        "missing", "shortfall:" + e.getValue(), projectionEvidence));
            }
            List<BuildProgressTracker.Confirmation> allConfirmations = new ArrayList<>();
            Set<GridPos> blocked = new LinkedHashSet<>();
            for (GridPos p : blockedNow) if (p != null) blocked.add(p);
            blocked.addAll(projection.blocked());
            Set<GridPos> failed = new LinkedHashSet<>();
            for (GridPos p : failedNow) if (p != null) failed.add(p);
            for (PlacementReceipt r : receipts) {
                if (r == null) continue;
                boolean positive = r.outcome() == PlacementOutcome.APPLIED || r.outcome() == PlacementOutcome.ALREADY_MATCHED
                        || r.outcome() == PlacementOutcome.KEPT;
                if (r.outcome() == PlacementOutcome.FAILED) failed.add(r.target());
                if (r.outcome() == PlacementOutcome.BLOCKED) blocked.add(r.target());
                if (positive && plan.planId().equals(r.planId()) && plan.planHash().equals(r.planHash())) {
                    allConfirmations.add(new BuildProgressTracker.Confirmation(
                            BuildProgressTracker.ConfirmationSource.PLACEMENT,
                            "placement:" + r.stepIndex() + ":attempt:" + r.attempt(), r.target(), r.stepIndex(),
                            true, matchedRead.contains(r.target()), r.observedRevision()));
                }
            }
            for (BuildProgressTracker.Confirmation c : confirmations) {
                if (c == null) continue;
                allConfirmations.add(new BuildProgressTracker.Confirmation(c.source(), c.receiptId(), c.target(),
                        c.stepIndex(), c.confirmed(), c.readbackMatched() && matchedRead.contains(c.target()),
                        c.revision()));
            }
            for (BuildFinding f : found) if (f.worldPos().isPresent()) {
                if (f.code().equals("RTS-BLD-032") || f.code().equals("RTS-BLD-021")) blocked.add(f.worldPos().get());
                if (f.code().equals("RTS-BLD-034")) failed.add(f.worldPos().get());
            }
            progress = new BuildProgressTracker(plan).update(currentRevision, tick, allConfirmations, blocked, failed);
        }
        List<BuildFinding> sorted = found.stream().distinct().sorted(BuildAcceptanceVerifier.FINDING_ORDER).toList();
        List<String> refs = new ArrayList<>(List.of("plan", "world:revision:" + currentRevision,
                "projection:revision:" + currentRevision, "receipts:" + receipts.size()));
        for (BuildFinding f : sorted) {
            String ref = f.evidence().source() + ":" + f.evidence().status();
            if (!refs.contains(ref)) refs.add(ref);
            if (refs.size() >= 64) break;
        }
        BuildReportEvidence evidence = new BuildReportEvidence(plan.planId(), plan.planHash(), currentRevision, tick, refs);
        BuildAcceptanceReport report = acceptance.verify(plan, site, currentRevision, tick, activePlanHash, progress,
                sorted, structures, evidence);
        List<BuildFinding> finalFindings = report.findings().stream().sorted(BuildAcceptanceVerifier.FINDING_ORDER).toList();
        List<BuildRepairSuggestion> suggestions = stale ? List.of() : suggestions(sourceOrderId, plan, finalFindings,
                cells, tick, currentRevision);
        List<BuildDiagLocation> locations = new ArrayList<>();
        for (BuildFinding f : finalFindings) {
            boolean isMissing = f.kind() == BuildFindingKind.MISSING;
            boolean isOrientation = f.kind() == BuildFindingKind.ORIENTATION;
            boolean isBlocked = f.kind() == BuildFindingKind.BLOCKED || f.kind() == BuildFindingKind.PROTECTION
                    || f.kind() == BuildFindingKind.MATERIAL_SHORTAGE || f.kind() == BuildFindingKind.RETRY_EXHAUSTED;
            boolean isUnloaded = f.kind() == BuildFindingKind.UNLOADED || f.kind() == BuildFindingKind.UNVERIFIED;
            locations.add(new BuildDiagLocation(f.stepIndex(), f.worldPos(), f.expected(), f.actual(),
                    List.of(f.code()), isMissing ? List.of(f.code()) : List.of(),
                    isOrientation ? List.of(f.code()) : List.of(), isBlocked ? List.of(f.code()) : List.of(),
                    isUnloaded ? List.of(f.code()) : List.of()));
        }
        return new BuildDiagnosticSnapshot(report.evidence(), progress, finalFindings, locations, suggestions, report);
    }
    private static int stepOf(BuildPlan plan, GridPos target) {
        for (BuildStep step : plan.steps()) for (PlacementCell c : step.cells()) if (c.target().equals(target)) return step.index();
        return -1;
    }
    private static boolean isAir(String id) { return "minecraft:air".equals(id) || "air".equals(id); }
    private static String expected(PlacementCell c) { return safe(c.expectedBlockId() + "@" + c.expectedMeta()); }
    private static String actual(BlockIdentity id) {
        return safe(id.blockId() + "@" + id.meta() + (id.machineId() == null ? "" : ":" + id.machineId()));
    }
    private static String safe(String value) {
        if (value == null) return "unknown";
        String clean = value.length() <= 192 ? value : value.substring(0, 192);
        return clean.matches("[A-Za-z0-9_.:+/=@#-]+") ? clean : "<redacted>";
    }
    private List<BuildRepairSuggestion> suggestions(String orderId, BuildPlan plan,
            List<BuildFinding> findings, Map<GridPos, PlacementCell> cells, long tick, long revision) {
        LinkedHashMap<GridPos, RepairCell> repairs = new LinkedHashMap<>();
        LinkedHashSet<String> codes = new LinkedHashSet<>();
        for (BuildFinding f : findings) {
            BuildDiagCodeMap.Mapping mapping = BuildDiagCodeMap.mapping(f.code());
            if (!mapping.repairable() || f.worldPos().isEmpty()) continue;
            if (!(f.kind() == BuildFindingKind.MISSING || f.kind() == BuildFindingKind.MISMATCH
                    || f.kind() == BuildFindingKind.ORIENTATION || f.kind() == BuildFindingKind.TARGET_STALE)) continue;
            GridPos pos = f.worldPos().get();
            PlacementCell cell = cells.get(pos);
            if (cell == null || repairs.containsKey(pos)) continue;
            BuildWorldProbe.Observation obs = probe.probe(pos);
            if (obs == null || obs.state() != BuildWorldProbe.ReadState.READABLE || obs.identity().isEmpty()) continue;
            BlockIdentity desired = new BlockIdentity(cell.expectedBlockId(), cell.expectedMeta(),
                    cell.expectedConfig().get("machineId"));
            repairs.put(pos, new RepairCell(pos, obs.identity().get(), desired));
            codes.add(f.code());
        }
        if (repairs.isEmpty()) return List.of();
        List<RepairCell> sorted = new ArrayList<>(repairs.values());
        sorted.sort(Comparator.comparing((RepairCell r) -> r.pos().x()).thenComparing(r -> r.pos().y())
                .thenComparing(r -> r.pos().z()));
        return List.of(new BuildRepairSuggestion(orderId, "observed-world-diff-requires-explicit-new-task",
                codes.stream().sorted().toList(), sorted));
    }
}
