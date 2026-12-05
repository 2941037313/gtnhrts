package com.gtnhrts;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.execution.GtnhToolMatchLogic;
import com.gtnhrts.execution.HeadlessContainerHelper;
import com.gtnhrts.execution.HotItemSafetyHelper;
import com.gtnhrts.execution.actions.ChiselCraftAction;
import com.gtnhrts.execution.actions.FluidDisposeAction;
import com.gtnhrts.execution.actions.MachineProcessAction;
import com.gtnhrts.execution.actions.MachineRecoveryHarvestAction;
import com.gtnhrts.execution.actions.WaterFillAction;
import com.gtnhrts.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.execution.gui.FluidGuiHelper;
import com.gtnhrts.execution.gui.GtCircuitHelper;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pure-Java headless JUnit 5 regression suite for Round 2 Execution &amp; GUI Reliability fixes.
 *
 * <p>Strictly zero {@code net.minecraft.*}, {@code org.lwjgl.*}, or {@code compileOnly} mod imports.</p>
 */
class Round2ExecutionReliabilityTest {

    @Test
    void slotClassificationExcludesArmorBaublesAndOffhandFromPlayerAndMachineSlots() {
        // Valid main inventory indices are strictly 0..35
        assertTrue(ContainerSlotAdapter.SlotClassificationPolicy.isPlayerMainInventoryIndex(0));
        assertTrue(ContainerSlotAdapter.SlotClassificationPolicy.isPlayerMainInventoryIndex(35));
        assertFalse(ContainerSlotAdapter.SlotClassificationPolicy.isPlayerMainInventoryIndex(-1));
        assertFalse(ContainerSlotAdapter.SlotClassificationPolicy.isPlayerMainInventoryIndex(36));
        assertFalse(ContainerSlotAdapter.SlotClassificationPolicy.isPlayerMainInventoryIndex(40));

        // Vanilla ContainerPlayer armor slots (InventoryPlayer index 36..39) are excluded from BOTH lists
        assertTrue(ContainerSlotAdapter.SlotClassificationPolicy.isExcludedEquipmentSlot(
                true, 39, "net.minecraft.inventory.ContainerPlayer$1",
                "net.minecraft.entity.player.InventoryPlayer", ""));
        assertFalse(ContainerSlotAdapter.SlotClassificationPolicy.isPlayerMainInventorySlot(
                true, false, 39, "net.minecraft.inventory.ContainerPlayer$1",
                "net.minecraft.entity.player.InventoryPlayer", ""));

        // ModularUI2 PlayerArmorInvWrapper (slotIndex 0..3, ModularSlot.isPlayerSlot == true) MUST be excluded!
        assertTrue(ContainerSlotAdapter.SlotClassificationPolicy.isExcludedEquipmentSlot(
                false, 0, "com.cleanroommc.modularui.widgets.slot.ModularSlot", "",
                "com.cleanroommc.modularui.utils.item.PlayerArmorInvWrapper"));
        assertFalse(ContainerSlotAdapter.SlotClassificationPolicy.isPlayerMainInventorySlot(
                false, true, 0, "com.cleanroommc.modularui.widgets.slot.ModularSlot", "",
                "com.cleanroommc.modularui.utils.item.PlayerArmorInvWrapper"));

        // Baubles & Backhand Offhand slots are excluded
        assertTrue(ContainerSlotAdapter.SlotClassificationPolicy.isExcludedEquipmentSlot(
                false, 1, "baubles.common.container.SlotBauble", "baubles.common.container.InventoryBaubles", ""));
        assertTrue(ContainerSlotAdapter.SlotClassificationPolicy.isExcludedEquipmentSlot(
                false, 0, "xonin.backhand.client.SlotOffhand", "", "PlayerOffhandInvWrapper"));
        assertFalse(ContainerSlotAdapter.SlotClassificationPolicy.isPlayerMainInventorySlot(
                true, false, 40, "net.minecraft.inventory.Slot",
                "net.minecraft.entity.player.InventoryPlayer", ""));

        // Real player main/hotbar slots (0..35) are classified as player slots and NOT excluded
        assertFalse(ContainerSlotAdapter.SlotClassificationPolicy.isExcludedEquipmentSlot(
                true, 8, "net.minecraft.inventory.Slot",
                "net.minecraft.entity.player.InventoryPlayer", ""));
        assertTrue(ContainerSlotAdapter.SlotClassificationPolicy.isPlayerMainInventorySlot(
                true, false, 8, "net.minecraft.inventory.Slot",
                "net.minecraft.entity.player.InventoryPlayer", ""));
        assertTrue(ContainerSlotAdapter.SlotClassificationPolicy.isPlayerMainInventorySlot(
                false, true, 22, "com.cleanroommc.modularui.widgets.slot.ModularSlot", "",
                "com.cleanroommc.modularui.utils.item.PlayerMainInvWrapper"));

        // Machine / storage slots are neither excluded equipment nor player slots
        assertFalse(ContainerSlotAdapter.SlotClassificationPolicy.isExcludedEquipmentSlot(
                false, 0, "com.cleanroommc.modularui.widgets.slot.ModularSlot", "",
                "com.cleanroommc.modularui.utils.item.ItemStackHandler"));
        assertFalse(ContainerSlotAdapter.SlotClassificationPolicy.isPlayerMainInventorySlot(
                false, false, 0, "com.cleanroommc.modularui.widgets.slot.ModularSlot", "",
                "com.cleanroommc.modularui.utils.item.ItemStackHandler"));
    }

