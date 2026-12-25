package com.gtnhrts.rts.automation.storage.vanilla;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.interact.CursorView;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Cursor tests not requiring Minecraft ItemStack initialization. Real ItemStack cursor/player
 * inventory reads remain BLOCKED_MC_TEST_HARNESS; null cursor and player-source failures are safe.
 */
final class VanillaPlayerCursorTest {

    @Test
    void nullCursorIsAlwaysEmptyCanonicalTokenAndZeroCount() {
        VanillaWindowReader reader = new VanillaWindowReader();
        CursorView cursor = reader.readCursor(null);
        assertEquals("", cursor.itemToken());
        assertEquals(0, cursor.count());
        assertEquals(new CursorView("", 0), reader.readCursor(null));
        assertThrows(IllegalArgumentException.class, () -> new CursorView("", -1));
    }

    @Test
    void playerSourceUnavailableReturnsUnknownNotEmptyPlayerSnapshot() {
        VanillaStorageProvider provider = new VanillaStorageProvider((key, tick) -> {
            throw new AssertionError("must not touch containers for player kind");
        }, (id, tick) -> VanillaStorageProvider.PlayerRead.unavailable("RTS-RES-001"),
                new VanillaSnapshotBuilder(), VanillaKind.PLAYER);
        StorageId id = VanillaStorageIds.encodePlayer("world.p034", new UUID(0L, 9L));
        StorageSnapshot snapshot = provider.read(new com.gtnhrts.rts.api.storage.StorageRef(id,
                "vanilla.player"), 50L);
        assertEquals(Confidence.UNKNOWN, snapshot.confidence());
        assertEquals(Source.PLAYER_INVENTORY, snapshot.source());
        assertEquals(java.util.List.of("RTS-RES-001"), snapshot.diagnosticCodes());
        assertTrue(snapshot.entries().isEmpty());
        assertEquals(50L, snapshot.observedAt());
        assertEquals(1L, snapshot.revision());
    }

    @Test
    void playerSlotsNullInventoryOrCursorNeverInventSlotsOrTreatCursorAsStored() {
        VanillaWindowReader reader = new VanillaWindowReader();
        IllegalStateException missing = assertThrows(IllegalStateException.class,
                () -> reader.readPlayerSlots(null, null, 1L));
        assertEquals("RTS-RES-001", missing.getMessage());
        IllegalStateException negativeTick = assertThrows(IllegalStateException.class,
                () -> reader.readPlayerSlots(null, null, -1L));
        assertEquals("RTS-RES-015", negativeTick.getMessage());
        assertThrows(IllegalArgumentException.class, () -> reader.readContainer(null, VanillaKind.CHEST, 1L));
        assertThrows(IllegalArgumentException.class, () -> reader.readContainer(null, null, 1L));
        assertEquals(java.util.List.of(), reader.readContainer(null == null ? new FakeContainer() : null,
                VanillaKind.PLAYER, 1L).slots());
    }

    /** Container with no slots is sufficient to prove PLAYER kind exposes no clickable window. */
    private static final class FakeContainer extends net.minecraft.inventory.Container {
        @Override
        public boolean canInteractWith(net.minecraft.entity.player.EntityPlayer player) {
            return false;
        }
    }
}
