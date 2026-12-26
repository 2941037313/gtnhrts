package com.gtnhrts.rts.archcore.build.plan;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.BuildPlan;
import com.gtnhrts.rts.api.build.BuildSite;
import com.gtnhrts.rts.api.build.BuildStep;
import com.gtnhrts.rts.api.build.PlacementCell;
import com.gtnhrts.rts.api.build.ProjectionStatus;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.archcore.projection.ProjectionCell;
import com.gtnhrts.rts.archcore.projection.ProjectionModel;
import com.gtnhrts.rts.archcore.projection.ProjectionReason;
import com.gtnhrts.rts.archcore.projection.ProjectionRules;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The single pure stage splitter. It never mutates the plan/site/projection and never splits a
 * BuildStep (atomic or normal). Order is: dependency layer -> region -> step kind -> maxCells.
 * Blocked/out-of-range steps and every transitive dependent are deferred, not partially staged.
 */
public final class StageSplitter {
    public record Result(List<BuildStage> stages, List<Integer> deferredSteps, List<WorkOrderIssue> issues,
            boolean stale) {
        public Result {
            stages = List.copyOf(Objects.requireNonNull(stages, "stages"));
            deferredSteps = List.copyOf(Objects.requireNonNull(deferredSteps, "deferredSteps"));
            List<WorkOrderIssue> copy = new ArrayList<>(Objects.requireNonNull(issues, "issues"));
            copy.sort(ISSUE_ORDER);
            issues = List.copyOf(copy);
        }
    }

    private static final Comparator<WorkOrderIssue> ISSUE_ORDER = Comparator.comparing(WorkOrderIssue::code)
            .thenComparingInt(WorkOrderIssue::stageIndex)
            .thenComparing((WorkOrderIssue issue) -> issue.target().map(StageSplitter::coordKey).orElse(""))
            .thenComparing(WorkOrderIssue::detail);
    private static final Comparator<GridPos> POS_ORDER = Comparator.comparingInt(GridPos::x)
            .thenComparingInt(GridPos::y).thenComparingInt(GridPos::z);

    public List<BuildStage> split(WorkOrderRequest request) {
        return analyze(request).stages();
    }

