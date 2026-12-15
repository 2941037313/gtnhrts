package com.gtnhrts.building.topdown.client.screen.blueprint;

import com.gtnhrts.building.topdown.common.blueprint.model.BlueprintFormat;
import com.gtnhrts.building.topdown.common.blueprint.model.RtsBlueprint;
import com.gtnhrts.building.topdown.common.blueprint.model.RtsBlueprintBlock;
import com.gtnhrts.building.topdown.platform.math.Vec3i;
import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class BlueprintMaterialTest {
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
    void materialsMissingFromOlderFilesAreCountedButNeverPlaceable() {
        RtsBlueprintBlock casing = new RtsBlueprintBlock(null, null, null, "gregtech:gt.blockcasings");
        RtsBlueprint blueprint = RtsBlueprint.create("高炉", "高炉.nbt", BlueprintFormat.VANILLA_NBT,
                new Vec3i(2, 1, 1), Arrays.asList(casing, casing));
        BlueprintEntry entry = BlueprintEntry.from(null, "高炉.nbt", blueprint, "");
        assertEquals(1, entry.materials().size());
        BlueprintMaterial material = entry.materials().get(0);
        assertEquals(2, material.count());
        assertTrue(material.isMissing());
        assertNull(material.preview());
        assertTrue(entry.previewItems().isEmpty());
        BuildStats stats = BlueprintMaterialInspector.evaluate(entry, null, null);
        assertEquals(2, stats.total());
        assertEquals(0, stats.percent());
        assertEquals(1, stats.missingBlockTypes());
    }

    @Test
    void unresolvedItemNamesKeepTheirExactIdentifier() {
        String id = "gregtech:gt.blockmachines@422";
        assertEquals(id, BlueprintMaterial.displayNameOrId(".name", id));
        assertEquals(id, BlueprintMaterial.displayNameOrId("tile.gt.blockmachines.name", id));
        assertEquals("机器", BlueprintMaterial.displayNameOrId("机器", id));
    }
}
