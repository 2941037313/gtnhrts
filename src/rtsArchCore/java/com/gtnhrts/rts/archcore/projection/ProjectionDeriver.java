package com.gtnhrts.rts.archcore.projection;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.*;

/** Stateless single-pass read-only projection derivation over the authoritative BuildPlan. */
public final class ProjectionDeriver {
    public ProjectionDeriver() { }
    private record Raw(int stepIndex, BuildStepKind stepKind, PlacementCell cell) {
        GridPos target() { return cell.target(); }
        String configText() {
            StringBuilder b = new StringBuilder();
            for (Map.Entry<String, String> e : new TreeMap<>(cell.expectedConfig()).entrySet())
                b.append(e.getKey().length()).append(':').append(e.getKey()).append('=')
                        .append(e.getValue().length()).append(':').append(e.getValue()).append(';');
            return b.toString();
        }
    }
    private enum ConfigState { SAME, MISMATCH, UNREADABLE }

    public ProjectionModel derive(ProjectionRequest request) {
        Objects.requireNonNull(request, "request");
        BuildPlan plan = request.plan();
        BuildSite site = request.site();
        ProjectionWorld world = request.world();
        ProjectionConfig config = request.config();
        int worldDimension = site.dimension();
        boolean worldDimensionReadable = true;
        try { worldDimension = world.dimension(); }
        catch (RuntimeException | LinkageError | AssertionError failure) { worldDimensionReadable = false; }
        long worldRevision = -1L;
        boolean worldRevisionReadable = true;
        try { worldRevision = world.worldRevision(); }
        catch (RuntimeException | LinkageError | AssertionError failure) { worldRevisionReadable = false; }
        boolean dimensionMismatch = !worldDimensionReadable || plan.dimension() != site.dimension() || worldDimension != site.dimension();
        boolean revisionMismatch = !worldRevisionReadable || worldRevision < 0 || plan.worldRevision() != site.worldRevision()
                || worldRevision != site.worldRevision();
        boolean badPlanIdentity = plan.planId().isBlank() || plan.planHash().isBlank();
        boolean badPlanStructure = !validPlanStructure(plan);
        boolean stalePlan = revisionMismatch || badPlanIdentity || badPlanStructure;
        boolean stale = dimensionMismatch || stalePlan;

        List<Raw> raws = new ArrayList<>();
        for (BuildStep step : plan.steps()) for (PlacementCell cell : step.cells()) raws.add(new Raw(step.index(), step.kind(), cell));
        raws.sort(rawOrder());
        TreeMap<GridPos, Integer> targetCounts = new TreeMap<>(ProjectionRules.TARGET_ORDER);
        for (Raw raw : raws) targetCounts.merge(raw.target(), 1, Integer::sum);
        LinkedHashMap<GridPos, Raw> firstByTarget = new LinkedHashMap<>();
        for (Raw raw : raws) firstByTarget.putIfAbsent(raw.target(), raw);
        List<ProjectionCell> classified = new ArrayList<>();
        for (Map.Entry<GridPos, Raw> e : firstByTarget.entrySet()) {
            GridPos target = e.getKey();
            Raw raw = e.getValue();
            boolean duplicate = targetCounts.getOrDefault(target, 0) > 1;
            classified.add(classify(raw, duplicate, dimensionMismatch, stalePlan, request, site.worldRevision()));
        }
        ProjectionMaterialAllocator.Result allocation = ProjectionMaterialAllocator.allocate(classified, plan.steps(), request.stock());
        List<ProjectionCell> finalCells = allocation.cells();
        List<GridPos> blocked = new ArrayList<>();
        for (ProjectionCell cell : finalCells) if (cell.status() == ProjectionStatus.BLOCKED) blocked.add(cell.target());
        blocked = List.copyOf(blocked);
        boolean materialKnown = allocation.materialKnown();
        ProjectionSummary summary = ProjectionSummary.of(finalCells, stale, materialKnown);
        List<ProjectionIssue> issues = new ArrayList<>();
        if (dimensionMismatch) issues.add(new ProjectionIssue(ProjectionRules.CODE_DIMENSION_MISMATCH, Severity.BLOCKER,
                Optional.empty(), "dimension-mismatch"));
        if (stalePlan) issues.add(new ProjectionIssue(ProjectionRules.CODE_PLAN_STALE, Severity.BLOCKER,
                Optional.empty(), "stale-plan"));
        for (Map.Entry<GridPos, Integer> e : targetCounts.entrySet()) if (e.getValue() > 1)
            issues.add(new ProjectionIssue(ProjectionRules.CODE_CONFLICT, Severity.WARNING, Optional.of(e.getKey()), "duplicate-target"));
        for (ProjectionCell cell : finalCells) {
            if (cell.reason() == ProjectionReason.DIMENSION_MISMATCH || cell.reason() == ProjectionReason.STALE_PLAN
                    || cell.reason() == ProjectionReason.CONFLICT) continue;
            if (!cell.code().isEmpty()) issues.add(new ProjectionIssue(cell.code(), ProjectionRules.severityFor(cell.reason()),
                    Optional.of(cell.target()), cell.detail()));
        }
        issues.sort(Comparator.comparing(ProjectionIssue::code)
                .thenComparing(i -> i.target().map(ProjectionRules::coords).orElse(""))
                .thenComparing(ProjectionIssue::detail));
        issues = List.copyOf(new LinkedHashSet<>(issues));
        String planId = plan.planId();
        String planHash = plan.planHash();
        long modelRevision = site.worldRevision();
        int modelDimension = site.dimension();
        Map<GridPos, ProjectionCell> cellMap = new LinkedHashMap<>();
        for (ProjectionCell cell : finalCells) cellMap.put(cell.target(), cell);
        cellMap = Collections.unmodifiableMap(cellMap);
        Map<ItemKey, Integer> required = allocation.required();
        Map<ItemKey, Integer> available = allocation.available();
        Map<ItemKey, Integer> missing = allocation.missing();
        String modelHash = ProjectionRules.modelHash(planId, planHash, modelRevision, modelDimension, finalCells,
                required, available, missing, blocked, stale, materialKnown, issues);
        return new ProjectionModel(planId, planHash, modelRevision, modelDimension, cellMap, required, available,
                missing, blocked, stale, materialKnown, issues, summary, modelHash);
    }

