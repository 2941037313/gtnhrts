package com.gtnhrts.rts.automation.nav.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.nav.MoveKind;
import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.api.nav.StandingSpot;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.automation.nav.PathExecutionContractTest;
import com.gtnhrts.rts.automation.nav.PathExecutionContractTest.Fixture;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class StandingVerificationTest {
    private static final WorldPos START = PathExecutionContractTest.pos(0, 64, 0);
    private static final WorldPos FINAL = PathExecutionContractTest.pos(0, 64, 1);
    private static final BlockPos TARGET = new BlockPos(1, 64, 0);

    @Test
    void verifiedStanceRequiresPassableFeetAndHeadStandableGroundLoadedTargetAndReach() {
        Fixture f = new Fixture(START, TARGET, 7L);
        StandingVerifier verifier = new StandingVerifier();
        WorldSnapshot good = f.buildSnapshot(FINAL, TARGET, 7L, 2L);
        NavigationRequest request = f.request("verify", 1L, PathExecutionContractTest.policy(2, 40, 1.5d));
        Path path = f.planningPath("nav:verify:1", 1L, 7L, f.nodes(), f.standingSpot(FINAL));
        StandingVerifier.Verdict verdict = verifier.verify(good, request, path, f.config);
        assertTrue(verdict.verified(), verdict.code() + ":" + verdict.reason());
        assertEquals("", verdict.code());
        assertEquals("verified", verdict.reason());

        StandingVerifier.Verdict wrongFeet = verifier.verify(good, request,
                f.planningPath("nav:wrong:1", 1L, 7L, f.nodes(), f.standingSpot(START)), f.config);
        assertFalse(wrongFeet.verified());
        assertEquals(PathExecutionDiagnostics.STANDING_UNVERIFIED, wrongFeet.code());
        assertEquals("not-at-standing", wrongFeet.reason());

        Path badReach = f.planningPath("nav:reach:1", 1L, 7L, f.nodes(),
                new StandingSpot(FINAL, BlockFace.EAST, f.target.pos().pos().x() + 0.5d,
                        f.target.pos().pos().y() + 0.5d, f.target.pos().pos().z() + 0.5d, 0.1d, 0.0d));
        StandingVerifier.Verdict reach = verifier.verify(good, request, badReach, f.config);
        assertFalse(reach.verified());
        assertEquals("reach-invalid", reach.reason());
    }

    @Test
    void unknownUnsafeBlocksAndMissingTargetFailClosedWith002Or003() {
        Fixture f = new Fixture(START, TARGET, 7L);
        StandingVerifier verifier = new StandingVerifier();
        NavigationRequest request = f.request("stance", 1L, PathExecutionContractTest.policy(2, 40, 1.5d));
        Path path = f.planningPath("nav:stance:1", 1L, 7L, f.nodes(), f.standingSpot(FINAL));

        Map<BlockPos, BlockView> blocks = f.blocks(FINAL, TARGET, 7L, 2L);
        blocks.remove(new BlockPos(0, 65, 1)); // head cell unknown in snapshot
        WorldSnapshot missingHead = f.snapshot(FINAL, 7L, 2L, new ArrayList<>(blocks.values()));
        StandingVerifier.Verdict unknown = verifier.verify(missingHead, request, path, f.config);
        assertFalse(unknown.verified());
        assertEquals(PathExecutionDiagnostics.STANDING_UNVERIFIED, unknown.code());
        assertEquals("stance-unknown", unknown.reason());

        f.moveFeetWithObstacle(FINAL, new BlockPos(0, 65, 1), 2L); // non-passable head block
        StandingVerifier.Verdict head = verifier.verify(f.current, request, path, f.config);
        assertFalse(head.verified());
        assertEquals("stance-unsafe", head.reason());

        Fixture ground = new Fixture(START, TARGET, 7L);
        ground.moveFeetWithObstacle(FINAL, new BlockPos(0, 63, 1), 2L); // not standable support
        StandingVerifier.Verdict support = verifier.verify(ground.current, request, path, ground.config);
        assertFalse(support.verified());
        assertEquals("stance-unsafe", support.reason());

        Fixture absent = new Fixture(START, TARGET, 7L);
        absent.moveFeetWithoutTarget(FINAL, 2L);
        StandingVerifier.Verdict noTarget = verifier.verify(absent.current, request, path, absent.config);
        assertFalse(noTarget.verified());
        assertEquals(PathExecutionDiagnostics.NO_STANDING, noTarget.code());
        assertEquals("target-missing", noTarget.reason());
    }

    @Test
    void sightObstacleAndStaleSnapshotAreRejectedNotTreatedAsStanding() {
        Fixture f = new Fixture(START, TARGET, 7L);
        StandingVerifier verifier = new StandingVerifier();
        NavigationRequest request = f.request("los", 1L, PathExecutionContractTest.policy(2, 40, 1.5d));
        Path path = f.planningPath("nav:los:1", 1L, 7L, f.nodes(), f.standingSpot(FINAL));
        Map<BlockPos, BlockView> blocks = f.blocks(FINAL, TARGET, 7L, 2L);
        BlockPos blocked = new BlockPos(1, 65, 0); // ray sample between eye and target
        blocks.put(blocked, f.block(blocked, "test:glass", true, false, false, true));
        WorldSnapshot obstacle = f.snapshot(FINAL, 7L, 2L, new ArrayList<>(blocks.values()));
        StandingVerifier.Verdict sight = verifier.verify(obstacle, request, path, f.config);
        assertFalse(sight.verified());
        assertEquals(PathExecutionDiagnostics.STANDING_UNVERIFIED, sight.code());
        assertEquals("los-blocked", sight.reason());

        WorldSnapshot stale = f.buildSnapshot(FINAL, TARGET, 8L, 2L);
        StandingVerifier.Verdict staleVerdict = verifier.verify(stale, request, path, f.config);
        assertFalse(staleVerdict.verified());
        assertEquals(PathExecutionDiagnostics.STALE, staleVerdict.code());
        assertEquals("stale-snapshot", staleVerdict.reason());
    }

    @Test
    void executorReachesFinalNodeButFails003WhenStandingUnsafeNeverAtStanding() {
        Fixture f = new Fixture(START, TARGET, 7L);
        f.acquire();
        Path path = f.planningPath("nav:unverified:1", 1L, 7L, f.nodes(), f.standingSpot(FINAL));
        PathHandle handle = f.service.start(f.request("unverified", 1L,
                PathExecutionContractTest.policy(2, 40, 1.5d)), path);
        handle.tick();
        assertEquals(NavigationStatus.MOVING, handle.status());
        f.moveFeetWithObstacle(FINAL, new BlockPos(0, 65, 1), 2L); // head collision on arrival pose
        handle.tick();
        assertEquals(NavigationStatus.FAILED, handle.status());
        assertEquals(PathExecutionDiagnostics.STANDING_UNVERIFIED, handle.currentPath().diagnosticCode());
        assertFalse(handle.status() == NavigationStatus.AT_STANDING);
        assertTrue(f.input.releaseAllReasons.contains("failed"));
        assertTrue(f.diagnostics.entries().stream().anyMatch(e -> e.code().equals("RTS-INT-003")
                && e.reason().equals("stance-unsafe")));
        int events = f.input.events.size();
        handle.tick();
        assertEquals(events, f.input.events.size());
    }
}