    public Result analyze(WorkOrderRequest request) {
        Objects.requireNonNull(request, "request");
        BuildPlan plan = request.plan();
        BuildSite site = request.site();
        ProjectionModel model = request.projection();
        List<BuildStep> steps = new ArrayList<>(plan.steps());
        Map<Integer, BuildStep> byIndex = new TreeMap<>();
        List<Integer> allIndexes = new ArrayList<>();
        for (BuildStep step : steps) {
            Objects.requireNonNull(step, "step");
            byIndex.put(step.index(), step);
            allIndexes.add(step.index());
        }
        Collections.sort(allIndexes);
        List<Integer> allDistinct = new ArrayList<>(new TreeSet<>(allIndexes));
        boolean dagValid = byIndex.size() == allIndexes.size() && allIndexes.size() == allDistinct.size();
        if (dagValid) {
            for (int i = 0; i < allDistinct.size(); i++) {
                if (allDistinct.get(i) != i) { dagValid = false; break; }
            }
        }
        if (dagValid) {
            for (BuildStep step : byIndex.values()) {
                for (Integer dep : step.dependsOn()) {
                    if (dep == null || dep < 0 || dep >= step.index() || !byIndex.containsKey(dep)) {
                        dagValid = false;
                        break;
                    }
                }
                if (!dagValid) break;
            }
        }
        boolean dimMismatch = plan.dimension() != site.dimension()
                || plan.dimension() != model.dimension() || site.dimension() != model.dimension();
        boolean revMismatch = plan.worldRevision() != site.worldRevision()
                || plan.worldRevision() != model.worldRevision() || site.worldRevision() != model.worldRevision();
        boolean modelMismatch = !plan.planId().equals(model.planId()) || !plan.planHash().equals(model.planHash());
        boolean blankIdentity = plan.planId().isBlank() || plan.planHash().isBlank();
        boolean stale = dimMismatch || revMismatch || modelMismatch || model.stale() || blankIdentity || !dagValid;
        List<WorkOrderIssue> issues = new ArrayList<>();
        if (dimMismatch) issues.add(new WorkOrderIssue(ProjectionRules.CODE_DIMENSION_MISMATCH, -1,
                java.util.Optional.empty(), "dimension-mismatch"));
        if (stale) {
            String detail = !dagValid ? "invalid-dependencies" : blankIdentity ? "plan-identity-missing"
                    : dimMismatch ? "dimension-mismatch" : revMismatch ? "revision-mismatch"
                    : modelMismatch ? "model-plan-mismatch" : "projection-stale";
            issues.add(new WorkOrderIssue(ProjectionRules.CODE_PLAN_STALE, -1, java.util.Optional.empty(), detail));
            return new Result(List.of(), allDistinct, issues, true);
        }

        Set<Integer> directDeferred = new HashSet<>();
        Set<Integer> fullyMatched = new HashSet<>();
        for (BuildStep step : byIndex.values()) {
            boolean allMatched = true;
            boolean blocked = false;
            for (PlacementCell cell : step.cells()) {
                ProjectionCell pc = model.cells().get(cell.target());
                if (pc == null) {
                    blocked = true;
                    allMatched = false;
                    issues.add(new WorkOrderIssue(ProjectionRules.CODE_PLAN_STALE, -1,
                            java.util.Optional.of(cell.target()), "projection-cell-missing:step=" + step.index()));
                    continue;
                }
                boolean matched = pc.status() == ProjectionStatus.ALREADY_MATCHED
                        || cell.action() == com.gtnhrts.rts.api.build.CellAction.KEEP
                        || cell.action() == com.gtnhrts.rts.api.build.CellAction.ALREADY_MATCHED;
                if (!matched) allMatched = false;
                if (pc.status() == ProjectionStatus.BLOCKED || pc.status() == ProjectionStatus.OUT_OF_RANGE) {
                    blocked = true;
                    String code = blockedCode(pc);
                    String detail = pc.detail().isEmpty() ? ProjectionRules.baseDetail(pc.reason()) : pc.detail();
                    issues.add(new WorkOrderIssue(code, -1, java.util.Optional.of(cell.target()),
                            detail + ":step=" + step.index()));
                }
            }
            if (step.cells().isEmpty()) allMatched = true;
            if (blocked) directDeferred.add(step.index());
            else if (allMatched) fullyMatched.add(step.index());
        }
        Set<Integer> deferred = new HashSet<>(directDeferred);
        boolean changed = true;
        while (changed) {
            changed = false;
            for (BuildStep step : byIndex.values()) {
                if (deferred.contains(step.index())) continue;
                for (Integer dep : step.dependsOn()) {
                    if (deferred.contains(dep)) {
                        deferred.add(step.index());
                        changed = true;
                        break;
                    }
                }
            }
        }

        Map<Integer, Integer> depth = new HashMap<>();
        for (BuildStep step : byIndex.values()) {
            int value = 0;
            for (Integer dep : step.dependsOn())
                value = Math.max(value, depth.getOrDefault(dep, 0) + 1);
            depth.put(step.index(), value);
        }
        Map<Integer, List<BuildStep>> layers = new TreeMap<>();
        for (BuildStep step : byIndex.values()) {
            if (deferred.contains(step.index()) || fullyMatched.contains(step.index())) continue;
            layers.computeIfAbsent(depth.get(step.index()), ignored -> new ArrayList<>()).add(step);
        }

        StagePolicy policy = request.stagePolicy();
        List<Draft> drafts = new ArrayList<>();
        boolean anyStage = false;
        String lastRegion = null;
        for (List<BuildStep> layerSteps : layers.values()) {
            Map<String, List<BuildStep>> groups = new LinkedHashMap<>();
            Map<Integer, String> regionOf = new HashMap<>();
            for (BuildStep step : layerSteps) {
                String region = regionKey(step, model, policy);
                regionOf.put(step.index(), region);
                groups.computeIfAbsent(region, ignored -> new ArrayList<>()).add(step);
            }
            boolean layerFirst = true;
            for (Map.Entry<String, List<BuildStep>> group : groups.entrySet()) {
                String region = group.getKey();
                List<BuildStep> groupSteps = group.getValue();
                groupSteps.sort(Comparator.comparingInt(BuildStep::index));
                Draft current = null;
                for (BuildStep step : groupSteps) {
                    boolean kindBoundary = current != null && policy.splitByPhase()
                            && current.stepKind != step.kind();
                    boolean capacityBoundary = current != null && current.cellCount > 0
                            && current.cellCount + step.cells().size() > policy.maxCellsPerStage();
                    if (current != null && (kindBoundary || capacityBoundary)) {
                        drafts.add(current);
                        current = null;
                    }
                    if (current == null) {
                        StageKind kind;
                        if (layerFirst && !anyStage) kind = StageKind.DEPENDENCY;
                        else if (layerFirst || !Objects.equals(lastRegion, region)) kind = StageKind.REGION;
                        else kind = StageKind.PHASE;
                        current = new Draft(kind, region, step.kind());
                        lastRegion = region;
                        layerFirst = false;
                        anyStage = true;
                    }
                    current.steps.add(step.index());
                    current.cellCount += step.cells().size();
                    for (Map.Entry<ItemKey, Integer> cost : step.materialCost().entrySet())
                        if (cost.getValue() > 0)
                            current.materialCost.merge(cost.getKey(), cost.getValue(), Integer::sum);
                }
                if (current != null) drafts.add(current);
            }
        }

        Map<Integer, Integer> stageOfStep = new HashMap<>();
        for (int i = 0; i < drafts.size(); i++)
            for (Integer step : drafts.get(i).steps) stageOfStep.put(step, i);
        List<BuildStage> stages = new ArrayList<>();
        for (int i = 0; i < drafts.size(); i++) {
            Draft draft = drafts.get(i);
            TreeSet<Integer> deps = new TreeSet<>();
            for (Integer stepIndex : draft.steps) {
                for (Integer dep : byIndex.get(stepIndex).dependsOn()) {
                    Integer depStage = stageOfStep.get(dep);
                    if (depStage != null) {
                        if (depStage >= i) throw new IllegalStateException("stage dependency order violated");
                        deps.add(depStage);
                    }
                }
            }
            stages.add(new BuildStage(i, "s" + i + "-" + draft.kind.name() + "-" + stageIdToken(draft.region),
                    draft.kind, draft.steps, deps, draft.cellCount, 0, draft.materialCost));
        }
        List<Integer> deferredList = new ArrayList<>(deferred);
        Collections.sort(deferredList);
        return new Result(stages, deferredList, issues, false);
    }