    @Test
    void inputTopUpLogicAllowsPartialStacksWhenNoEmptySlotsRemain() {
        // 72 Ingots in 1-slot Compressor: 63 consumed -> 1 Ingot left in slot 0 (0 empty slots, partial space 63)
        assertTrue(MachineProcessAction.InputTopUpLogic.hasPartialStackSpace(1, 64));
        assertFalse(MachineProcessAction.InputTopUpLogic.hasPartialStackSpace(64, 64));
        assertFalse(MachineProcessAction.InputTopUpLogic.hasPartialStackSpace(1, 1));

        assertTrue(MachineProcessAction.InputTopUpLogic.canInsertSolidInput(
                8, true, 0, true, 0),
                "Must allow topping up 8 remaining Ingots onto a 1/64 partial stack even with 0 empty input slots");

        // Full 64/64 stack in slot 0 with 0 empty slots must wait until machine consumes at least 1 batch
        assertFalse(MachineProcessAction.InputTopUpLogic.canInsertSolidInput(
                8, false, 0, true, 0));

        // 2-slot Alloy Smelter: 64/64 Copper in slot 0, slot 1 empty, Tin still unloaded (reserveEmpty = 1)
        assertFalse(MachineProcessAction.InputTopUpLogic.canUseEmptyInputSlot(1, true, 1),
                "Must NOT steal the last empty input slot for a 2nd stack of Copper while Tin still needs it");
        assertTrue(MachineProcessAction.InputTopUpLogic.canInsertSolidInput(
                24, false, 1, false, 0),
                "Unloaded Tin must be allowed into the reserved empty slot");

        // Zero remaining need never triggers top-up
        assertFalse(MachineProcessAction.InputTopUpLogic.canInsertSolidInput(
                0, true, 2, false, 0));
    }

    @Test
    void gtCircuitHelperNormalizesZeroAndNegativeToUnsetAndClampsMax24() {
        assertEquals(-1, GtCircuitHelper.normalizeRequiredCircuit(0), "Raw 0 must normalize to -1 (unset)");
        assertEquals(-1, GtCircuitHelper.normalizeRequiredCircuit(-1));
        assertEquals(-1, GtCircuitHelper.normalizeRequiredCircuit(-42));
        assertEquals(1, GtCircuitHelper.normalizeRequiredCircuit(1));
        assertEquals(11, GtCircuitHelper.normalizeRequiredCircuit(11));
        assertEquals(24, GtCircuitHelper.normalizeRequiredCircuit(24));
        assertEquals(24, GtCircuitHelper.normalizeRequiredCircuit(99));
    }

