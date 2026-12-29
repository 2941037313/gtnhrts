package com.gtnhrts.production.execution.actions;

import appeng.container.slot.SlotCraftingMatrix;
import appeng.container.slot.SlotCraftingTerm;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.production.execution.HotItemSafetyHelper;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.HazardPolicy;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.inventory.InventoryCraftResult;
import net.minecraft.inventory.Slot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.execution.actions.IExecutionStep.Status.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class Ae2GridClearActionTest {
    private static class Terminal extends Container {
        final InventoryBasic matrix = new InventoryBasic("matrix", false, 9);
        final InventoryCraftResult result = new InventoryCraftResult();

        Terminal(InventoryPlayer bag) {
            windowId = 7;
            addSlotToContainer(new SlotCraftingTerm(null, null, null, null, matrix, matrix, result, 0, 0, null));
            for (int i = 8; i >= 0; i--) addSlotToContainer(new SlotCraftingMatrix(this, matrix, i, 0, 0));
            for (int i = 9; i < 12; i++) addSlotToContainer(new Slot(bag, i, 0, 0));
        }

        @Override public boolean canInteractWith(EntityPlayer player) { return true; }
    }

    private final Minecraft mc = mock(Minecraft.class);
    private final WorldStation station = WorldStation.aeTerminal(new BlockPos3(2, 64, 3), "ME", true).craftingView();
    private final Item item = new Item() {{ setHasSubtypes(true); }};
    private final ItemStack original = new ItemStack(item, 5, 1);
    private final ItemStack material = new ItemStack(item, 1, 2);
    private final ItemStack product = new ItemStack(item, 1, 3);
    private Terminal window;
    private InventoryPlayer bag;
    private CraftStationAction action;
    private StorageAccessConfig access;
    private MockedStatic<StorageAccessConfig> config;
    private MockedStatic<UnifiedStorageBridge> bridge;
    private int revision = 1;

    @BeforeEach void open(@TempDir Path dir) {
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        bag = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        window = new Terminal(bag);
        window.matrix.setInventorySlotContents(5, original);
        mc.thePlayer.openContainer = window;
        mc.playerController = mock(PlayerControllerMP.class);
        when(mc.playerController.windowClick(eq(7), anyInt(), anyInt(), anyInt(), same(mc.thePlayer)))
                .thenAnswer(c -> window.slotClick(c.getArgument(1), c.getArgument(2), c.getArgument(3), mc.thePlayer));
        access = StorageAccessConfig.createIsolatedForTest(dir.resolve("ae.properties").toFile());
        config = mockStatic(StorageAccessConfig.class, CALLS_REAL_METHODS);
        config.when(StorageAccessConfig::get).thenReturn(access);
        bridge = mockStatic(UnifiedStorageBridge.class);
        bridge.when(() -> UnifiedStorageBridge.isAe2MonitorableContainer(window)).thenReturn(true);
        bridge.when(() -> UnifiedStorageBridge.openedTerminal(mc, window, null)).thenReturn(station.pos);
        bridge.when(() -> UnifiedStorageBridge.readAe2Snapshot(mc, window)).thenAnswer(c ->
                new UnifiedStorageBridge.Ae2Snapshot(UnifiedStorageBridge.Ae2Status.EMPTY, List.of(), revision));
        bridge.when(() -> UnifiedStorageBridge.clearAe2CraftingGrid(window)).thenReturn(true);
        var input = IngredientSpec.consumed(ItemKeyAdapter.fromStack(material), 1);
        var recipe = new RecipeStep("ae", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, 0, 1,
                List.of(input), List.of(input), true, ItemKeyAdapter.fromStack(product), 1, List.of());
        action = new CraftStationAction(new ProductionPlan.PlannedStage(0, recipe, station, 1, 1, Map.of(), List.of()),
                true, true);
    }

    @AfterEach void close() {
        if (bridge != null) bridge.close();
        if (config != null) config.close();
    }

    private void untilFill() {
        for (int i = 0; i < 50 && !action.diagnosticDetail().contains("phase=FILL_GRID"); i++)
            assertEquals(RUNNING, action.tick(mc), action::getFailureReason);
        assertTrue(action.diagnosticDetail().contains("phase=FILL_GRID"), action::diagnosticDetail);
        assertNull(bag.getItemStack());
        for (int i = 0; i < 9; i++) assertNull(window.matrix.getStackInSlot(i));
    }

    @ParameterizedTest
    @CsvSource({"false, 0", "false, 1", "true, 1"})
    void nativeClearRefreshesTheCacheWithOrWithoutAnAutomaticRefill(boolean refill, int initialRevision) {
        revision = initialRevision;
        var registry = mock(StationRegistry.class);
        try (var stations = mockStatic(StationRegistry.class, CALLS_REAL_METHODS)) {
            stations.when(StationRegistry::get).thenReturn(registry);
            when(registry.hasCachedStorage(station.pos)).thenReturn(true);
            when(registry.recordSyncedAe2(eq(station.pos), same(window), any())).thenReturn(true);
            clearAndCraft(refill);
            verify(registry).recordSyncedAe2(eq(station.pos), same(window), argThat(s -> s.inventoryRevision() == revision));
        }
    }

    private void clearAndCraft(boolean refill) {
        bag.mainInventory[9] = material.copy();
        for (int tick = 0; tick < 8; tick++) assertEquals(RUNNING, action.tick(mc));
        bridge.verify(() -> UnifiedStorageBridge.clearAe2CraftingGrid(window), times(1));
        verifyNoInteractions(mc.playerController);
        assertSame(original, window.matrix.getStackInSlot(5));
        window.matrix.setInventorySlotContents(5, null);
        revision++;
        untilFill();
        bridge.when(() -> UnifiedStorageBridge.craftBatch(window, window.getSlot(0), 1, false)).thenAnswer(c -> {
            assertTrue(material.isItemEqual(window.matrix.getStackInSlot(0)));
            bag.setItemStack(product.copy());
            if (refill) revision++;
            else window.matrix.setInventorySlotContents(0, null);
            return true;
        });
        var status = RUNNING;
        for (int i = 0; i < 100 && status == RUNNING; i++) {
            window.result.setInventorySlotContents(0, window.matrix.getStackInSlot(0) == null ? null : product.copy());
            status = action.tick(mc);
        }
        assertEquals(DONE, status, action::diagnosticDetail);
        assertEquals(1, action.confirmedOutput());
        assertTrue(product.isItemEqual(bag.mainInventory[9]));
        if (refill) assertTrue(material.isItemEqual(bag.mainInventory[10]));
        else assertNull(bag.mainInventory[10]);
        assertNull(window.matrix.getStackInSlot(0));
        assertNull(bag.getItemStack());
        bridge.verify(() -> UnifiedStorageBridge.clearAe2CraftingGrid(window), times(1));
    }

    @Test void readOnlyTerminalUsesOnlyVerifiedInventoryClicks() {
        access.setTransferMode(station.pos, StorageAccessConfig.TransferMode.FETCH_ONLY);
        bag.mainInventory[9] = new ItemStack(item, 62, 1);
        untilFill();
        assertEquals(64, bag.mainInventory[9].stackSize);
        assertEquals(3, bag.mainInventory[10].stackSize);
        bridge.verify(() -> UnifiedStorageBridge.clearAe2CraftingGrid(window), never());
    }

    @Test void fullNetworkLeavesOnlyTheUnacceptedQuantityForTheBackpack() {
        assertEquals(RUNNING, action.tick(mc));
        window.matrix.setInventorySlotContents(5, new ItemStack(item, 2, 1));
        revision++;
        for (int i = 1; i < 20; i++) assertEquals(RUNNING, action.tick(mc));
        verifyNoInteractions(mc.playerController);
        untilFill();
        assertEquals(2, bag.mainInventory[9].stackSize);
        bridge.verify(() -> UnifiedStorageBridge.clearAe2CraftingGrid(window), times(1));
    }

    @Test void unsupportedPacketAndInsufficientCombinedSpaceLeaveTheWholeGridUntouched() {
        bridge.when(() -> UnifiedStorageBridge.clearAe2CraftingGrid(window)).thenReturn(false);
        bag.mainInventory[9] = material.copy();
        bag.mainInventory[10] = material.copy();
        window.matrix.setInventorySlotContents(8, product.copy());
        assertBlocked();
        assertNull(bag.mainInventory[11]);
        assertNotNull(window.matrix.getStackInSlot(8));
    }

    private void assertBlocked() {
        var status = RUNNING;
        for (int i = 0; i < 30 && status == RUNNING; i++) status = action.tick(mc);
        assertEquals(FAILED, status);
        assertTrue(action.canTryAnotherGrid());
        var pos = new BlockPos3(1, 64, 3);
        assertTrue(action.mayTryGrid(WorldStation.craftingStation(pos, "table")));
        assertFalse(action.mayTryGrid(WorldStation.aeTerminal(pos, "ME", true).craftingView()));
        assertTrue(action.getFailureReason().contains("ME"));
        verifyNoInteractions(mc.playerController);
        assertSame(original, window.matrix.getStackInSlot(5));
        assertNull(bag.getItemStack());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void fullMeAndUnprotectedHotItemNeverStartAReclaim(boolean carrier) {
        window.matrix.setInventorySlotContents(8, material);
        try (var safety = mockStatic(HotItemSafetyHelper.class)) {
            if (carrier) safety.when(() -> HotItemSafetyHelper.unsafeCarrier(mc.thePlayer, material)).thenReturn(true);
            else safety.when(() -> HotItemSafetyHelper.unprotectedHotKey(mc.thePlayer, material))
                        .thenReturn(ItemKeyAdapter.fromStack(material));
            assertBlocked();
            bridge.verify(() -> UnifiedStorageBridge.clearAe2CraftingGrid(window), times(1));
        }
    }

    @Test void unprotectedBareWireReturnsToTheBackpack() {
        access.setTransferMode(station.pos, StorageAccessConfig.TransferMode.FETCH_ONLY);
        try (var keys = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS); var safety = mockStatic(HotItemSafetyHelper.class)) {
            keys.when(() -> ItemKeyAdapter.fromStack(original))
                    .thenReturn(new ItemKey("test:wire", 0, "Wire", Set.of("wireGt01AnnealedCopper")));
            safety.when(() -> HotItemSafetyHelper.navigationProtection(mc.thePlayer)).thenReturn(HazardPolicy.UNPROTECTED);
            var expected = original.copy();
            untilFill();
            assertTrue(ItemStack.areItemStacksEqual(expected, bag.mainInventory[9]));
        }
    }

    @Test void changedTerminalDuringClearStopsBeforeAnyPickup() {
        assertEquals(RUNNING, action.tick(mc));
        bridge.when(() -> UnifiedStorageBridge.openedTerminal(mc, window, null)).thenReturn(WorldStation.AE2_WIRELESS_POS);
        assertThrows(ClickReceipts.Hold.class, () -> action.tick(mc));
        verifyNoInteractions(mc.playerController);
        assertFalse(action.canTryAnotherGrid());
    }

    @Test void itemsAddedWhileWaitingAreNeverReclaimed() {
        assertEquals(RUNNING, action.tick(mc));
        window.matrix.setInventorySlotContents(1, material);
        assertThrows(ClickReceipts.Hold.class, () -> action.tick(mc));
        verifyNoInteractions(mc.playerController);
        assertSame(material, window.matrix.getStackInSlot(1));
    }

    @Test void pendingReceiptsAndOccupiedCursorBothPreventTheClear() {
        var receipts = ClickReceipts.live();
        receipts.beginOverlay(this, window, 7);
        try {
            assertEquals(RUNNING, action.tick(mc));
            bridge.verify(() -> UnifiedStorageBridge.clearAe2CraftingGrid(window), never());
        } finally {
            receipts.endOverlay();
        }
        bag.setItemStack(material);
        assertThrows(ClickReceipts.Hold.class, () -> action.tick(mc));
        assertSame(material, bag.getItemStack());
        bridge.verify(() -> UnifiedStorageBridge.clearAe2CraftingGrid(window), never());
        verifyNoInteractions(mc.playerController);
    }
}