    private static String blockedCode(ProjectionCell cell) {
        if (cell.code() != null && !cell.code().isEmpty()) return cell.code();
        if (cell.reason() == ProjectionReason.OUT_OF_RANGE) return ProjectionRules.CODE_BUILD_BLOCKED;
        String code = ProjectionRules.codeFor(cell.reason());
        return code.isEmpty() ? ProjectionRules.CODE_BUILD_BLOCKED : code;
    }

    private static String regionKey(BuildStep step, ProjectionModel model, StagePolicy policy) {
        Set<String> regions = new LinkedHashSet<>();
        for (PlacementCell cell : step.cells()) {
            ProjectionCell pc = model.cells().get(cell.target());
            String group = pc != null && !pc.group().isEmpty() ? pc.group() : cell.group();
            if (!group.isEmpty()) regions.add("g:" + group);
            else regions.add("c" + (cell.target().x() >> 4) + "_" + (cell.target().z() >> 4));
        }
        if (regions.isEmpty()) return "empty";
        if (regions.size() == 1) return policy.splitByRegion() ? regions.iterator().next() : "all";
        return "multi" + step.index();
    }

    private static String stageIdToken(String region) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < region.length(); i++) {
            char c = region.charAt(i);
            out.append((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '_' || c == '.' || c == '-' ? c : '_');
        }
        return out.toString();
    }

    private static String coordKey(GridPos pos) { return pos.x() + "," + pos.y() + "," + pos.z(); }

    private static final class Draft {
        final StageKind kind;
        final String region;
        final com.gtnhrts.rts.api.build.BuildStepKind stepKind;
        final List<Integer> steps = new ArrayList<>();
        int cellCount;
        final Map<ItemKey, Integer> materialCost = new TreeMap<>(Comparator.comparing(ItemKey::canonical));
        Draft(StageKind kind, String region, com.gtnhrts.rts.api.build.BuildStepKind stepKind) {
            this.kind = kind;
            this.region = region;
            this.stepKind = stepKind;
        }
    }
}
