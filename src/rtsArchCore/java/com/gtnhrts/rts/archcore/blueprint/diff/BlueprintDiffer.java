package com.gtnhrts.rts.archcore.blueprint.diff;

import com.gtnhrts.rts.api.blueprint.ArraySpec;
import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.blueprint.BlueprintCell;
import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Severity;
import com.gtnhrts.rts.api.blueprint.StructureRole;
import com.gtnhrts.rts.api.blueprint.Transform;
import com.gtnhrts.rts.api.build.CellAction;
import com.gtnhrts.rts.api.build.Occupancy;
import com.gtnhrts.rts.api.build.ProjectionStatus;
import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.api.build.ProtectionPolicy;
import com.gtnhrts.rts.api.build.ProtectionVerdict;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintDigest;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintIssues;
import com.gtnhrts.rts.archcore.blueprint.transform.ArrayExpander;
import com.gtnhrts.rts.archcore.blueprint.transform.ArrayLayout;
import com.gtnhrts.rts.archcore.blueprint.transform.ArrayPlacement;
import com.gtnhrts.rts.archcore.blueprint.transform.BlueprintTransformer;
import com.gtnhrts.rts.archcore.blueprint.transform.TransformMath;
import com.gtnhrts.rts.archcore.blueprint.transform.TransformOptions;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;

/**
 * Pure planner/differ. Reads only WorldSiteView/ProtectionPolicy/OccupancyView ports; never mutates
 * the world or blueprint. P080 ArrayLayout.uniquePlacements is the sole target-cell/material basis.
 */
