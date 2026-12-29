package com.gtnhrts.building.topdown.common.blueprint.io;

import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BlueprintMetadataTest {
    private static final String CASING = "gregtech:gt.blockcasings4";

    @Test
    void readsStringAndNumericMetadataWithoutConfusingMachineId() {
        NBTTagCompound tag = new NBTTagCompound();
        NBTTagCompound properties = new NBTTagCompound();
        tag.setTag("Properties", properties);
        properties.setString("meta", "1");
        tag.setInteger("mID", 532);
        assertEquals(1, BlueprintNbtCompat.readMetadata(tag, "gregtech:gt.blockmachines"));
        properties.setByte("meta", (byte) 15);
        assertEquals(15, BlueprintNbtCompat.readMetadata(tag, CASING));
    }

    @Test
    void distinguishesMissingAndExplicitZeroForCasings() {
        NBTTagCompound tag = new NBTTagCompound();
        assertEquals(0, BlueprintNbtCompat.readMetadata(tag, "minecraft:stone"));
        assertEquals(-1, BlueprintNbtCompat.readMetadata(tag, CASING));
        tag.setInteger("meta", 0);
        assertEquals(0, BlueprintNbtCompat.readMetadata(tag, CASING));
        tag.setInteger("meta", 16);
        assertEquals(-1, BlueprintNbtCompat.readMetadata(tag, CASING));
        tag.setString("meta", "bad");
        assertEquals(-1, BlueprintNbtCompat.readMetadata(tag, CASING));
    }
}