    private static boolean validPlanStructure(BuildPlan plan) {
        if (plan.steps().isEmpty()) return true;
        List<BuildStep> sorted = new ArrayList<>(plan.steps());
        sorted.sort(Comparator.comparingInt(BuildStep::index));
        for (int i = 0; i < sorted.size(); i++) if (sorted.get(i).index() != i) return false;
        return true;
    }
    private static Comparator<Raw> rawOrder() {
        return Comparator.comparing(Raw::target, ProjectionRules.TARGET_ORDER)
                .thenComparingInt(Raw::stepIndex)
                .thenComparing(r -> r.cell().sourceLocal(), ProjectionRules.TARGET_ORDER)
                .thenComparingInt(r -> r.cell().copyIndex())
                .thenComparingInt(r -> r.cell().action().ordinal())
                .thenComparing(r -> r.cell().expectedBlockId())
                .thenComparingInt(r -> r.cell().expectedMeta())
                .thenComparing(Raw::configText)
                .thenComparingInt(r -> r.cell().role().ordinal())
                .thenComparing(r -> r.cell().group() == null ? "" : r.cell().group());
    }

    private ProjectionCell classify(Raw raw, boolean duplicate, boolean dimensionMismatch, boolean stalePlan,
            ProjectionRequest request, long revision) {
        PlacementCell cell = raw.cell();
        ProjectionConfig config = request.config();
        if (duplicate) return derived(raw, ProjectionStatus.BLOCKED, ProjectionReason.CONFLICT, "duplicate-target");
        if (dimensionMismatch) return derived(raw, ProjectionStatus.BLOCKED, ProjectionReason.DIMENSION_MISMATCH, "dimension-mismatch");
        if (stalePlan) return derived(raw, ProjectionStatus.BLOCKED, ProjectionReason.STALE_PLAN, "stale-plan");
        if (!ProjectionRules.inRange(config.observerPos(), config.rangeBlocks(), cell.target()))
            return derived(raw, ProjectionStatus.OUT_OF_RANGE, ProjectionReason.OUT_OF_RANGE, "out-of-range");
        if (cell.action() == CellAction.KEEP)
            return derived(raw, ProjectionStatus.ALREADY_MATCHED, ProjectionReason.KEEP, "keep");
        ProjectionWorld world = request.world();
        if (!safeChunkLoaded(world, cell.target()))
            return derived(raw, ProjectionStatus.BLOCKED, ProjectionReason.CHUNK_UNLOADED, "chunk-unloaded");
        String protectionAction = raw.stepKind() == BuildStepKind.VERIFY ? "VERIFY" : cell.action().name();
        ProtectionVerdict verdict = safeProtection(request.protection(), cell.target(), protectionAction, revision);
        if (verdict == null || verdict.decision() == null || verdict.decision() == ProtectionDecision.UNKNOWN)
            return derived(raw, ProjectionStatus.BLOCKED, ProjectionReason.PROTECTION_UNKNOWN, "protection-unknown");
        if (verdict.decision() == ProtectionDecision.DENY)
            return derived(raw, ProjectionStatus.BLOCKED, ProjectionReason.PROTECTION_DENIED, "protection-denied");
        Optional<Occupancy> occupancy;
        try {
            occupancy = request.occupancy().at(cell.target());
            if (occupancy == null) occupancy = Optional.of(new Occupancy(cell.target(), OccupancyKind.PROJECTION, "unreadable", 0L));
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            return derived(raw, ProjectionStatus.BLOCKED, ProjectionReason.OCCUPIED, "occupancy-unreadable");
        }
        if (occupancy.isPresent() && !occupancy.get().ownerId().equals(config.ownOwnerId()))
            return derived(raw, ProjectionStatus.BLOCKED, ProjectionReason.OCCUPIED, "occupied");
        BlockIdentity actual;
        try { actual = world.blockAt(cell.target()); }
        catch (RuntimeException | LinkageError | AssertionError failure) { actual = null; }
        if (actual == null) return derived(raw, ProjectionStatus.BLOCKED, ProjectionReason.TARGET_STALE, "block-unreadable");
        ConfigState configState = compareConfig(world, actual, cell.target(), cell.expectedConfig());
        boolean identity = actual.blockId().equals(cell.expectedBlockId()) && actual.meta() == cell.expectedMeta();
        // VERIFY is expressed by BuildStepKind.VERIFY (CellAction has no VERIFY member in P006).
        if (raw.stepKind() == BuildStepKind.VERIFY) {
            if (identity && configState == ConfigState.SAME)
                return derived(raw, ProjectionStatus.ALREADY_MATCHED, ProjectionReason.ALREADY_MATCHED, "already-matched");
            return derived(raw, ProjectionStatus.BLOCKED, ProjectionReason.VERIFY_MISMATCH, "verify-mismatch");
        }
        switch (cell.action()) {
            case ALREADY_MATCHED:
                if (identity && configState == ConfigState.SAME)
                    return derived(raw, ProjectionStatus.ALREADY_MATCHED, ProjectionReason.ALREADY_MATCHED, "already-matched");
                return derived(raw, ProjectionStatus.BLOCKED, ProjectionReason.TARGET_STALE, "target-stale");
            case REMOVE:
                if (ProjectionRules.isAir(actual))
                    return derived(raw, ProjectionStatus.ALREADY_MATCHED, ProjectionReason.ALREADY_MATCHED, "remove-already-air");
                if (identity) return derived(raw, ProjectionStatus.PLACEABLE, ProjectionReason.ACTIONABLE, "remove");
                return derived(raw, ProjectionStatus.BLOCKED, ProjectionReason.TARGET_STALE, "target-stale");
            case CONFIGURE:
                if (!identity) return derived(raw, ProjectionStatus.BLOCKED, ProjectionReason.TARGET_STALE, "target-stale");
                if (configState == ConfigState.UNREADABLE)
                    return derived(raw, ProjectionStatus.BLOCKED, ProjectionReason.CONFIG_UNREADABLE, "config-unreadable");
                if (configState == ConfigState.SAME)
                    return derived(raw, ProjectionStatus.ALREADY_MATCHED, ProjectionReason.ALREADY_MATCHED, "already-matched");
                return derived(raw, ProjectionStatus.CONFIG_MISMATCH, ProjectionReason.CONFIG_MISMATCH, "config-mismatch");
            case PLACE, REPLACE:
                if (identity) {
                    if (configState == ConfigState.UNREADABLE)
                        return derived(raw, ProjectionStatus.BLOCKED, ProjectionReason.CONFIG_UNREADABLE, "config-unreadable");
                    if (configState == ConfigState.SAME)
                        return derived(raw, ProjectionStatus.ALREADY_MATCHED, ProjectionReason.ALREADY_MATCHED, "already-matched");
                    return derived(raw, ProjectionStatus.CONFIG_MISMATCH, ProjectionReason.CONFIG_MISMATCH, "config-mismatch");
                }
                boolean replaceable = ProjectionRules.isAir(actual) || safeReplaceable(world, cell.target());
                if (replaceable) return derived(raw, ProjectionStatus.PLACEABLE, ProjectionReason.ACTIONABLE, "placeable");
                return derived(raw, ProjectionStatus.BLOCKED, ProjectionReason.TARGET_OCCUPIED, "target-occupied");
            case KEEP:
                return derived(raw, ProjectionStatus.ALREADY_MATCHED, ProjectionReason.KEEP, "keep");
            default:
                return derived(raw, ProjectionStatus.BLOCKED, ProjectionReason.TARGET_STALE, "target-stale");
        }
    }
    private static ProjectionCell derived(Raw raw, ProjectionStatus status, ProjectionReason reason, String detail) {
        PlacementCell cell = raw.cell();
        return new ProjectionCell(cell.target(), cell.sourceLocal(), cell.copyIndex(), raw.stepIndex(), raw.stepKind(),
                cell.action(), cell.expectedBlockId(), cell.expectedMeta(), cell.expectedConfig(), cell.role(), cell.group(),
                status, reason, ProjectionRules.codeFor(reason), detail);
    }
    private static ConfigState compareConfig(ProjectionWorld world, BlockIdentity actual, GridPos target,
            Map<String, String> expectedConfig) {
        if (expectedConfig.isEmpty()) return ConfigState.SAME;
        if (expectedConfig.containsKey("machineId")) {
            String expectedMachine = expectedConfig.get("machineId");
            if (actual.machineId() == null || !actual.machineId().equals(expectedMachine)) return ConfigState.MISMATCH;
        }
        boolean hasConfigKeys = false;
        for (String key : expectedConfig.keySet()) if (!key.equals("machineId")) { hasConfigKeys = true; break; }
        if (!hasConfigKeys) return ConfigState.SAME;
        boolean observable;
        try { observable = world.configObservable(target); }
        catch (RuntimeException | LinkageError | AssertionError failure) { return ConfigState.UNREADABLE; }
        if (!observable) return ConfigState.UNREADABLE;
        Map<String, String> actualConfig;
        try { actualConfig = world.configAt(target); }
        catch (RuntimeException | LinkageError | AssertionError failure) { return ConfigState.UNREADABLE; }
        if (actualConfig == null) return ConfigState.UNREADABLE;
        for (Map.Entry<String, String> e : expectedConfig.entrySet()) {
            if (e.getKey().equals("machineId")) continue;
            if (!Objects.equals(actualConfig.get(e.getKey()), e.getValue())) return ConfigState.MISMATCH;
        }
        return ConfigState.SAME;
    }
    private static boolean safeChunkLoaded(ProjectionWorld world, GridPos pos) {
        try { return world.chunkLoaded(pos); }
        catch (RuntimeException | LinkageError | AssertionError failure) { return false; }
    }
    private static boolean safeReplaceable(ProjectionWorld world, GridPos pos) {
        try { return world.isReplaceable(pos); }
        catch (RuntimeException | LinkageError | AssertionError failure) { return false; }
    }
    private static ProtectionVerdict safeProtection(ProtectionPolicy policy, GridPos pos, String action, long revision) {
        try { return policy.check(pos, action, revision); }
        catch (RuntimeException | LinkageError | AssertionError failure) { return null; }
    }
}
