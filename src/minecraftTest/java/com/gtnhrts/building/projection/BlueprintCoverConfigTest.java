package com.gtnhrts.building.projection;

import com.gtnhrts.building.projection.BlueprintCoverConfig.Kind;
import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.api.Test;

import static com.gtnhrts.building.projection.BlueprintCoverConfig.validateSettings;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BlueprintCoverConfigTest {
    @Test
    void anUnreadFilterIsNotAnEmptyFilter() {
        NBTTagCompound settings = new NBTTagCompound();
        assertDoesNotThrow(() -> validateSettings(Kind.PLAIN, false, settings));
        assertThrows(IllegalArgumentException.class, () -> validateSettings(Kind.ITEM_FILTER, true, settings));
        settings.setInteger("tick", 0);
        settings.setString("filter", "WHITELIST");
        settings.setString("item", "");
        settings.setInteger("meta", 0);
        assertDoesNotThrow(() -> validateSettings(Kind.ITEM_FILTER, true, settings));
        settings.setString("filter", "BLACKLIST");
        assertDoesNotThrow(() -> validateSettings(Kind.ITEM_FILTER, true, settings));
        settings.setTag("Items", new NBTTagCompound());
        assertThrows(IllegalArgumentException.class, () -> validateSettings(Kind.ITEM_FILTER, true, settings));
    }

    @Test
    void fluidDirectionAndReverseFlowAreIndependent() {
        NBTTagCompound settings = new NBTTagCompound();
        settings.setString("direction", "OUTPUT");
        settings.setString("block", "ALLOW");
        settings.setString("filter", "BLACKLIST");
        settings.setString("fluid", "");
        assertDoesNotThrow(() -> validateSettings(Kind.FLUID_FILTER, false, settings));
        settings.setString("direction", "INPUT");
        settings.setString("block", "BLOCK");
        settings.setString("filter", "WHITELIST");
        assertDoesNotThrow(() -> validateSettings(Kind.FLUID_FILTER, false, settings));
        settings.setString("direction", "IMPORT");
        assertThrows(IllegalArgumentException.class, () -> validateSettings(Kind.FLUID_FILTER, false, settings));
    }

    @Test
    void conveyorSettingsRequireTheCorrectModeAndValidTiming() {
        NBTTagCompound settings = new NBTTagCompound();
        settings.setString("direction", "IMPORT");
        settings.setString("condition", "INVERTED");
        settings.setString("block", "BLOCK");
        settings.setInteger("tick", 1200);
        assertDoesNotThrow(() -> validateSettings(Kind.TRANSFER, true, settings));
        settings.setInteger("tick", 1201);
        assertThrows(IllegalArgumentException.class, () -> validateSettings(Kind.TRANSFER, true, settings));
        settings.setInteger("tick", 0);
        settings.removeTag("condition");
        assertThrows(IllegalArgumentException.class, () -> validateSettings(Kind.TRANSFER, true, settings));
    }

    @Test
    void armUsesMinusOneForAnySlotAndRequiresExplicitDirection() {
        NBTTagCompound settings = new NBTTagCompound();
        settings.setInteger("tick", 0);
        settings.setInteger("internal", -1);
        settings.setInteger("external", 0);
        assertThrows(IllegalArgumentException.class, () -> validateSettings(Kind.ARM, true, settings));
        settings.setBoolean("export", true);
        assertDoesNotThrow(() -> validateSettings(Kind.ARM, true, settings));
        settings.setInteger("external", -2);
        assertThrows(IllegalArgumentException.class, () -> validateSettings(Kind.ARM, true, settings));
    }

    @Test
    void shutterAndControllerHaveDistinctSettings() {
        NBTTagCompound shutter = new NBTTagCompound();
        shutter.setString("mode", "ONLY_OUTPUT");
        assertDoesNotThrow(() -> validateSettings(Kind.SHUTTER, false, shutter));
        assertThrows(IllegalArgumentException.class, () -> validateSettings(Kind.CONTROLLER, true, shutter));
        NBTTagCompound controller = new NBTTagCompound();
        controller.setString("condition", "ENABLE_WITH_REDSTONE");
        controller.setInteger("tick", 0);
        controller.setBoolean("safe", true);
        assertDoesNotThrow(() -> validateSettings(Kind.CONTROLLER, true, controller));
        controller.setByte("safe", (byte) 2);
        assertThrows(IllegalArgumentException.class, () -> validateSettings(Kind.CONTROLLER, true, controller));
    }
}