    @Test
    void drainRoomPolicyRequiresSameContainerItemAndExactFilledAmountWhenInventoryFull() {
        // Single empty cell replaces cursor in-place even with 0 free slots
        assertTrue(FluidGuiHelper.DrainRoomPolicy.hasRoomForDrainResult(1, 0, false));
        // Multi-cell stack with >= 1 free player slot has room
        assertTrue(FluidGuiHelper.DrainRoomPolicy.hasRoomForDrainResult(16, 1, false));
        assertFalse(FluidGuiHelper.DrainRoomPolicy.hasRoomForDrainResult(16, 0, false));

        // 0 free slots: different container Item (e.g. Empty UFC vs GT Water Cell) MUST reject!
        assertFalse(FluidGuiHelper.DrainRoomPolicy.canMergeWithExistingFilledSlot(
                false, 4, 64, "water", 1000, "water", 2000, 1000));

        // 0 free slots: same UFC Item, but tank only has 144L while existing stack holds 1000L UFCs -> unmergeable NBT!
        assertFalse(FluidGuiHelper.DrainRoomPolicy.canMergeWithExistingFilledSlot(
                true, 4, 64, "molten.tin", 1000, "molten.tin", 144, 1000));

        // 0 free slots: same UFC Item, existing stack is already 64/64 full -> reject!
        assertFalse(FluidGuiHelper.DrainRoomPolicy.canMergeWithExistingFilledSlot(
                true, 64, 64, "oxygen", 1000, "oxygen", 4000, 1000));

        // 0 free slots: same UFC Item, tank has 4000L, UFC capacity 1000L -> expected 1000L matches existing 1000L stack!
        assertTrue(FluidGuiHelper.DrainRoomPolicy.canMergeWithExistingFilledSlot(
                true, 12, 64, "oxygen", 1000, "oxygen", 4000, 1000));

        // 0 free slots: partial 144L UFC merges with existing partial 144L UFC stack
        assertTrue(FluidGuiHelper.DrainRoomPolicy.canMergeWithExistingFilledSlot(
                true, 3, 64, "molten.tin", 144, "molten.tin", 144, 1000));
    }

    @Test
    void hotbarSwapPolicyChecksChosenHotbarFirstAndDistinguishesNbtTags() {
        boolean[] occ = {true, false, true, false, false, false, false, false, false};
        assertEquals(8, HeadlessContainerHelper.HotbarSwapPolicy.chooseTargetHotbarSlot(0, occ),
                "When preferred slot 0 is occupied by Empty UFC, pick highest empty hotbar slot 8");
        assertEquals(1, HeadlessContainerHelper.HotbarSwapPolicy.chooseTargetHotbarSlot(1, occ));

        // Slot 0 has Empty UFC (tag mismatch -> false), Slot 8 received Hydrogen UFC (exact match -> true)
        boolean[] tagMatches = {false, false, false, false, false, false, false, false, true};
        assertEquals(8, HeadlessContainerHelper.HotbarSwapPolicy.resolveLandedHotbarSlot(8, tagMatches),
                "Must select slot 8 (Hydrogen UFC) and never match Empty UFC at slot 0");

        // Even if both slot 0 and slot 8 hold identical stacks, chosenHotbar (8) wins first
        boolean[] bothMatch = {true, false, false, false, false, false, false, false, true};
        assertEquals(8, HeadlessContainerHelper.HotbarSwapPolicy.resolveLandedHotbarSlot(8, bothMatch));
    }

