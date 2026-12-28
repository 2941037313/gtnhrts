package com.gtnhrts.navigation.control;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.navigation.pathing.FlightMotion;
import net.minecraft.util.MovementInput;
import org.junit.jupiter.api.Test;

import static com.gtnhrts.navigation.control.InputOverrideHandler.Input.*;
import static org.junit.jupiter.api.Assertions.*;

/** Drives Minecraft's MovementInput so the bridge and in-game movement are checked together. */
class FlightInputTest {
    @Test void normalCleanroomGlassAllowsUprightPassageButCannotServeAsAFloor() {
        var glass = org.mockito.Mockito.mock(net.minecraft.block.Block.class);
        var world = org.mockito.Mockito.mock(net.minecraft.world.World.class);
        org.mockito.Mockito.when(world.blockExists(0, 64, 0)).thenReturn(true);
        org.mockito.Mockito.when(world.getBlock(0, 63, 0)).thenReturn(glass);
        org.mockito.Mockito.when(glass.getMaterial()).thenReturn(net.minecraft.block.material.Material.glass);
        org.mockito.Mockito.when(glass.getUnlocalizedName()).thenReturn("tile.extrautils:etherealglass");
        for (int variant = 0; variant < 6; variant++) {
            org.mockito.Mockito.when(world.getBlockMetadata(0, 63, 0)).thenReturn(variant);
            assertEquals(variant < 3, com.gtnhrts.navigation.world.MinecraftWorldView.uprightPassage(world,0,63,0));
            if (variant < 3) assertFalse(InputOverrideHandler.isStandableTile(world,0,64,0));
        }
        org.mockito.Mockito.when(glass.getUnlocalizedName()).thenReturn("tile.glass");
        org.mockito.Mockito.when(world.getBlockMetadata(0, 63, 0)).thenReturn(0);
        assertFalse(com.gtnhrts.navigation.world.MinecraftWorldView.uprightPassage(world,0,63,0));
    }

    @Test void swimmingHoldsJumpBetweenStepsAndReleasesOnExitOrCancellation() {
        var input = new InputOverrideHandler();
        var movement = new InputOverrideHandler.BotMovementInput(input, new MovementInput());
        for (int i = 0; i < 40; i++) {
            input.clearAllKeys();
            input.setSwimming(true);
            movement.updatePlayerMoveState();
            assertTrue(movement.jump);
            assertFalse(movement.sneak);
        }
        input.setSwimming(false);
        movement.updatePlayerMoveState();
        assertFalse(movement.jump);
        input.setWalkOnly(true);
        input.setSwimming(true);
        assertFalse(input.isForced(JUMP));
        input.setWalkOnly(false);
        input.setInput(SNEAK, true);
        input.setSwimming(true);
        assertFalse(input.isForced(JUMP));
        input.clearAllKeys();
        input.setSwimming(true);
        input.stopAll(null);
        movement.updatePlayerMoveState();
        assertFalse(movement.jump);
    }

    @Test void cruiseBrakeAndStopReleaseAllEquipmentKeysAndRestoreWalkingScale() {
        var input = new InputOverrideHandler();
        var movement = new InputOverrideHandler.BotMovementInput(input, new MovementInput());
        var boost = new Object();
        var forward = new Object();
        var back = new Object();
        boolean sprintSetting = RtsConfig.allowSprint;
        NavigationInputBridge.registerBoostKeyBinding(boost);
        NavigationInputBridge.registerMovementKeyBindings(null, null, forward, back, null, null, null);
        NavigationInputBridge.setActive(true);
        try {
            RtsConfig.allowSprint = true;
            input.setFlightMovement(FlightMotion.horizontal(32, 0, .5, 0, .05, true));
            assertTrue(input.publishMovementKeys(true));
            movement.updatePlayerMoveState();
            assertEquals(1f, movement.moveForward);
            assertTrue(NavigationInputBridge.isBoostForced());
            assertEquals(true, NavigationInputBridge.getForcedKeyBinding(boost));
            input.setInput(JUMP, true);
            input.publishMovementKeys(true);
            assertFalse(NavigationInputBridge.isBoostForced());
            input.setInput(JUMP, false);
            assertFalse(input.publishMovementKeys(false));
            RtsConfig.allowSprint = false;
            assertFalse(input.publishMovementKeys(true));
            assertFalse(NavigationInputBridge.isBoostForced());
            RtsConfig.allowSprint = true;
            input.setWalkOnly(true);
            assertFalse(input.publishMovementKeys(true));
            input.setWalkOnly(false);
            input.setFlightMovement(FlightMotion.horizontal(.1, 0, .05, 0, .05, true));
            assertFalse(input.publishMovementKeys(true));
            movement.updatePlayerMoveState();
            assertTrue(movement.moveForward < 0 && movement.moveForward > -1);
            assertEquals(false, NavigationInputBridge.getForcedKeyBinding(forward));
            assertEquals(true, NavigationInputBridge.getForcedKeyBinding(back));
            assertFalse(NavigationInputBridge.isBoostForced());
            input.stopAll(null);
            assertNull(NavigationInputBridge.getForcedKeyBinding(back));
            assertNull(NavigationInputBridge.getForcedSprint());
            assertFalse(NavigationInputBridge.isActive());
            movement.updatePlayerMoveState();
            assertEquals(0f, movement.moveForward);
            input.setInput(MOVE_FORWARD, true);
            movement.updatePlayerMoveState();
            assertEquals(1f, movement.moveForward);
        } finally {
            RtsConfig.allowSprint = sprintSetting;
            input.stopAll(null);
            NavigationInputBridge.registerBoostKeyBinding(null);
            NavigationInputBridge.registerMovementKeyBindings(null, null, null, null, null, null, null);
        }
    }
}
