package com.gtnhrts.building.topdown.client.screen.blueprint;

import com.gtnhrts.building.projection.BlueprintCover;
import com.gtnhrts.building.projection.BlueprintSetup;
import com.gtnhrts.building.topdown.common.blueprint.model.RtsBlueprintBlock;
import com.gtnhrts.building.topdown.platform.math.BlockPos;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.*;

class BlueprintLineTest {
    @Test
    void cutOnlyExternalPipeEdgesAndTheirFlowFlags() {
        NBTTagCompound pipe = new NBTTagCompound();
        pipe.setBoolean("rtsConfig", true);
        pipe.setInteger("mConnections", ForgeDirection.WEST.flag | ForgeDirection.EAST.flag);
        pipe.setInteger("mDisableInput", ForgeDirection.WEST.flag | ForgeDirection.EAST.flag);
        RtsBlueprintBlock center = new RtsBlueprintBlock(BlockPos.ORIGIN, null, pipe);
        RtsBlueprintBlock chest = new RtsBlueprintBlock(new BlockPos(1, 0, 0), null, null);
        BlueprintCaptureSaveJob.trimExternalConnections(Arrays.asList(center, chest));
        assertEquals(ForgeDirection.EAST.flag, pipe.getInteger("mConnections"));
        assertEquals(ForgeDirection.EAST.flag, pipe.getInteger("mDisableInput"));
        BlueprintSetup rotated = BlueprintPlacementSession.readSetup(pipe, 1, 0, 0);
        assertEquals(Collections.singletonList(ForgeDirection.SOUTH), rotated.sides);
        assertEquals(ForgeDirection.SOUTH.flag, rotated.disabledInputs);
        BlueprintCaptureSaveJob.trimExternalConnections(Collections.singletonList(center));
        assertNull(BlueprintPlacementSession.readSetup(pipe, 0, 0, 0));
        assertFalse(pipe.hasKey("mDisableInput"));
    }

    @Test
    void invalidPlateCountAndUnknownSidesRejectWholePlacement() {
        NBTTagCompound tag = new NBTTagCompound();
        NBTTagList covers = new NBTTagList();
        tag.setTag("rtsCovers", covers);
        assertThrows(IllegalArgumentException.class, () -> BlueprintCover.read(tag, UnaryOperator.identity()));
        NBTTagCompound plate = new NBTTagCompound();
        plate.setInteger("side", ForgeDirection.UNKNOWN.ordinal());
        plate.setInteger("meta", 1);
        plate.setTag("settings", new NBTTagCompound());
        covers.appendTag(plate);
        assertThrows(IllegalArgumentException.class, () -> BlueprintPlacementSession.readSetup(tag, 0, 0, 0));
        for (int i = 0; i < 6; i++) covers.appendTag(new NBTTagCompound());
        assertThrows(IllegalArgumentException.class, () -> BlueprintCover.read(tag, UnaryOperator.identity()));
    }

    @Test
    void samePositionCannotReusePendingProjectionWithDifferentSettings() {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setBoolean("rtsConfig", true);
        tag.setBoolean("rtsCircuitOnly", true);
        tag.setInteger("mFacing", 2);
        tag.setInteger("rtsCircuit", 1);
        BlueprintSetup first = BlueprintPlacementSession.readSetup(tag, 0, 0, 0);
        assertTrue(BlueprintSetup.sameSettings(first, BlueprintPlacementSession.readSetup(tag, 0, 0, 0)));
        tag.setInteger("rtsCircuit", 2);
        assertFalse(BlueprintSetup.sameSettings(first, BlueprintPlacementSession.readSetup(tag, 0, 0, 0)));
        assertFalse(BlueprintSetup.sameSettings(first, null));
    }
}