    @Test
    void protectionPolicyTrustsNegativeHazmatCheckRejectsNanoSuitAndGuardsCryogenicFluids() {
        // 1. IC2 NanoSuit must NOT count as heat-protective armor
        assertFalse(HotItemSafetyHelper.ProtectionPolicy.isArmorPieceFallbackHeatProtective(
                "ic2.core.item.armor.ItemArmorNanoSuit", "ic2.armorNanoChestplate"));
        assertTrue(HotItemSafetyHelper.ProtectionPolicy.isArmorPieceFallbackHeatProtective(
                "gregtech.common.items.armor.ItemArmorHazmat", "gt.hazmat.chest"));

        // 2. When HazardProtection.isWearingFullHeatHazmat succeeds with Boolean.FALSE, do NOT fall through to 4-piece heuristic!
        assertFalse(HotItemSafetyHelper.ProtectionPolicy.isProtectedAgainstHazard(
                false, false, false, false, Boolean.FALSE, false, 4),
                "Boolean.FALSE from HazardProtection.isWearingFullHeatHazmat must not fall through to string heuristic");
        assertTrue(HotItemSafetyHelper.ProtectionPolicy.isProtectedAgainstHazard(
                false, false, false, false, Boolean.TRUE, false, 0));

        // 3. Fire Resistance / fire immunity protects against HEAT, but NEVER against CRYOGENIC (<= 220K) frostbite!
        assertTrue(HotItemSafetyHelper.ProtectionPolicy.isCryogenicTemperature(77));
        assertFalse(HotItemSafetyHelper.ProtectionPolicy.isCryogenicTemperature(300));
        assertTrue(HotItemSafetyHelper.ProtectionPolicy.isCryogenicFluidName("liquid_nitrogen"));
        assertTrue(HotItemSafetyHelper.ProtectionPolicy.isCryogenicFluidName("liquid_oxygen"));
        assertTrue(HotItemSafetyHelper.ProtectionPolicy.isCryogenicFluidName("liquid_helium"));
        assertTrue(HotItemSafetyHelper.ProtectionPolicy.isCryogenicFluidName("cryotheum"));
        assertFalse(HotItemSafetyHelper.ProtectionPolicy.isCryogenicFluidName("molten.kanthal"));

        assertTrue(HotItemSafetyHelper.ProtectionPolicy.isProtectedAgainstHazard(
                false, false, false, true, Boolean.FALSE, 0),
                "Fire Resistance protects against hot ingots");
        assertFalse(HotItemSafetyHelper.ProtectionPolicy.isProtectedAgainstHazard(
                false, true, true, true, Boolean.FALSE, 4),
                "Fire Resistance / immuneToFire must NEVER suppress cryogenic frostbite protection!");
        assertFalse(HotItemSafetyHelper.ProtectionPolicy.isProtectedAgainstHazard(
                false, true, true, true, null, 0));
        assertTrue(HotItemSafetyHelper.ProtectionPolicy.isProtectedAgainstHazard(
                false, true, false, false, Boolean.TRUE, 0),
                "Full frost hazmat protects against cryogenic fluids");
    }

    @Test
    void fluidDisposeVerifyPolicySeparatesWalkBudgetAndPollsServerSlotSync() {
        // Walking 500 ticks (> old 200-tick cap) must NOT time out while walkTicks <= 1200
        assertFalse(FluidDisposeAction.VerifyPolicy.hasTimedOut(500, 0, 0));
        assertTrue(FluidDisposeAction.VerifyPolicy.hasTimedOut(1201, 0, 0));
        assertTrue(FluidDisposeAction.VerifyPolicy.hasTimedOut(10, 241, 0));
        assertTrue(FluidDisposeAction.VerifyPolicy.hasTimedOut(10, 20, 8));

        // Multi-tick S2F slot sync verification (up to 5 ticks)
        assertEquals(FluidDisposeAction.VerifyPolicy.Outcome.WAIT_MORE,
                FluidDisposeAction.VerifyPolicy.evaluatePoll(4, 4, 1, 5));
        assertEquals(FluidDisposeAction.VerifyPolicy.Outcome.WAIT_MORE,
                FluidDisposeAction.VerifyPolicy.evaluatePoll(4, 4, 4, 5));
        assertEquals(FluidDisposeAction.VerifyPolicy.Outcome.PROGRESS,
                FluidDisposeAction.VerifyPolicy.evaluatePoll(4, 3, 2, 5));
        assertEquals(1, FluidDisposeAction.VerifyPolicy.computeEmptiedDelta(4, 3));
        assertEquals(FluidDisposeAction.VerifyPolicy.Outcome.NO_PROGRESS,
                FluidDisposeAction.VerifyPolicy.evaluatePoll(4, 4, 5, 5));
    }

