package com.gtnhrts.navigation.control;

import com.gtnhrts.navigation.api.Rotation;
import com.gtnhrts.navigation.world.ToolSet1710.MiningUse;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.util.MovementInput;
import org.junit.jupiter.api.Test;

import static com.gtnhrts.navigation.control.InputOverrideHandler.Input.CLICK_LEFT;
import static com.gtnhrts.navigation.control.InputOverrideHandler.Input.SNEAK;
import static org.junit.jupiter.api.Assertions.*;

class MiningHammerInputTest {
    @Test void onlyVerifiedTinkersHammerMayUseTheSneakException() {
        assertEquals(MiningUse.SNEAK, MiningUse.forTool("tconstruct.items.tools.Hammer", true, 0));
        assertEquals(MiningUse.REJECT, MiningUse.forTool("tconstruct.items.tools.Hammer", true, 1));
        assertEquals(MiningUse.REJECT, MiningUse.forTool("another.mod.Hammer", true, 0));
        assertEquals(MiningUse.REJECT, MiningUse.forTool("tconstruct.items.tools.Excavator", true, 0));
        assertEquals(MiningUse.REJECT, MiningUse.forTool("gregtech.common.items.MetaGeneratedTool01", true, 0));
        assertEquals(MiningUse.SINGLE, MiningUse.forTool("gregtech.common.items.MetaGeneratedTool01", false, 0));
    }

    @Test void waitForActualSneakingBeforeBreakingAndStopIfItDrops() {
        var input = new InputOverrideHandler();
        var movement = new InputOverrideHandler.BotMovementInput(input, new MovementInput());
        var target = new BlockPos3(10, 20, 30);
        var aim = new InputOverrideHandler.AimHit(new Rotation(1, 20), null);
        try {
            input.aimToMine(target, aim, MiningUse.SNEAK, false);
            assertTrue(input.isForced(SNEAK));
            assertFalse(input.isForced(CLICK_LEFT));
            movement.updatePlayerMoveState();
            input.clearAllKeys();
            input.aimToMine(target, aim, MiningUse.SNEAK, movement.sneak);
            assertTrue(input.isForced(SNEAK));
            assertTrue(input.isForced(CLICK_LEFT));
            input.aimToMine(target, aim, MiningUse.SNEAK, false);
            assertFalse(input.isForced(CLICK_LEFT));
            input.clearAllKeys();
            input.aimToMine(target, aim, MiningUse.SINGLE, false);
            assertFalse(input.isForced(SNEAK));
            assertTrue(input.isForced(CLICK_LEFT));
            input.aimToMine(target, aim, MiningUse.REJECT, true);
            assertFalse(input.isForced(CLICK_LEFT));
        } finally {
            input.stopAll(null);
        }
        movement.updatePlayerMoveState();
        assertFalse(movement.sneak);
        assertFalse(input.isForced(CLICK_LEFT));
    }
}