public final class BlueprintDiffer {
    private BlueprintDiffer() { }
    public static BlueprintDiff diff(Blueprint blueprint, Transform transform, GridPos anchorCell, ArraySpec array,
            WorldSiteView site, ProtectionPolicy protection, OccupancyView occupancy, DiffPolicy policy) {
        return diff(blueprint, transform, TransformOptions.defaults(), anchorCell, array, site, protection, occupancy, policy, CancelToken.none());
    }
    public static BlueprintDiff diff(Blueprint blueprint, Transform transform, GridPos anchorCell, ArraySpec array,
            WorldSiteView site, ProtectionPolicy protection, OccupancyView occupancy, DiffPolicy policy, CancelToken token) {
        return diff(blueprint, transform, TransformOptions.defaults(), anchorCell, array, site, protection, occupancy, policy, token);
    }
    public static BlueprintDiff diff(Blueprint blueprint, Transform transform, TransformOptions options, GridPos anchorCell, ArraySpec array,
            WorldSiteView site, ProtectionPolicy protection, OccupancyView occupancy, DiffPolicy policy, CancelToken token) {
        Objects.requireNonNull(blueprint); Objects.requireNonNull(array); Objects.requireNonNull(site); Objects.requireNonNull(policy);
        CancelToken cancel = token == null ? CancelToken.none() : token; checkpoint(cancel);
        ArrayLayout layout = ArrayExpander.expand(BlueprintTransformer.transform(blueprint, transform, options == null ? TransformOptions.defaults() : options, cancel), anchorCell, array, cancel);
        return diff(layout, site, protection, occupancy, policy, cancel);
    }
    public static BlueprintDiff diff(ArrayLayout layout, WorldSiteView site, ProtectionPolicy protection, OccupancyView occupancy, DiffPolicy policy) {
        return diff(layout, site, protection, occupancy, policy, CancelToken.none());
    }
    public static BlueprintDiff diff(ArrayLayout layout, WorldSiteView site, ProtectionPolicy protection, OccupancyView occupancy, DiffPolicy policy, CancelToken token) {
        Objects.requireNonNull(layout); Objects.requireNonNull(site); Objects.requireNonNull(policy);
        CancelToken cancel = token == null ? CancelToken.none() : token; checkpoint(cancel);
        if (!layout.valid()) return failed(layout, layout.issues(), policy);
        List<ArrayPlacement> targets = new ArrayList<>(layout.uniquePlacements());
        targets.sort(Comparator.comparing(p -> new CellKey(site.dimension(), p.world())));
        boolean exceeded = targets.size() > policy.maxCells();
        int count = Math.min(targets.size(), policy.maxCells());
        List<CellDiff> diffs = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            checkpoint(cancel); ArrayPlacement p = targets.get(i);
            BlueprintCell target = layout.transformed().cells().get(p.local());
            diffs.add(evaluate(target, p, layout, site, protection, occupancy, policy));
        }
        List<BlueprintIssue> issues = new ArrayList<>(layout.issues());
        if (exceeded) issues.add(BlueprintIssues.blocker(BlueprintIssues.LIMIT_EXCEEDED, null, "diff maxCells budget exceeded; result is partial"));
        boolean complete = !exceeded;
        MaterialBill bill = bill(diffs);
        List<CellDiff> removals = diffs.stream().filter(CellDiff::inRemovals).toList();
        List<CellKey> unknown = diffs.stream().filter(d -> d.status() == DiffStatus.UNKNOWN).map(CellDiff::key).toList();
        List<CellKey> blocked = diffs.stream().filter(d -> d.status() == DiffStatus.BLOCK).map(CellDiff::key).toList();
        boolean executable = complete && unknown.isEmpty() && blocked.isEmpty();
        PlacementPlan plan = buildPlan(diffs, layout, site, issues, executable, complete);
        BuildProjection projection = project(layout, site, diffs, bill, blocked, unknown, plan, complete);
        return new BlueprintDiff(layout, byKey(diffs), DiffSummary.of(diffs), bill, removals, unknown, blocked, issues,
                new DiffBudget(policy.maxCells(), diffs.size(), (diffs.size() + policy.chunkSize() - 1) / policy.chunkSize(), exceeded), plan, projection, complete);
    }
    private static void checkpoint(CancelToken token) { if (token.isCancelled()) throw new CancellationException("blueprint diff cancelled"); }
    private static boolean isAir(String blockId) { return "minecraft:air".equals(blockId) || "air".equals(blockId) || "minecraft:cave_air".equals(blockId); }
    private static boolean has(List<StructureRole> roles, StructureRole role) { return roles.contains(role); }
    private static String actionName(DiffStatus s) { return switch (s) { case PLACE -> "PLACE"; case REPLACE -> "REPLACE"; case CONFIG -> "CONFIGURE"; case REMOVE -> "REMOVE"; default -> "NONE"; }; }
    private static CellDiff evaluate(BlueprintCell target, ArrayPlacement p, ArrayLayout layout, WorldSiteView site, ProtectionPolicy protection, OccupancyView occupancy, DiffPolicy policy) {
        CellKey key = new CellKey(site.dimension(), p.world());
        SiteCell sc = site.read(p.world()).orElse(null);
        String siteBlock = sc == null ? "" : sc.blockId(); int siteMeta = sc == null ? 0 : sc.meta();
        List<DiffReason> reasons = new ArrayList<>(); List<String> changed = new ArrayList<>();
        DiffStatus st; CellAction action = null; boolean material = false, removal = false;
        boolean targetAir = isAir(target.blockId());
        if (sc != null) {
            if (!sc.blockId().equals(target.blockId())) changed.add("blockId");
            if (sc.meta() != target.meta()) changed.add("meta");
            if (!sc.props().equals(target.props())) changed.add("props");
            if (!sc.config().equals(target.config())) changed.add("config");
        }
        if (sc == null) { st = DiffStatus.UNKNOWN; reasons.add(DiffReason.NO_SITE_DATA); }
        else if (sc.status() == SiteStatus.UNLOADED) { st = DiffStatus.UNKNOWN; reasons.add(DiffReason.UNLOADED); }
        else if (sc.status() == SiteStatus.UNREADABLE) { st = DiffStatus.UNKNOWN; reasons.add(DiffReason.UNREADABLE); }
        else if (sc.status() == SiteStatus.UNKNOWN_BLOCK) { st = DiffStatus.UNKNOWN; reasons.add(DiffReason.UNKNOWN_BLOCK); }
        else if (sc.status() == SiteStatus.CROSS_DIMENSION) { st = DiffStatus.BLOCK; reasons.add(DiffReason.CROSS_DIMENSION); }
        else if (sc.status() == SiteStatus.OUT_OF_BOUNDS) { st = DiffStatus.BLOCK; reasons.add(DiffReason.WORLD_BOUNDARY); }
        else if (sc.status() == SiteStatus.AIR || sc.air() || (policy.treatReplaceableAsAir() && sc.replaceable())) {
            if (targetAir) { st = DiffStatus.KEEP; reasons.add(DiffReason.TARGET_AIR_KEEP); action = CellAction.KEEP; }
            else { st = DiffStatus.PLACE; reasons.add(sc.replaceable() && !sc.air() ? DiffReason.REPLACEABLE_AS_AIR : DiffReason.SITE_AIR); action = CellAction.PLACE; material = true; }
        } else if (targetAir) { st = DiffStatus.REMOVE; reasons.add(DiffReason.TARGET_AIR); action = CellAction.REMOVE; removal = true; }
        else if (target.blockId().equals(sc.blockId())) {
            if (sc.meta() == target.meta() && sc.props().equals(target.props()) && sc.config().equals(target.config())) {
                st = DiffStatus.MATCH; reasons.add(DiffReason.ALREADY_SAME_STATE); action = CellAction.ALREADY_MATCHED;
            } else {
                if (sc.meta() != target.meta()) reasons.add(DiffReason.META_MISMATCH);
                if (!sc.props().equals(target.props())) reasons.add(DiffReason.PROPS_MISMATCH);
                if (!sc.config().equals(target.config())) reasons.add(DiffReason.CONFIG_MISMATCH);
                if (policy.allowReconfigure()) { st = DiffStatus.CONFIG; action = CellAction.CONFIGURE; material = policy.configureConsumesBlockItem(); }
                else if (policy.allowReplaceOtherBlocks()) { st = DiffStatus.REPLACE; action = CellAction.REPLACE; material = true; removal = true; }
                else { st = DiffStatus.BLOCK; reasons.add(DiffReason.CONFIG_NOT_ALLOWED); }
            }
        } else if (policy.allowReplaceOtherBlocks()) { st = DiffStatus.REPLACE; reasons.add(DiffReason.DIFFERENT_BLOCK); action = CellAction.REPLACE; material = true; removal = true; }
        else { st = DiffStatus.BLOCK; reasons.add(DiffReason.DIFFERENT_BLOCK); reasons.add(DiffReason.REPLACE_NOT_ALLOWED); }
        boolean modifying = st == DiffStatus.PLACE || st == DiffStatus.REPLACE || st == DiffStatus.CONFIG || st == DiffStatus.REMOVE;
        if (modifying) {
            DiffStatus old = st; boolean blocked = false;
            if (sc != null && sc.inventoryDevice() && !policy.allowReplaceInventoryDevices()) { reasons.add(DiffReason.INVENTORY_DEVICE); blocked = true; }
            List<Occupancy> occupied = occupancy == null ? List.of() : occupancy.at(p.world());
            if (occupied != null && !occupied.isEmpty()) { reasons.add(DiffReason.OCCUPIED); blocked = true; }
            ProtectionVerdict verdict = protection == null ? null : protection.check(p.world(), actionName(old), site.revision());
            if (verdict == null || verdict.decision() == ProtectionDecision.UNKNOWN) { reasons.add(DiffReason.PROTECTION_UNKNOWN); blocked = true; }
            else if (verdict.decision() != ProtectionDecision.ALLOW) { reasons.add(DiffReason.PROTECTED_DENY); blocked = true; }
            if (blocked) { st = DiffStatus.BLOCK; action = null; material = false; removal = false; changed = new ArrayList<>(); }
        }
        if (st == DiffStatus.MATCH) action = CellAction.ALREADY_MATCHED; else if (st == DiffStatus.KEEP) action = CellAction.KEEP;
        return new CellDiff(key, p.copyIndex(), p.local(), p.sourceLocal(), target.blockId(), target.meta(),
                target.roles(), st, action, List.copyOf(reasons), List.copyOf(changed), siteBlock, siteMeta, material, removal);
    }
    private static Map<CellKey,CellDiff> byKey(List<CellDiff> diffs) {
        List<CellDiff> sorted = new ArrayList<>(diffs); sorted.sort(Comparator.comparing(CellDiff::key));
        LinkedHashMap<CellKey,CellDiff> out = new LinkedHashMap<>(); for (CellDiff d : sorted) out.put(d.key(), d); return out;
    }
    private static ItemKey materialKey(BlueprintCell c) {
        int meta = c.meta(); String nbt = "";
        if (meta < 0 || meta > 32767) { nbt = "rts:meta:" + meta; meta = 0; }
        return new ItemKey(c.blockId(), meta, nbt);
    }
    private static MaterialBill bill(List<CellDiff> diffs) {
        Map<ItemKey,Integer> items = new TreeMap<>(Comparator.comparing(ItemKey::canonical));
        for (CellDiff d : diffs) if (d.needsMaterial()) {
            if (d.status() != DiffStatus.PLACE && d.status() != DiffStatus.REPLACE && d.status() != DiffStatus.CONFIG) continue;
            BlueprintCell c = new BlueprintCell(d.local(), d.targetBlockId(), d.targetMeta(), Map.of(), Map.of(), Map.of(), d.roles());
            // State keys are irrelevant to material identity; only blockId/meta are available in the model.
            items.merge(materialKey(c), 1, Integer::sum);
        }
        return new MaterialBill(items, Map.of(), Map.of(), MaterialBill.sum(items));
    }
    private static int phase(CellDiff d, int minY) {
        if (d.action() == CellAction.REMOVE) return 1;
        List<StructureRole> r = d.roles();
        if (has(r, StructureRole.CONTROLLER)) return 4;
        if (has(r, StructureRole.OPTIONAL)) return 5;
        if (has(r, StructureRole.CASING)) return 1;
        if (has(r, StructureRole.HATCH) || has(r, StructureRole.COIL)) return 2;
        return d.key().pos().y() == minY ? 0 : 3;
    }
    private static PlacementPlan buildPlan(List<CellDiff> diffs, ArrayLayout layout, WorldSiteView site, List<BlueprintIssue> issues, boolean executable, boolean complete) {
        if (!executable) return new PlacementPlan(List.of(), layout.anchorCell(), layout.array(), layout, false, complete, issues);
        LinkedHashMap<CellKey,CellDiff> actionable = new LinkedHashMap<>();
        for (CellDiff d : diffs) if (d.action() != null && d.action() != CellAction.ALREADY_MATCHED && d.action() != CellAction.KEEP) actionable.put(d.key(), d);
        if (actionable.isEmpty()) return new PlacementPlan(List.of(), layout.anchorCell(), layout.array(), layout, true, complete, issues);
        Map<CellKey,ArrayPlacement> placementByKey = new LinkedHashMap<>();
        for (ArrayPlacement p : layout.uniquePlacements()) placementByKey.put(new CellKey(site.dimension(), p.world()), p);
        int minY = Integer.MAX_VALUE; for (CellKey k : actionable.keySet()) minY = Math.min(minY, k.pos().y());
        final int floorY = minY; Map<CellKey,Integer> phases = new LinkedHashMap<>();
        for (Map.Entry<CellKey,CellDiff> e : actionable.entrySet()) phases.put(e.getKey(), phase(e.getValue(), floorY));
        Comparator<CellKey> order = (a,b) -> {
            int c = Integer.compare(phases.get(a), phases.get(b)); if (c != 0) return c;
            c = Integer.compare(a.pos().y(), b.pos().y()); if (c != 0) return c; return a.compareTo(b);
        };
        LinkedHashMap<CellKey,List<CellKey>> dependencies = new LinkedHashMap<>(); LinkedHashMap<CellKey,List<CellKey>> dependents = new LinkedHashMap<>();
        for (CellKey k : actionable.keySet()) { dependencies.put(k,new ArrayList<>()); dependents.put(k,new ArrayList<>()); }
        for (CellKey k : actionable.keySet()) {
            CellKey below = new CellKey(k.dimension(), new GridPos(k.pos().x(), k.pos().y() - 1, k.pos().z()));
            if (actionable.containsKey(below) && below.pos().y() < k.pos().y()) { dependencies.get(k).add(below); dependents.get(below).add(k); }
        }
        PriorityQueue<CellKey> ready = new PriorityQueue<>(order);
        Map<CellKey,Integer> remaining = new LinkedHashMap<>();
        for (CellKey k : actionable.keySet()) { remaining.put(k, dependencies.get(k).size()); if (dependencies.get(k).isEmpty()) ready.add(k); }
        List<PlanStep> steps = new ArrayList<>(); int n = 0;
        while (!ready.isEmpty()) {
            CellKey k = ready.poll(); CellDiff d = actionable.get(k); ArrayPlacement p = placementByKey.get(k);
            steps.add(new PlanStep(++n, k, p == null ? -1 : p.copyIndex(), d.local(), d.action(), d.targetBlockId(), d.targetMeta(), d.roles(), phases.get(k), List.copyOf(dependencies.get(k))));
            for (CellKey nxt : dependents.get(k)) { int left = remaining.merge(nxt, -1, Integer::sum); if (left == 0) ready.add(nxt); }
        }
        if (steps.size() != actionable.size()) {
            List<BlueprintIssue> bad = new ArrayList<>(issues); bad.add(BlueprintIssues.blocker(BlueprintIssues.MODEL_CORRUPT, null, "plan dependency cycle"));
            return new PlacementPlan(List.of(), layout.anchorCell(), layout.array(), layout, false, complete, bad);
        }
        return new PlacementPlan(steps, layout.anchorCell(), layout.array(), layout, true, complete, issues);
    }
    private static BuildProjection project(ArrayLayout layout, WorldSiteView site, List<CellDiff> diffs, MaterialBill bill, List<CellKey> blocked, List<CellKey> unknown, PlacementPlan plan, boolean complete) {
        LinkedHashMap<CellKey,ProjectionStatus> cells = new LinkedHashMap<>();
        for (CellDiff d : diffs) {
            ProjectionStatus ps = switch (d.status()) {
                case MATCH, KEEP -> ProjectionStatus.ALREADY_MATCHED;
                case PLACE, REPLACE -> d.needsMaterial() ? ProjectionStatus.MISSING_MATERIAL : ProjectionStatus.PLACEABLE;
                case CONFIG -> ProjectionStatus.CONFIG_MISMATCH;
                case BLOCK, UNKNOWN -> ProjectionStatus.BLOCKED;
                case REMOVE -> ProjectionStatus.BLOCKED;
            };
            cells.put(d.key(), ps);
        }
        Transform canonical = TransformMath.canonical(layout.transformed().transform());
        String seed = BlueprintDigest.contentHash(layout.transformed().source()) + "|" + canonical.forward() + ":" + canonical.up() + ":" + canonical.mirrorMask()
                + "|" + layout.transformed().size() + "|" + layout.anchorCell() + "|" + layout.array() + "|" + site.dimension() + ":" + site.revision();
        String planId = "bp-plan-" + BlueprintDigest.sha256(seed.getBytes(StandardCharsets.UTF_8)).substring(0,16);
        List<CellKey> blockedAll = new ArrayList<>(blocked); blockedAll.addAll(unknown); blockedAll.sort(Comparator.naturalOrder());
        return new BuildProjection(planId, cells, bill.items(), bill.items(), blockedAll, !complete || !plan.valid());
    }
    private static BlueprintDiff failed(ArrayLayout layout, List<BlueprintIssue> rawIssues, DiffPolicy policy) {
        List<BlueprintIssue> issues = new ArrayList<>(rawIssues);
        PlacementPlan plan = new PlacementPlan(List.of(), layout.anchorCell(), layout.array(), layout, false, false, issues);
        BuildProjection projection = new BuildProjection("bp-plan-invalid", Map.of(), Map.of(), Map.of(), List.of(), true);
        return new BlueprintDiff(layout, Map.of(), new DiffSummary(0, Map.of(), 0, 0), MaterialBill.empty(), List.of(), List.of(), List.of(),
                issues, new DiffBudget(policy.maxCells(), 0, 0, false), plan, projection, false);
    }
}
