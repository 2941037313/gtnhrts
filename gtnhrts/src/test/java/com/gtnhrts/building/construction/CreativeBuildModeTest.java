package com.gtnhrts.building.construction;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S6 创造模式免材料建造：纯逻辑门槛（只在创造能力 + 创造 GameType + 配置开关同时为真时生效）
 * 与创造物品栏槽位编号（36..44 = 快捷栏 0..8，与 vanilla C10 槽位口径一致）。
 */
class CreativeBuildModeTest {
    @Test
    void freeBuildOnlyAppliesWhenBothFlagsSayCreativeAndTheToggleIsOn() {
        assertTrue(CreativeBuildMode.shouldApply(true, true, true));
        assertFalse(CreativeBuildMode.shouldApply(false, true, true), "survival player never gets free build");
        assertFalse(CreativeBuildMode.shouldApply(true, false, true),
                "playerController GameType not creative must veto even if capabilities look creative");
        assertFalse(CreativeBuildMode.shouldApply(true, true, false), "config toggle off must veto");
        assertFalse(CreativeBuildMode.shouldApply(false, false, true));
        assertFalse(CreativeBuildMode.shouldApply(false, true, false));
        assertFalse(CreativeBuildMode.shouldApply(true, false, false));
        assertFalse(CreativeBuildMode.shouldApply(false, false, false));
    }

    @Test
    void creativeHotbarSlotsMapToVanillaContainerSlots36Through44() {
        assertEquals(36, CreativeBuildMode.CREATIVE_HOTBAR_CONTAINER_BASE);
        assertEquals(9, CreativeBuildMode.HOTBAR_SIZE);
        assertEquals(36, CreativeBuildMode.creativeContainerSlot(0));
        assertEquals(44, CreativeBuildMode.creativeContainerSlot(8));
        for (int i = 0; i < CreativeBuildMode.HOTBAR_SIZE; i++) {
            assertEquals(36 + i, CreativeBuildMode.creativeContainerSlot(i));
        }
    }

    @Test
    void nullProjectionHasNoPrototypeAndCannotBeBorrowedHeadless() {
        assertNull(CreativeBuildMode.prototypeFor(null));
        assertNull(CreativeBuildMode.borrowForPlacement(null, null));
        assertFalse(CreativeBuildMode.isActive(null));
    }
}