    @Test
    void chiselScrollPolicyComputesRowBasedScrollClampedToMaxRow() {
        // <= 60 variations fit in 6x10 grid -> maxRowScroll = 0
        assertEquals(0, ChiselCraftAction.ScrollPolicy.computeMaxRowScroll(16));
        assertEquals(0, ChiselCraftAction.ScrollPolicy.computeMaxRowScroll(60));
        assertEquals(-1, ChiselCraftAction.ScrollPolicy.computeNextRowScroll(0, 0));

        // 61 variations = 7 rows -> maxRowScroll = 1; steps 0 -> 1 -> -1
        assertEquals(1, ChiselCraftAction.ScrollPolicy.computeMaxRowScroll(61));
        assertEquals(1, ChiselCraftAction.ScrollPolicy.computeNextRowScroll(0, 1));
        assertEquals(-1, ChiselCraftAction.ScrollPolicy.computeNextRowScroll(1, 1));

        // 135 variations = 14 rows -> maxRowScroll = 8; steps 0 -> 6 -> 8 -> -1
        int maxRows = ChiselCraftAction.ScrollPolicy.computeMaxRowScroll(135);
        assertEquals(8, maxRows);
        int page1 = ChiselCraftAction.ScrollPolicy.computeNextRowScroll(0, maxRows);
        assertEquals(6, page1);
        int page2 = ChiselCraftAction.ScrollPolicy.computeNextRowScroll(page1, maxRows);
        assertEquals(8, page2);
        assertEquals(-1, ChiselCraftAction.ScrollPolicy.computeNextRowScroll(page2, maxRows));
    }

    @Test
    void waterFillPacingPolicyPollsEveryTickAfterOneTickCooldown() {
        // Tick 1 (1-tick minimum cooldown): waits unless final expected output already reached
        assertEquals(WaterFillAction.PacingPolicy.StepDecision.WAIT_SETTLE,
                WaterFillAction.PacingPolicy.evaluateSettleTick(1, 0, 1, 0, 4));
        assertEquals(WaterFillAction.PacingPolicy.StepDecision.DONE,
                WaterFillAction.PacingPolicy.evaluateSettleTick(1, 3, 4, 0, 4));

        // Tick 2: server S2F arrived (currentCount > countBeforeClick) -> immediately ready for next cell (2-3 ticks/cell!)
        assertEquals(WaterFillAction.PacingPolicy.StepDecision.READY_NEXT_CLICK,
                WaterFillAction.PacingPolicy.evaluateSettleTick(2, 1, 2, 0, 4));

        // Ticks 2..5 with no inventory change yet -> keep waiting up to max 6-tick settle
        assertEquals(WaterFillAction.PacingPolicy.StepDecision.WAIT_SETTLE,
                WaterFillAction.PacingPolicy.evaluateSettleTick(2, 1, 1, 0, 4));
        assertEquals(WaterFillAction.PacingPolicy.StepDecision.WAIT_SETTLE,
                WaterFillAction.PacingPolicy.evaluateSettleTick(5, 1, 1, 0, 4));
        assertEquals(WaterFillAction.PacingPolicy.StepDecision.READY_NEXT_CLICK,
                WaterFillAction.PacingPolicy.evaluateSettleTick(6, 1, 1, 0, 4));
    }

