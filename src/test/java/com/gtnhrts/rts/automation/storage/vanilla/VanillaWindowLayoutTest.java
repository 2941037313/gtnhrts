package com.gtnhrts.rts.automation.storage.vanilla;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.interact.SlotRole;
import com.gtnhrts.rts.api.resource.ResourceKind;
import com.gtnhrts.rts.api.storage.StorageId;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class VanillaWindowLayoutTest {

    @Test
    void digestFixedVectorsAreStableLowerHex16() {
        assertEquals("8d03fd38176390ee", VanillaSlotLayouts.expectedLayoutDigest(VanillaKind.CHEST));
        assertEquals("90b5ea8f62f12577", VanillaSlotLayouts.expectedLayoutDigest(VanillaKind.TRAPPED_CHEST));
        assertEquals("3dcee54fc0dff391", VanillaSlotLayouts.expectedLayoutDigest(VanillaKind.DOUBLE_CHEST));
        assertEquals("738849ef9ab007d8", VanillaSlotLayouts.expectedLayoutDigest(VanillaKind.HOPPER));
        assertEquals("cb9be88486449ebb", VanillaSlotLayouts.expectedLayoutDigest(VanillaKind.FURNACE));
        assertEquals("519ac56f9e56e59c", VanillaSlotLayouts.expectedLayoutDigest(VanillaKind.PLAYER));
        // W1a additive window kind: existing six vectors above stay unchanged on purpose.
        assertEquals("723e737e3b457b99", VanillaSlotLayouts.expectedLayoutDigest(VanillaKind.CRAFTING_TABLE));
        for (VanillaKind kind : VanillaKind.values()) {
            String digest = VanillaSlotLayouts.expectedLayoutDigest(kind);
            assertTrue(digest.matches("[0-9a-f]{16}"), digest);
            assertEquals(digest, VanillaSlotLayouts.layout(kind).layoutDigest());
            assertEquals(digest, VanillaSlotLayouts.expectedLayoutDigest(kind));
        }
        assertEquals(7, java.util.Arrays.stream(VanillaKind.values())
                .map(VanillaSlotLayouts::expectedLayoutDigest).distinct().count());
    }

    @Test
    void chestAndTrappedHave27ContainerSlotsThenMainThenHotbarIn63WindowSlots() {
        for (VanillaKind kind : List.of(VanillaKind.CHEST, VanillaKind.TRAPPED_CHEST)) {
            VanillaSlotLayouts.VanillaLayout layout = VanillaSlotLayouts.layout(kind);
            assertEquals(63, layout.windowSlotCount());
            assertEquals(63, layout.specs().size());
            for (int i = 0; i < 27; i++) assertEquals(SlotRole.NORMAL, layout.specs().get(i).role());
            for (int i = 27; i < 54; i++) assertEquals(SlotRole.PLAYER, layout.specs().get(i).role());
            for (int i = 54; i < 63; i++) assertEquals(SlotRole.HOTBAR, layout.specs().get(i).role());
            assertEquals(63, layout.storageToWindow().size());
            for (int i = 0; i < 63; i++) assertEquals(i, layout.storageToWindow().get(i));
        }
        assertEquals(VanillaKind.CHEST.windowSlots(), VanillaSlotLayouts.layout(VanillaKind.CHEST).windowSlotCount());
        assertNotEquals(VanillaSlotLayouts.layout(VanillaKind.CHEST).layoutDigest(),
                VanillaSlotLayouts.layout(VanillaKind.TRAPPED_CHEST).layoutDigest());
    }

    @Test
    void doubleChestHas54ContainerThen27MainThen9HotbarAnd90IdentityMappings() {
        VanillaSlotLayouts.VanillaLayout layout = VanillaSlotLayouts.layout(VanillaKind.DOUBLE_CHEST);
        assertEquals(90, layout.windowSlotCount());
        assertEquals(90, layout.specs().size());
        for (int i = 0; i < 54; i++) assertEquals(SlotRole.NORMAL, layout.specs().get(i).role());
        for (int i = 54; i < 81; i++) assertEquals(SlotRole.PLAYER, layout.specs().get(i).role());
        for (int i = 81; i < 90; i++) assertEquals(SlotRole.HOTBAR, layout.specs().get(i).role());
        assertEquals(90, layout.storageToWindow().size());
        for (int i = 0; i < 90; i++) assertEquals(i, layout.storageToWindow().get(i));
        assertEquals(List.of(54, 81), List.of(layout.specs().get(54).index(), layout.specs().get(81).index()));
    }

    @Test
    void hopperAndFurnaceMappingsAreExactAndFurnaceOutputCannotBeInsertTarget() {
        VanillaSlotLayouts.VanillaLayout hopper = VanillaSlotLayouts.layout(VanillaKind.HOPPER);
        assertEquals(41, hopper.windowSlotCount());
        for (int i = 0; i < 5; i++) assertEquals(SlotRole.NORMAL, hopper.specs().get(i).role());
        for (int i = 5; i < 32; i++) assertEquals(SlotRole.PLAYER, hopper.specs().get(i).role());
        for (int i = 32; i < 41; i++) assertEquals(SlotRole.HOTBAR, hopper.specs().get(i).role());
        assertEquals(41, hopper.storageToWindow().size());
        VanillaSlotLayouts.VanillaLayout furnace = VanillaSlotLayouts.layout(VanillaKind.FURNACE);
        assertEquals(39, furnace.windowSlotCount());
        assertEquals(SlotRole.NORMAL, furnace.specs().get(0).role());
        assertEquals(SlotRole.NORMAL, furnace.specs().get(1).role());
        assertEquals(SlotRole.OUTPUT, furnace.specs().get(2).role());
        for (int i = 3; i < 30; i++) assertEquals(SlotRole.PLAYER, furnace.specs().get(i).role());
        for (int i = 30; i < 39; i++) assertEquals(SlotRole.HOTBAR, furnace.specs().get(i).role());
        for (VanillaSlotLayouts.VanillaSlotSpec spec : VanillaSlotLayouts.specs(VanillaKind.FURNACE)) {
            assertEquals(ResourceKind.ITEM, spec.kind());
            assertEquals(64, spec.capacity());
            assertTrue(spec.canExtract());
            assertEquals(spec.storageIndex() != 2, spec.canInsert());
        }
        for (VanillaKind kind : List.of(VanillaKind.CHEST, VanillaKind.TRAPPED_CHEST,
                VanillaKind.DOUBLE_CHEST, VanillaKind.HOPPER, VanillaKind.FURNACE, VanillaKind.CRAFTING_TABLE)) {
            List<VanillaSlotLayouts.VanillaSlotSpec> specs = VanillaSlotLayouts.specs(kind);
            assertEquals(kind.storageSlots(), specs.size());
            assertEquals(kind.windowSlots() - 36, specs.size());
            for (int i = 0; i < specs.size(); i++) assertEquals(i, specs.get(i).storageIndex());
        }
    }

    @Test
    void craftingTableHas46WindowSlotsWithResultGridPlayerAndHotbarRoles() {
        VanillaSlotLayouts.VanillaLayout layout = VanillaSlotLayouts.layout(VanillaKind.CRAFTING_TABLE);
        assertEquals(46, layout.windowSlotCount());
        assertEquals(46, layout.specs().size());
        assertEquals(SlotRole.OUTPUT, layout.specs().get(0).role());
        for (int i = 1; i <= 9; i++) assertEquals(SlotRole.CRAFT_IN, layout.specs().get(i).role(), "grid slot " + i);
        for (int i = 10; i <= 36; i++) assertEquals(SlotRole.PLAYER, layout.specs().get(i).role(), "main slot " + i);
        for (int i = 37; i <= 45; i++) assertEquals(SlotRole.HOTBAR, layout.specs().get(i).role(), "hotbar slot " + i);
        assertEquals(46, layout.storageToWindow().size());
        for (int i = 0; i < 46; i++) assertEquals(i, layout.storageToWindow().get(i));
        List<VanillaSlotLayouts.VanillaSlotSpec> storage = VanillaSlotLayouts.specs(VanillaKind.CRAFTING_TABLE);
        assertEquals(10, storage.size());
        assertEquals(SlotRole.OUTPUT, storage.get(0).role());
        assertFalse(storage.get(0).canInsert());
        assertTrue(storage.get(0).canExtract());
        for (int i = 1; i < 10; i++) {
            assertEquals(SlotRole.CRAFT_IN, storage.get(i).role());
            assertTrue(storage.get(i).canInsert());
            assertTrue(storage.get(i).canExtract());
        }
    }

    @Test
    void playerOwnStorageHas36RolesButNoClickableWindowMapping() {
        VanillaSlotLayouts.VanillaLayout player = VanillaSlotLayouts.layout(VanillaKind.PLAYER);
        assertEquals(36, player.windowSlotCount());
        assertEquals(36, player.specs().size());
        for (int i = 0; i < 9; i++) assertEquals(SlotRole.HOTBAR, player.specs().get(i).role());
        for (int i = 9; i < 36; i++) assertEquals(SlotRole.PLAYER, player.specs().get(i).role());
        assertTrue(player.storageToWindow().isEmpty());
        List<VanillaSlotLayouts.VanillaSlotSpec> specs = VanillaSlotLayouts.specs(VanillaKind.PLAYER);
        assertEquals(36, specs.size());
        for (int i = 0; i < 36; i++) {
            assertEquals(i < 9 ? SlotRole.HOTBAR : SlotRole.PLAYER, specs.get(i).role());
            assertTrue(specs.get(i).canInsert() && specs.get(i).canExtract());
            assertEquals(64, specs.get(i).capacity());
        }
        assertThrows(UnsupportedOperationException.class, () -> player.storageToWindow().put(0, 0));
        assertThrows(UnsupportedOperationException.class, () -> player.specs().clear());
    }

    @Test
    void layoutsRejectNullAndReturnFreshEqualImmutableValues() {
        assertThrows(IllegalArgumentException.class, () -> VanillaSlotLayouts.layout(null));
        assertThrows(IllegalArgumentException.class, () -> VanillaSlotLayouts.specs(null));
        assertThrows(IllegalArgumentException.class, () -> VanillaSlotLayouts.expectedLayoutDigest(null));
        VanillaSlotLayouts.VanillaLayout first = VanillaSlotLayouts.layout(VanillaKind.CHEST);
        VanillaSlotLayouts.VanillaLayout second = VanillaSlotLayouts.layout(VanillaKind.CHEST);
        assertEquals(first, second);
        assertFalse(first == second);
        assertTrue(first.specs().stream().allMatch(s -> s.maxStack() == 64));
        assertEquals(first.specs().size(), new HashSet<>(first.specs()).size());
        Set<VanillaKind> changed = new HashSet<>(List.of(VanillaKind.values()));
        assertEquals(7, changed.size());
        assertThrows(IllegalArgumentException.class, () -> new VanillaSlotLayouts.VanillaSlotSpec(-1,
                SlotRole.NORMAL, ResourceKind.ITEM, 64, true, true));
        assertThrows(IllegalArgumentException.class, () -> new VanillaSlotLayouts.WindowSlotSpec(0, null, 64));
        assertThrows(IllegalArgumentException.class, () -> new VanillaSlotLayouts.WindowSlotSpec(0, SlotRole.NORMAL, 0));
        assertEquals(SlotRole.OUTPUT, VanillaSlotLayouts.specs(VanillaKind.FURNACE).get(2).role());
    }

    @Test
    void storageIdsAreCanonicalScopedAndRejectTraversalOrWrongPlayerForm() {
        StorageId chest = VanillaStorageIds.encodeBlock("world.p034", VanillaKind.CHEST, 0, 12, 64, -3);
        assertEquals("v1/world.p034/CHEST/0/12/64/-3", chest.value());
        assertTrue(VanillaStorageIds.decode(chest).orElseThrow() instanceof VanillaStorageIds.BlockKey);
        StorageId player = VanillaStorageIds.encodePlayer("world.p034", new java.util.UUID(0L, 9L));
        assertEquals("v1/world.p034/player/00000000-0000-0000-0000-000000000009", player.value());
        assertTrue(VanillaStorageIds.decode(player).orElseThrow() instanceof VanillaStorageIds.PlayerKey);
        for (String bad : List.of("v1/world.p034/CHEST/0/+1/2/3", "v1/world.p034/CHEST/0/01/2/3",
                "v1/world.p034/CHEST/-129/1/2/3", "v1/world.p034/CHEST/0/1/2/3/extra",
                "v1/../CHEST/0/1/2/3", "v1/world.p034/player/00000000-0000-0000-0000-00000000000A")) {
            assertTrue(VanillaStorageIds.decode(new StorageId(bad)).isEmpty(), bad);
        }
        assertThrows(IllegalArgumentException.class, () -> VanillaStorageIds.encodeBlock("bad scope",
                VanillaKind.CHEST, 0, 1, 2, 3));
        assertThrows(IllegalArgumentException.class, () -> VanillaStorageIds.encodeBlock("world.p034",
                VanillaKind.PLAYER, 0, 1, 2, 3));
        assertThrows(IllegalArgumentException.class, () -> VanillaStorageIds.encodePlayer("world.p034", null));
    }
}
