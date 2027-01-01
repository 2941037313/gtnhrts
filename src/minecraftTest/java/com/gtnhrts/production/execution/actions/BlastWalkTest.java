package com.gtnhrts.production.execution.actions;

import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.execution.actions.IExecutionStep.Status.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BlastWalkTest {
    private static final BlockPos3 CONTROL = new BlockPos3(3542, 102, 666);
    private static final BlockPos3 OUTLET = new BlockPos3(3542, 105, 667);
    private static final BlockPos3 INPUT = new BlockPos3(3541, 102, 667);
    private static final BlockPos3 HIGH = new BlockPos3(3543, 104, 668);
    private static final BlockPos3 LOW = new BlockPos3(3544, 102, 666);

    private static void stand(Minecraft mc, BlockPos3 feet) {
        mc.thePlayer.posX = feet.x + .5;
        mc.thePlayer.posY = feet.y + mc.thePlayer.yOffset;
        mc.thePlayer.posZ = feet.z + .5;
        mc.thePlayer.onGround = true;
    }

    private enum Visit { OUTLET, CONTROLLER, FLIGHT, IN_REACH, NO_PATH, PERMISSION_REVOKED, PERMISSION_REFRESH }

    @org.junit.jupiter.api.Test void onlyAnInspectionMayRequestARemoteGtWindow() throws Exception {
        var mc = mock(Minecraft.class);
        mc.theWorld = mock(WorldClient.class);
        var field = net.minecraft.world.World.class.getField("provider");
        field.setAccessible(true);
        field.set(mc.theWorld, new net.minecraft.world.WorldProviderSurface());
        var tile = mock(gregtech.api.metatileentity.BaseMetaTileEntity.class);
        when(mc.theWorld.blockExists(INPUT.x, INPUT.y, INPUT.z)).thenReturn(true);
        when(mc.theWorld.getTileEntity(INPUT.x, INPUT.y, INPUT.z)).thenReturn(tile);
        var step = new WalkAndOpenAction(INPUT, "GT");
        assertFalse(step.remoteCandidate(mc));
        step.requireReachableStand();
        assertTrue(step.remoteCandidate(mc));
    }

    @ParameterizedTest
    @EnumSource(Visit.class)
    void productionCheck(Visit visit) {
        boolean checkFluid = visit != Visit.CONTROLLER;
        var furnace = WorldStation.gtMultiblock(CONTROL, "gt.recipe.blastfurnace", "EBF",
                3, 1000, 2801, false, List.of(), List.of(INPUT), List.of(INPUT.offset(-1, 0, 0)),
                List.of(), List.of(OUTLET));
        var dust = ItemKey.of("test:dust");
        var output = checkFluid ? ItemKey.fluid("sulfurdioxide") : ItemKey.of("test:ingot");
        var recipe = new RecipeStep("roast", RecipeStep.Kind.GT_MACHINE, furnace.machineId, 3, -1, 1700,
                false, false, 1200, List.of(IngredientSpec.consumed(dust, 1)), null, false, output, 1, List.of());
        var run = new ActiveMachineRun(new PlannedStage(0, recipe, furnace, 1, 1, Map.of(dust, 1), List.of()), 0);
        run.outputBoxesChecked = true;
        var mc = mock(Minecraft.class);
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var start = checkFluid ? new BlockPos3(3543, 100, 664) : new BlockPos3(3546, 104, 669);
        stand(mc, visit == Visit.IN_REACH ? new BlockPos3(3544, 104, 668) : start);
        var target = checkFluid ? OUTLET : CONTROL;
        var floor = mock(Block.class);
        when(floor.getMaterial()).thenReturn(Material.rock);
        when(mc.theWorld.blockExists(anyInt(), anyInt(), anyInt())).thenReturn(true);
        var air = mock(Block.class);
        when(air.getMaterial()).thenReturn(Material.air);
        for (var p : Set.of(HIGH, LOW)) {
            when(mc.theWorld.getBlock(p.x, p.y - 1, p.z)).thenReturn(floor);
            when(mc.theWorld.getBlock(p.x, p.y, p.z)).thenReturn(air);
            when(mc.theWorld.getBlock(p.x, p.y + 1, p.z)).thenReturn(air);
        }
        when(mc.theWorld.rayTraceBlocks(any(), any(), eq(false))).thenAnswer(call -> {
            Vec3 eye = call.getArgument(0);
            if ((int) eye.zCoord == start.z) return null;
            return new MovingObjectPosition(target.x, target.y, target.z, 1,
                    Vec3.createVectorHelper(target.x + .5, target.y + 1, target.z + .5));
        });

        var nav = mock(NavigationEngine.class);
        var access = mock(StorageAccessConfig.class);
        try (var engine = mockStatic(NavigationEngine.class);
             var config = mockStatic(StorageAccessConfig.class);
             var gt = mockStatic(GtMachineInspector.class);
             var bridge = mockStatic(UnifiedStorageBridge.class);
             var windows = mockStatic(HeadlessContainerHelper.class);
             var ports = mockConstruction(StationRead.class, (read, ctx) -> when(read.stock()).thenReturn(
                     new com.gtnhrts.world.WorkshopObservations.Contents("MTEGUI", System.currentTimeMillis(),
                             List.of(new com.gtnhrts.world.MachineReading.Content(output, 1000, 32000)), true, null)));
             var remote = mockConstruction(com.gtnhrts.world.RemoteMteGuiProbe.Read.class)) {
            var action = new MultiblockProcessAction(run, MultiblockProcessAction.Mode.FULL);
            engine.when(NavigationEngine::get).thenReturn(nav);
            when(nav.canUseFlightVantages(mc)).thenReturn(visit == Visit.FLIGHT);
            config.when(StorageAccessConfig::get).thenReturn(access);
            when(access.canOperateDirectly(furnace)).thenReturn(true);
            when(access.isPublicStationPermitted(eq(furnace), any())).thenReturn(true);
            gt.when(() -> GtMachineInspector.bindingLive(mc.theWorld, CONTROL)).thenReturn(true);
            gt.when(() -> GtMachineInspector.controllerRecipeReady(mc.theWorld, CONTROL, recipe)).thenReturn(true);
            if (visit == Visit.CONTROLLER) {
                for (int i = 0; i < 15 && remote.constructed().isEmpty(); i++)
                    assertEquals(RUNNING, action.tick(mc), action::getFailureReason);
                assertEquals(1, remote.constructed().size());
                verify(nav, never()).setGoalAndPath(any(), anyBoolean(), anyBoolean(), anyBoolean(), anyBoolean());
                windows.verify(() -> HeadlessContainerHelper.runAutoContainerOpen(any(), any()), never());
                return;
            }
            assertEquals(RUNNING, action.tick(mc), action::getFailureReason);
            assertEquals(RUNNING, action.tick(mc), action::getFailureReason);
            if (visit == Visit.IN_REACH) {
                verify(nav, never()).setGoalAndPath(any(), anyBoolean(), anyBoolean(), anyBoolean(), anyBoolean());
                windows.verify(() -> HeadlessContainerHelper.runAutoContainerOpen(isNull(), any()));
                return;
            }

            var goal = ArgumentCaptor.forClass(Goals.VisibleStand.class);
            verify(nav).setGoalAndPath(goal.capture(), anyBoolean(), anyBoolean(), anyBoolean(), anyBoolean());
            assertEquals(Set.of(HIGH, LOW), goal.getValue().positions());
            assertFalse(goal.getValue().requiresCompletePath());
            if (visit == Visit.NO_PATH) {
                when(nav.getState()).thenReturn(NavigationEngine.State.FAILED);
                when(nav.failedToFindPath()).thenReturn(true);
                assertEquals(RUNNING, action.tick(mc), action::getFailureReason);
                verify(nav).setGoalAndPath(eq(new Goals.GoalAdjacentBlock(OUTLET)),
                        anyBoolean(), anyBoolean(), anyBoolean(), anyBoolean());
                assertEquals(FAILED, action.tick(mc));
                verify(nav, times(2)).setGoalAndPath(any(), anyBoolean(), anyBoolean(), anyBoolean(), anyBoolean());
                windows.verify(() -> HeadlessContainerHelper.runAutoContainerOpen(isNull(), any()), never());
                return;
            }
            when(nav.isBusy()).thenReturn(true);
            when(nav.getState()).thenReturn(NavigationEngine.State.PATHING);
            stand(mc, HIGH);
            mc.thePlayer.posY -= .25;
            assertEquals(RUNNING, action.tick(mc), action::getFailureReason);
            if (visit == Visit.FLIGHT) {
                verify(nav).cancel();
                assertNull(goal.getValue().walkExit());
                return;
            }
            verify(nav, never()).cancel();
            assertEquals(INPUT, goal.getValue().walkExit().next());
            assertEquals(Set.of(HIGH, LOW), goal.getValue().walkExit().supported());
            windows.verify(() -> HeadlessContainerHelper.runAutoContainerOpen(isNull(), any()), never());

            stand(mc, LOW);
            when(nav.isBusy()).thenReturn(false);
            when(nav.getState()).thenReturn(NavigationEngine.State.ARRIVED);
            if (visit == Visit.PERMISSION_REVOKED) {
                when(access.canOperateDirectly(furnace)).thenReturn(false);
                when(access.stationAccess(furnace, null)).thenReturn(StorageAccessConfig.Access.MACHINE_DENIED);
                assertEquals(FAILED, action.tick(mc));
                windows.verify(() -> HeadlessContainerHelper.runAutoContainerOpen(isNull(), any()), never());
            } else {
                if (visit == Visit.PERMISSION_REFRESH) {
                    when(access.canOperateDirectly(furnace)).thenReturn(false, true);
                    when(access.stationAccess(furnace, null)).thenReturn(StorageAccessConfig.Access.UNKNOWN);
                    assertEquals(RUNNING, action.tick(mc));
                    windows.verify(() -> HeadlessContainerHelper.runAutoContainerOpen(isNull(), any()), never());
                }
                assertEquals(RUNNING, action.tick(mc), action::getFailureReason);
                if (checkFluid) windows.verify(() -> HeadlessContainerHelper.runAutoContainerOpen(isNull(), any()));
                else windows.verify(() -> HeadlessContainerHelper.runAutoContainerOpen(notNull(), any()));
            }
        }
    }
}