    @Test
    void toolMatchLogicUsesBareHandInsteadOfWastingWrenchOnFragileBlocks() {
        // Fragile block (e.g. Glass / Torch / Dirt): !requiresToolToDrop && !specialGtOrModTool
        GtnhToolMatchLogic.BlockRequirement fragile = new GtnhToolMatchLogic.BlockRequirement(
                "", -1, "", false, false, false);
        GtnhToolMatchLogic.ToolCandidate gtWrench = new GtnhToolMatchLogic.ToolCandidate(
                0, new HashSet<>(Collections.singletonList("wrench")), -1,
                false, false, 1.0F, 0.05F, false, true);

        GtnhToolMatchLogic.MatchResult resFragile = GtnhToolMatchLogic.selectBestTool(
                fragile, Collections.singletonList(gtWrench), true, 0.05F);
        assertEquals(GtnhToolMatchLogic.SLOT_NONE, resFragile.slot,
                "Non-effective 1.0x GT Wrench must be skipped on fragile blocks so bare hand SLOT_NONE wins");
        assertTrue(resFragile.matchedExactToolAndLevel);

        // Effective 1x1 Shovel (digSpeed 6.0F > 1.05F) on Dirt still wins over bare hand
        GtnhToolMatchLogic.BlockRequirement dirt = new GtnhToolMatchLogic.BlockRequirement(
                "shovel", 0, "", false, false, false);
        GtnhToolMatchLogic.ToolCandidate shovel = new GtnhToolMatchLogic.ToolCandidate(
                2, new HashSet<>(Collections.singletonList("shovel")), 2,
                true, true, 6.0F, 0.2F, false, true);
        GtnhToolMatchLogic.MatchResult resDirt = GtnhToolMatchLogic.selectBestTool(
                dirt, Arrays.asList(gtWrench, shovel), true, 0.03F);
        assertEquals(2, resDirt.slot);

        // Special GT machine requiring wrench still selects GT Wrench even if digSpeed == 1.0F
        GtnhToolMatchLogic.BlockRequirement gtMachine = new GtnhToolMatchLogic.BlockRequirement(
                "wrench", 1, "", false, true, true);
        GtnhToolMatchLogic.ToolCandidate gtWrenchLvl2 = new GtnhToolMatchLogic.ToolCandidate(
                0, new HashSet<>(Collections.singletonList("wrench")), 2,
                true, false, 1.0F, 0.05F, false, true);
        GtnhToolMatchLogic.MatchResult resGt = GtnhToolMatchLogic.selectBestTool(
                gtMachine, Collections.singletonList(gtWrenchLvl2), true, 0.0F);
        assertEquals(0, resGt.slot);

        // TiC #tic= head material parser + nearest-neighbor recovery ordering
        assertEquals(10, GtnhToolMatchLogic.parseTicHeadMaterialId("TConstruct:pickaxe#tic=10,0,9"));
        assertEquals(3, GtnhToolMatchLogic.parseTicHeadMaterialId("TConstruct:shovel#tic=3,0"));
        assertEquals(-1, GtnhToolMatchLogic.parseTicHeadMaterialId("gregtech:gt.metatool.01"));

        List<BlockPos3> raw = Arrays.asList(
                new BlockPos3(20, 64, 0),
                new BlockPos3(2, 64, 0),
                new BlockPos3(5, 64, 0));
        List<BlockPos3> sorted = MachineRecoveryHarvestAction.orderTargetsNearestNeighbor(
                raw, new BlockPos3(0, 64, 0));
        assertEquals(Arrays.asList(
                new BlockPos3(2, 64, 0),
                new BlockPos3(5, 64, 0),
                new BlockPos3(20, 64, 0)), sorted);
    }
}
