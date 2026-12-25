package com.gtnhrts.rts.architect.build.place;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.BlockIdentity;
import com.gtnhrts.rts.api.build.BuildPlan;
import com.gtnhrts.rts.api.build.BuildSite;
import com.gtnhrts.rts.api.build.BuildWorldView;
import com.gtnhrts.rts.api.build.CellAction;
import com.gtnhrts.rts.api.build.Occupancy;
import com.gtnhrts.rts.api.build.PlacementCell;
import com.gtnhrts.rts.api.build.ProtectionPolicy;
import com.gtnhrts.rts.api.build.ProtectionVerdict;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;

/** Ordered pre-side-effect recheck. All observations are read-only; unknown fails closed. */
public final class PlaceTargetRecheck {
    public record Check(boolean ok, String code, String reason, BlockIdentity actual) { }
    private final BuildPlan plan; private final BuildSite site; private final BuildWorldView world; private final ProtectionPolicy protection;
    private final Collection<Occupancy> occupancy; private final Map<GridPos,BlockIdentity> baselines;
    public PlaceTargetRecheck(BuildPlan plan, BuildSite site, BuildWorldView world, ProtectionPolicy protection, Collection<Occupancy> occupancy, Map<GridPos,BlockIdentity> baselines) {
        this.plan = Objects.requireNonNull(plan); this.site = Objects.requireNonNull(site); this.world = Objects.requireNonNull(world); this.protection = Objects.requireNonNull(protection);
        this.occupancy = ListCopy.copy(occupancy); this.baselines = baselines == null ? Map.of() : Map.copyOf(baselines);
    }
    public static BlockIdentity expectedAfter(PlacementCell cell) { String machine = cell.expectedConfig().get("machineId"); return new BlockIdentity(cell.expectedBlockId(), cell.expectedMeta(), machine == null || machine.isEmpty() ? null : machine); }
    public Check check(PlacementCell cell) {
        Objects.requireNonNull(cell); String action = cell.action().name();
        if (cell.action() == CellAction.REMOVE) return fail("RTS-BLD-032", "removeOwnedByP092");
        if (cell.action() != CellAction.PLACE && cell.action() != CellAction.REPLACE && cell.action() != CellAction.CONFIGURE && cell.action() != CellAction.ALREADY_MATCHED && cell.action() != CellAction.KEEP) return fail("RTS-BLD-032", "unsupportedAction");
        if (world.revision() != plan.worldRevision() || site.worldRevision() != world.revision()) return fail("RTS-BLD-035", "planExpired");
        if (site.dimension() != plan.dimension()) return fail("RTS-BLD-015", "dimensionMismatch");
        GridPos p = cell.target();
        if (p.x() < site.targetMin().x() || p.x() > site.targetMax().x() || p.y() < site.targetMin().y() || p.y() > site.targetMax().y() || p.z() < site.targetMin().z() || p.z() > site.targetMax().z()) return fail("RTS-BLD-001", "anchorOrTargetOutOfBounds");
        if (!site.chunksLoaded() || !world.chunkLoaded(p)) return fail("RTS-BLD-016", "chunkUnloaded");
        ProtectionVerdict verdict;
        try { verdict = protection.check(p, action, world.revision()); } catch (RuntimeException unknown) { return fail("RTS-BLD-018", "protectionUnknown"); }
        if (verdict == null) return fail("RTS-BLD-018", "protectionUnknown");
        if (verdict.decision() == com.gtnhrts.rts.api.build.ProtectionDecision.DENY) return fail("RTS-BLD-017", "protectionDenied");
        if (verdict.decision() != com.gtnhrts.rts.api.build.ProtectionDecision.ALLOW) return fail("RTS-BLD-018", "protectionUnknown");
        for (Occupancy o : occupancy) if (o != null && o.pos().equals(p)) return fail("RTS-BLD-032", "explicitOccupancy");
        BlockIdentity actual;
        try { actual = world.blockAt(p); } catch (RuntimeException unavailable) { return new Check(false, "RTS-BLD-032", "baselineUnavailable", null); }
        if (actual == null) return new Check(false, "RTS-BLD-032", "baselineUnavailable", null);
        BlockIdentity expected = expectedAfter(cell);
        if (cell.action() == CellAction.ALREADY_MATCHED || cell.action() == CellAction.KEEP) return PlaceBlockMatcher.sameIdentity(actual, expected) ? new Check(true, "", "", actual) : new Check(false, "RTS-BLD-019", "expectedIdentityMismatch", actual);
        if (PlaceBlockMatcher.sameIdentity(actual, expected)) return new Check(true, "", "", actual);
        if (cell.action() == CellAction.CONFIGURE) {
            BlockIdentity before = baselines.get(p);
            return before == null || PlaceBlockMatcher.sameIdentity(actual, before) ? new Check(true, "", "", actual) : new Check(false, "RTS-BLD-019", "baselineMismatch", actual);
        }
        BlockIdentity before = baselines.get(p);
        if (cell.action() == CellAction.REPLACE) {
            if (before == null) { if (!world.isReplaceable(p)) return new Check(false, "RTS-BLD-032", "replaceBaselineUnavailable", actual); }
            else if (!PlaceBlockMatcher.sameIdentity(actual, before)) return new Check(false, "RTS-BLD-019", "baselineMismatch", actual);
            return new Check(true, "", "", actual);
        }
        // PLACE: an explicit baseline is compared exactly; without one only a replaceable/air target is safe.
        if (before != null) { if (!PlaceBlockMatcher.sameIdentity(actual, before)) return new Check(false, "RTS-BLD-019", "baselineMismatch", actual); return new Check(true, "", "", actual); }
        if (!world.isReplaceable(p)) return new Check(false, "RTS-BLD-019", "targetNotEmpty", actual);
        return new Check(true, "", "", actual);
    }
    private static Check fail(String code, String reason) { return new Check(false, code, reason, null); }
    private static final class ListCopy { static <T> java.util.List<T> copy(Collection<T> input) { java.util.ArrayList<T> out = new java.util.ArrayList<>(); if (input != null) for (T t : input) if (t != null) out.add(t); return java.util.List.copyOf(out); } }
}
