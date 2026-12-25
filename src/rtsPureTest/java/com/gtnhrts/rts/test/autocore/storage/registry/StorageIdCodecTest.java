package com.gtnhrts.rts.test.autocore.storage.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.autocore.storage.registry.StorageAccessMode;
import com.gtnhrts.rts.autocore.storage.registry.StorageCandidate;
import com.gtnhrts.rts.autocore.storage.registry.StorageCapability;
import com.gtnhrts.rts.autocore.storage.registry.StorageCategory;
import com.gtnhrts.rts.autocore.storage.registry.StorageIdCodec;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class StorageIdCodecTest {

    static final String SCOPE = "scope:test:opaque-01";
    static final BlockPos POS = new BlockPos(12, 64, -3);

    static StorageCandidate candidate(BlockPos anchor, String provider) {
        return new StorageCandidate(anchor, List.of(anchor), StorageCategory.CONTAINER, provider,
                Source.CONTAINER, Confidence.OBSERVED, StorageAccessMode.READ_WRITE,
                Set.of(StorageCapability.READ), null, null, 100L);
    }

    @Test
    void blockIdsAreOpaqueStableSha256PrefixesWithFixedWidth() {
        StorageId a = StorageIdCodec.forBlock(SCOPE, 0, candidate(POS, "vanilla.chest"));
        StorageId b = StorageIdCodec.forBlock(SCOPE, 0, candidate(POS, "vanilla.chest"));
        assertEquals(a, b);
        assertTrue(a.value().matches("st1:[0-9a-f]{32}"), a.value());
        assertEquals(36, a.value().length());
        assertFalse(a.value().contains("12"));
        assertFalse(a.value().contains(SCOPE));
        assertFalse(a.value().contains("vanilla"));
    }

    @Test
    void everyIdentityComponentParticipatesInBlockId() {
        StorageId base = StorageIdCodec.forBlock(SCOPE, 0, candidate(POS, "vanilla.chest"));
        assertNotEquals(base, StorageIdCodec.forBlock(SCOPE + "x", 0, candidate(POS, "vanilla.chest")));
        assertNotEquals(base, StorageIdCodec.forBlock(SCOPE, 1, candidate(POS, "vanilla.chest")));
        assertNotEquals(base, StorageIdCodec.forBlock(SCOPE, 0, candidate(new BlockPos(13, 64, -3), "vanilla.chest")));
        assertNotEquals(base, StorageIdCodec.forBlock(SCOPE, 0, candidate(POS, "drawer.chest")));
        assertNotEquals(base, StorageIdCodec.forNetwork(SCOPE, 0, POS, "vanilla.chest", "net"));
        assertEquals(StorageIdCodec.forBlock(SCOPE, 0, candidate(POS, "vanilla.chest")),
                StorageIdCodec.forBlock(SCOPE, 0, candidate(POS, "vanilla.chest")));
    }

    @Test
    void networkIdsRequireAndBindNetworkKeyWithoutLeakingIt() {
        StorageId first = StorageIdCodec.forNetwork(SCOPE, 3, POS, "ae2.terminal", "freq:alpha");
        assertEquals(first, StorageIdCodec.forNetwork(SCOPE, 3, POS, "ae2.terminal", "freq:alpha"));
        assertNotEquals(first, StorageIdCodec.forNetwork(SCOPE, 3, POS, "ae2.terminal", "freq:beta"));
        assertNotEquals(first, StorageIdCodec.forNetwork(SCOPE, 3, POS, "lp.request_table", "freq:alpha"));
        assertFalse(first.value().contains("freq"));
        assertThrows(IllegalArgumentException.class, () -> StorageIdCodec.forNetwork(SCOPE, 0, POS, "ae2.terminal", ""));
        assertThrows(IllegalArgumentException.class, () -> StorageIdCodec.forNetwork(SCOPE, 0, POS, "ae2.terminal", null));
        assertThrows(IllegalArgumentException.class, () -> StorageIdCodec.forNetwork(SCOPE, 0, POS, "ae2.terminal", " "));
    }

    @Test
    void playerInventoryIdsBindScopeDimensionAndUuid() {
        UUID player = UUID.fromString("12345678-1234-1234-1234-123456789abc");
        StorageId first = StorageIdCodec.forPlayerInventory(SCOPE, 0, player);
        assertEquals(first, StorageIdCodec.forPlayerInventory(SCOPE, 0, player));
        assertTrue(first.value().matches("st1:[0-9a-f]{32}"));
        assertNotEquals(first, StorageIdCodec.forPlayerInventory(SCOPE + "2", 0, player));
        assertNotEquals(first, StorageIdCodec.forPlayerInventory(SCOPE, 1, player));
        assertNotEquals(first, StorageIdCodec.forPlayerInventory(SCOPE, 0, UUID.randomUUID()));
        assertNotEquals(first, StorageIdCodec.forBlock(SCOPE, 0, candidate(POS, "player.inventory")));
    }

    @Test
    void invalidInputsAreRejectedByProgrammingContract() {
        assertThrows(IllegalArgumentException.class, () -> StorageIdCodec.forBlock(" ", 0, candidate(POS, "x")));
        assertThrows(IllegalArgumentException.class, () -> StorageIdCodec.forBlock(SCOPE, 0, candidate(POS, "")));
        assertThrows(NullPointerException.class, () -> StorageIdCodec.forBlock(SCOPE, 0, null));
        assertThrows(NullPointerException.class, () -> StorageIdCodec.forPlayerInventory(SCOPE, 0, null));
        assertThrows(IllegalArgumentException.class,
                () -> new StorageCandidate(POS, List.of(), StorageCategory.CONTAINER, "x", Source.CONTAINER,
                        Confidence.OBSERVED, StorageAccessMode.READ_ONLY, Set.of(), null, null, 0L));
        assertThrows(IllegalArgumentException.class,
                () -> new StorageCandidate(POS, List.of(new BlockPos(1, 2, 3)), StorageCategory.CONTAINER, "x",
                        Source.CONTAINER, Confidence.OBSERVED, StorageAccessMode.READ_ONLY, Set.of(), null, null, 0L));
        assertEquals("st1:", StorageIdCodec.forBlock(SCOPE, 0, candidate(POS, "x")).value().substring(0, 4));
    }
}
