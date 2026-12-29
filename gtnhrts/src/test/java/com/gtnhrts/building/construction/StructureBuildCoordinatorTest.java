package com.gtnhrts.building.construction;

import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** S3：StructureLib 自动搭建 owner 协调表（无头纯逻辑）。 */
class StructureBuildCoordinatorTest {
    private static final BlockPos3 POS = new BlockPos3(10, 64, 20);
    private static final BlockPos3 OTHER = new BlockPos3(11, 64, 20);

    @AfterEach
    void reset() {
        StructureBuildCoordinator.resetForTest();
    }

    @Test
    void claimsAreExclusiveAndIdempotentPerOwner() {
        assertFalse(StructureBuildCoordinator.isClaimed(POS));
        assertNull(StructureBuildCoordinator.ownerOf(POS));
        assertTrue(StructureBuildCoordinator.claim(POS, "order-a"));
        assertTrue(StructureBuildCoordinator.isClaimed(POS));
        assertEquals("order-a", StructureBuildCoordinator.ownerOf(POS));
        assertTrue(StructureBuildCoordinator.claim(POS, "order-a"), "same owner re-claim is idempotent");
        assertFalse(StructureBuildCoordinator.claim(POS, "order-b"), "another order must not steal the controller");
        assertEquals("order-a", StructureBuildCoordinator.ownerOf(POS));
        assertTrue(StructureBuildCoordinator.claim(OTHER, "order-b"), "independent controllers do not conflict");
        assertFalse(StructureBuildCoordinator.claim(null, "order-a"));
        assertFalse(StructureBuildCoordinator.claim(POS, null));
        assertFalse(StructureBuildCoordinator.claim(POS, "  "));
    }

    @Test
    void lifecycleFromClaimedToRunningToDone() {
        assertTrue(StructureBuildCoordinator.claim(POS, "order-a"));
        StructureBuildCoordinator.Claim claim = StructureBuildCoordinator.claimOf(POS);
        assertNotNull(claim);
        assertEquals(StructureBuildCoordinator.Phase.CLAIMED, claim.phase());
        assertFalse(StructureBuildCoordinator.start(POS, "order-b"), "only the owner can start");
        assertTrue(StructureBuildCoordinator.start(POS, "order-a"));
        assertEquals(StructureBuildCoordinator.Phase.RUNNING, claim.phase());

        StructureBuildCoordinator.progress(POS, 3, "pass 3");
        StructureBuildCoordinator.progress(POS, 5, "pass 5");
        assertEquals(5, claim.clicks());
        assertEquals("pass 5", claim.message());
        assertEquals(StructureBuildCoordinator.Phase.RUNNING, claim.phase());

        StructureBuildCoordinator.finish(POS, true, "formed", 6);
        assertEquals(StructureBuildCoordinator.Phase.DONE, claim.phase());
        assertEquals(6, claim.clicks());
        assertEquals("formed", claim.message());
        // progress after a terminal result must not resurrect the claim.
        StructureBuildCoordinator.progress(POS, 7, "late");
        assertEquals(StructureBuildCoordinator.Phase.DONE, claim.phase());
        assertEquals(6, claim.clicks());
        assertTrue(StructureBuildCoordinator.isClaimed(POS), "claim remains inspectable until released");
    }

    @Test
    void failedResultKeepsReasonAndCanBeRestartedByTheSameOwner() {
        assertTrue(StructureBuildCoordinator.claim(POS, "order-a"));
        assertTrue(StructureBuildCoordinator.start(POS, "order-a"));
        StructureBuildCoordinator.finish(POS, false, "out of AE2 blocks", 2);
        StructureBuildCoordinator.Claim claim = StructureBuildCoordinator.claimOf(POS);
        assertEquals(StructureBuildCoordinator.Phase.FAILED, claim.phase());
        assertEquals("out of AE2 blocks", claim.message());
        assertEquals(2, claim.clicks());

        assertTrue(StructureBuildCoordinator.start(POS, "order-a"), "owner may retry on the same claim");
        assertEquals(StructureBuildCoordinator.Phase.RUNNING, claim.phase());
        assertEquals("", claim.message());
        assertEquals(0, claim.clicks());

        StructureBuildCoordinator.fail(POS, "manual fail");
        assertEquals(StructureBuildCoordinator.Phase.FAILED, claim.phase());
        assertEquals("manual fail", claim.message());
    }

    @Test
    void releaseRequiresTheOwnerAndUnknownFinishIsIgnored() {
        StructureBuildCoordinator.finish(POS, true, "x", 1);
        StructureBuildCoordinator.progress(POS, 2, "y");
        assertFalse(StructureBuildCoordinator.isClaimed(POS), "no claim -> callbacks are no-ops");

        assertTrue(StructureBuildCoordinator.claim(POS, "order-a"));
        assertFalse(StructureBuildCoordinator.release(POS, "order-b"), "wrong owner cannot release");
        assertTrue(StructureBuildCoordinator.isClaimed(POS));
        assertTrue(StructureBuildCoordinator.release(POS, "order-a"));
        assertFalse(StructureBuildCoordinator.isClaimed(POS));
        assertNull(StructureBuildCoordinator.ownerOf(POS));
        assertFalse(StructureBuildCoordinator.release(POS, "order-a"), "double release is harmless/false");

        // After release another order can claim the same controller.
        assertTrue(StructureBuildCoordinator.claim(POS, "order-c"));
        StructureBuildCoordinator.Claim claim = StructureBuildCoordinator.claimOf(POS);
        assertEquals(StructureBuildCoordinator.Phase.CLAIMED, claim.phase(), "fresh claim starts at CLAIMED");
        assertTrue(claim.isOwnedBy("order-c"));
        assertFalse(claim.isOwnedBy("order-a"));
    }
}
