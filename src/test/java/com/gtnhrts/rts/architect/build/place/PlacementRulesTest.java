package com.gtnhrts.rts.architect.build.place;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class PlacementRulesTest {
    static final GridPos P = new GridPos(0, 64, 0);
    static final GridPos P2 = new GridPos(1, 64, 0);
    static final BlockIdentity BEFORE = new BlockIdentity("air", 0, null);
    static final BlockIdentity AFTER = new BlockIdentity("gt.blockmachines", 2, "machineA");
    static final class World implements BuildWorldView {
        long revision = 7L; boolean loaded = true, replaceable = true; int chunkCalls, blockCalls; BlockIdentity block = BEFORE;
        public boolean chunkLoaded(GridPos p) { chunkCalls++; return loaded && (p.equals(P) || p.equals(P2)); }
        public BlockIdentity blockAt(GridPos p) { blockCalls++; return (p.equals(P) || p.equals(P2)) ? block : null; }
        public boolean isReplaceable(GridPos p) { return replaceable; }
        public String cableIdAt(GridPos p) { return ""; }
        public int connectionsAt(GridPos p) { return 0; }
        public long revision() { return revision; }
    }
    static final class Fixture {
        final World world = new World(); final List<String> checks = new ArrayList<>();
        ProtectionVerdict verdict = new ProtectionVerdict(ProtectionDecision.ALLOW, ProtectionSource.PASSIVE, "");
        BuildStep step; BuildPlan plan; BuildSite site;
        Fixture(CellAction action, boolean atomic, PlacementCell... cells) { this(action, atomic, Map.of(), cells); }
        Fixture(CellAction action, boolean atomic, Map<String,String> config, PlacementCell... cells) {
            this.step = new BuildStep(0, BuildStepKind.PLACE, List.of(cells), Set.of(), atomic, Map.of());
            this.plan = new BuildPlan("plan-1", "src", 0, P, new Pivot(new GridPos(0,0,0)), new Transform(Face.EAST, Face.UP, 0), new ArraySpec(1,1,1,new GridPos(1,0,0),false), List.of(step), Map.of(), List.of(), "hash-1", 7L);
            this.site = new BuildSite("site-1", 0, P, new GridPos(-1,63,-1), new GridPos(1,65,1), 7L, 1L, true);
        }
        PlacementCell cell() { return step.cells().get(0); }
        PlaceTargetRecheck recheck(Collection<Occupancy> occupancy, Map<GridPos,BlockIdentity> baseline) { return new PlaceTargetRecheck(plan, site, world, (pos,action,rev) -> { checks.add(action + ":" + rev); return verdict; }, occupancy, baseline); }
        PlaceTargetRecheck recheck() { return recheck(List.of(), Map.of()); }
    }
    static PlacementCell cell(GridPos p, CellAction a, Map<String,String> config) { return new PlacementCell(p,new GridPos(0,0,0),0,a,"gt.blockmachines",2,config,StructureRole.CONTROLLER,"g"); }
    @Test void recheckOrderAndAllFailureCodes() {
        Fixture f = new Fixture(CellAction.PLACE, false, cell(P, CellAction.PLACE, Map.of())); f.world.block = BEFORE;
        assertTrue(f.recheck().check(f.cell()).ok()); assertEquals(List.of("PLACE:7"), f.checks);
        f.world.revision = 8; PlaceTargetRecheck.Check expired = f.recheck().check(f.cell()); assertFalse(expired.ok()); assertEquals("RTS-BLD-035", expired.code());
        f.world.revision = 7; f.world.loaded = false; assertEquals("RTS-BLD-016", f.recheck().check(f.cell()).code()); f.world.loaded = true;
        f.verdict = new ProtectionVerdict(ProtectionDecision.DENY, ProtectionSource.PASSIVE, ""); assertEquals("RTS-BLD-017", f.recheck().check(f.cell()).code());
        f.verdict = new ProtectionVerdict(ProtectionDecision.UNKNOWN, ProtectionSource.PASSIVE, ""); assertEquals("RTS-BLD-018", f.recheck().check(f.cell()).code());
        f.verdict = new ProtectionVerdict(ProtectionDecision.ALLOW, ProtectionSource.PASSIVE, "");
        assertEquals("RTS-BLD-032", f.recheck(List.of(new Occupancy(P, OccupancyKind.BUILD_JOB, "job", 7)), Map.of()).check(f.cell()).code());
        Fixture wrongDim = new Fixture(CellAction.PLACE, false, cell(P, CellAction.PLACE, Map.of())); wrongDim.site = new BuildSite("s", -1, P, new GridPos(-1,63,-1), new GridPos(1,65,1), 7L, 1L, true); assertEquals("RTS-BLD-015", wrongDim.recheck().check(wrongDim.cell()).code());
        Fixture remove = new Fixture(CellAction.REMOVE, false, cell(P, CellAction.REMOVE, Map.of())); assertEquals("RTS-BLD-032", remove.recheck().check(remove.cell()).code());
        assertTrue(remove.checks.isEmpty(), "REMOVE cannot reach protection/action dispatch");
    }
    @Test void matcherIdentityIncludesMachineAndRetryPolicyCountsOnlyTransient() {
        assertTrue(PlaceBlockMatcher.sameIdentity(new BlockIdentity("b",1,null), new BlockIdentity("b",1,null)));
        assertFalse(PlaceBlockMatcher.sameIdentity(new BlockIdentity("b",1,"a"), new BlockIdentity("b",1,"b")));
        assertFalse(PlaceBlockMatcher.sameIdentity(new BlockIdentity("b",1,null), new BlockIdentity("b",1,"a")));
        assertTrue(PlaceBlockMatcher.sameConfig(Map.of("a","1"),Map.of("a","1"))); assertFalse(PlaceBlockMatcher.sameConfig(Map.of("a","1"),Map.of("a","1","b","2")));
        assertEquals(Set.of("a"), PlaceBlockMatcher.configDifferences(Map.of("a","x"),Map.of("a","y")));
        PlaceRetryPolicy p = new PlaceRetryPolicy(); Map<String,String> transientEvidence = Map.of("retryable","true");
        assertEquals(PlaceRetryPolicy.Decision.RETRY_SCHEDULED, p.afterFailure(1,"RTS-BLD-034",transientEvidence).decision()); assertEquals(20,p.afterFailure(1,"RTS-BLD-034",transientEvidence).delayTicks());
        assertEquals(PlaceRetryPolicy.Decision.RETRY_SCHEDULED, p.afterFailure(2,"RTS-BLD-034",transientEvidence).decision());
        var exhausted = p.afterFailure(3,"RTS-BLD-034",transientEvidence); assertEquals(PlaceRetryPolicy.Decision.EXHAUSTED, exhausted.decision()); assertEquals("RTS-BLD-034", exhausted.errorCode());
        assertEquals(PlaceRetryPolicy.Decision.NO_RETRY, p.afterFailure(1,"RTS-BLD-019",Map.of()).decision()); assertEquals(PlaceRetryPolicy.Decision.NO_RETRY, p.afterFailure(1,"RTS-BLD-033",Map.of()).decision());
        assertEquals(BuildDriver.MAX_STEP_RETRIES, PlaceRetryPolicy.MAX_RETRIES); assertEquals(BuildDriver.STEP_RETRY_BACKOFF_TICKS, PlaceRetryPolicy.BACKOFF_TICKS);
    }
}
