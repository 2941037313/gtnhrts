package com.gtnhrts.building.topdown.client.screen.blueprint;

import com.gtnhrts.building.projection.BlueprintSetup;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BlueprintSetupTest {
    private static NBTTagCompound machine() {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setBoolean("rtsConfig", true);
        tag.setInteger("rtsCircuit", 24);
        tag.setInteger("mMainFacing", ForgeDirection.NORTH.ordinal());
        tag.setInteger("mFacing", ForgeDirection.WEST.ordinal());
        tag.setBoolean("mFluidTransfer", true);
        tag.setBoolean("mItemTransfer", false);
        return tag;
    }

    @Test
    void outputAndFrontRotateIndependentlyOfEachOther() {
        NBTTagCompound tag = machine();
        tag.setBoolean("rtsWorking", false);
        tag.setBoolean("rtsMuffled", true);
        BlueprintSetup setup = BlueprintPlacementSession.readSetup(tag, 1, 0, 0);
        assertEquals(ForgeDirection.EAST, BlueprintPlacementSession.machineFacing(tag, ForgeDirection.DOWN, 1, 0, 0));
        assertEquals(ForgeDirection.NORTH, setup.outputFacing);
        assertEquals(24, setup.circuit);
        assertTrue(setup.fluids);
        assertFalse(setup.items);
        assertEquals(Boolean.FALSE, setup.working);
        assertEquals(Boolean.TRUE, setup.muffled);
    }

    @Test
    void legacyBlueprintsLeaveUnspecifiedControlsAlone() {
        NBTTagCompound tag = machine();
        tag.setInteger("rtsCircuit", 0);
        tag.setInteger("mFacing", ForgeDirection.SOUTH.ordinal());
        BlueprintSetup setup = BlueprintPlacementSession.readSetup(tag, 0, 0, 0);
        assertEquals(-1, setup.circuit);
        assertNull(setup.working);
        assertNull(setup.muffled);
        tag.removeTag("rtsConfig");
        assertNull(BlueprintPlacementSession.readSetup(tag, 0, 0, 0));
    }

    @Test
    void invalidCircuitOrUnsupportedMachineOrientationRejectsSetup() {
        NBTTagCompound tag = machine();
        for (int invalid : new int[]{-1, 25}) {
            tag.setInteger("rtsCircuit", invalid);
            assertThrows(IllegalArgumentException.class, () -> BlueprintPlacementSession.readSetup(tag, 0, 0, 0));
        }
        tag.setInteger("rtsCircuit", 1);
        assertThrows(IllegalArgumentException.class, () -> BlueprintPlacementSession.readSetup(tag, 0, 1, 0));
        tag.setInteger("mFacing", ForgeDirection.NORTH.ordinal());
        assertThrows(IllegalArgumentException.class, () -> BlueprintPlacementSession.readSetup(tag, 0, 0, 0));
    }

    @Test
    void inputBusOnlyRequiresItsCircuitAndOwnFacing() {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setBoolean("rtsConfig", true);
        tag.setBoolean("rtsCircuitOnly", true);
        tag.setInteger("rtsCircuit", 5);
        tag.setInteger("mFacing", ForgeDirection.UP.ordinal());
        BlueprintSetup setup = BlueprintPlacementSession.readSetup(tag, 1, 0, 0);
        assertEquals(ForgeDirection.UNKNOWN, setup.outputFacing);
        assertEquals(ForgeDirection.UP, BlueprintPlacementSession.machineFacing(tag, ForgeDirection.NORTH, 1, 0, 0));
        assertEquals(5, setup.circuit);
    }

    @Test
    void fluidInputMaskRotatesWithConnectedSidesOnly() {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setBoolean("rtsConfig", true);
        tag.setInteger("mConnections", ForgeDirection.NORTH.flag | ForgeDirection.DOWN.flag);
        BlueprintSetup old = BlueprintPlacementSession.readSetup(tag, 1, 0, 0);
        assertEquals(-1, old.disabledInputs);
        tag.setInteger("mDisableInput", ForgeDirection.NORTH.flag | ForgeDirection.UP.flag);
        BlueprintSetup setup = BlueprintPlacementSession.readSetup(tag, 1, 0, 0);
        assertTrue(setup.sides.contains(ForgeDirection.EAST));
        assertTrue(setup.sides.contains(ForgeDirection.DOWN));
        assertEquals(ForgeDirection.EAST.flag, setup.disabledInputs);
        assertFalse(BlueprintSetup.sameSettings(old, setup));
        assertTrue(BlueprintSetup.sameSettings(setup, BlueprintPlacementSession.readSetup(tag, 1, 0, 0)));
        tag.setInteger("mDisableInput", 64);
        assertThrows(IllegalArgumentException.class, () -> BlueprintPlacementSession.readSetup(tag, 0, 0, 0));
    }
}
