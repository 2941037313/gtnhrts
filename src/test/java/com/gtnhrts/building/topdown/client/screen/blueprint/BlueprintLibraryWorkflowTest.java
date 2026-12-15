package com.gtnhrts.building.topdown.client.screen.blueprint;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.Test;

import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BlueprintLibraryWorkflowTest {
    @Test
    void staleScanCannotBringBackDeletedEntry() {
        BlueprintLibraryRepository repo = new BlueprintLibraryRepository();
        BlueprintEntry a = BlueprintEntry.error(Paths.get("a.nbt"), "a.nbt", "invalid");
        assertTrue(repo.publish(repo.copyEntries(), Collections.singletonList(a)));
        List<BlueprintEntry> snapshot = repo.copyEntries();
        repo.remove(a);
        assertFalse(repo.publish(snapshot, snapshot));
        assertTrue(repo.isEmpty());
        assertEquals(1, snapshot.size());
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
    }

    @Test
    void placeholderCannotPinOrReportASuccessfulRotation() {
        BlueprintEntry invalid = BlueprintEntry.error(Paths.get("bad.nbt"), "bad.nbt", "invalid");
        BlueprintPlacementSession session = new BlueprintPlacementSession(
                () -> invalid, (status, key, detail) -> {});
        assertFalse(session.hasSelection());
        assertFalse(session.rotateY(1));
        assertFalse(session.confirmPinnedPreview());
        assertEquals(0, session.yRotationSteps());
    }

    @Test
    void machineFrontRotatesWithTheBuilding() {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setByte("mFacing", (byte) ForgeDirection.NORTH.ordinal());
        assertEquals(ForgeDirection.EAST, BlueprintPlacementSession.machineFacing(tag, ForgeDirection.UP, 1, 0, 0));
        assertEquals(ForgeDirection.WEST, BlueprintPlacementSession.machineFacing(tag, ForgeDirection.UP, -1, 0, 0));
        assertEquals(ForgeDirection.NORTH, BlueprintPlacementSession.machineFacing(tag, ForgeDirection.UP, 4, 0, 0));
    }

    @Test
    void unknownFrontDoesNotInventAnOrientation() {
        NBTTagCompound tag = new NBTTagCompound();
        assertEquals(ForgeDirection.SOUTH, BlueprintPlacementSession.machineFacing(tag, ForgeDirection.SOUTH, 1, 0, 0));
        tag.setInteger("mFacing", -1);
        assertEquals(ForgeDirection.SOUTH, BlueprintPlacementSession.machineFacing(tag, ForgeDirection.SOUTH, 1, 0, 0));
    }
}
