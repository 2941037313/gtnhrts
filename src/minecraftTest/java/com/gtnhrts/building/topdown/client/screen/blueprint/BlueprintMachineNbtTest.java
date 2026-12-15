package com.gtnhrts.building.topdown.client.screen.blueprint;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BlueprintMachineNbtTest {
    @Test
    void machineIdUsesTileDataInsteadOfWorldMetadata() {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setInteger("meta", 1);
        assertEquals(-1, BlueprintMaterial.machineId(tag));
        tag.setInteger("mID", 422);
        assertEquals(422, BlueprintMaterial.machineId(tag));
        tag.setShort("mID", (short) 532);
        assertEquals(532, BlueprintMaterial.machineId(tag));
    }

    @Test
    void invalidMachineIdDoesNotBecomeDefaultMachine() {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setString("mID", "422");
        assertEquals(-1, BlueprintMaterial.machineId(tag));
        for (int invalid : new int[] {0, -1, 32767, 65536 + 422}) {
            tag.setInteger("mID", invalid);
            assertEquals(-1, BlueprintMaterial.machineId(tag));
        }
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

    @Test
    void machineCapturePreservesIdentityWithoutCopyingStoredResources() {
        NBTTagCompound source = new NBTTagCompound();
        source.setInteger("mID", 532);
        source.setShort("mFacing", (short) 4);
        source.setString("mOwnerName", "test");
        source.setLong("mStoredEnergy", 2048L);
        source.setTag("Items", new NBTTagCompound());
        NBTTagCompound result = BlueprintCaptureSaveJob.machineIdentity(source);
        assertEquals(532, result.getInteger("mID"));
        assertEquals(4, result.getShort("mFacing"));
        assertFalse(result.hasKey("mOwnerName"));
        assertFalse(result.hasKey("mStoredEnergy"));
        assertFalse(result.hasKey("Items"));
        assertTrue(source.hasKey("Items"));
    }
}
