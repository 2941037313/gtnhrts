package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.compat.GtStorageTank;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.compat.FunctionalDrawer;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.world.StationRegistry;
import com.cleanroommc.modularui.value.sync.BooleanSyncValue;
import static org.mockito.Mockito.*;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.recipe.ItemKeyAdapter;

import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.HotItemSafetyHelper;
import com.gtnhrts.production.execution.TankContainerFill;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraftforge.fluids.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DirectFluidInputTest {
    @Test void meteredCellReservesRoomForTheWholeOrderAndTheMold() {
        assertTrue(MachineProcessAction.roomForCasting(1, 64, 64, true));
        assertFalse(MachineProcessAction.roomForCasting(1, 65, 64, true));
        assertFalse(MachineProcessAction.roomForCasting(0, 1, 64, true));
        assertFalse(MachineProcessAction.roomForCasting(1, 1, 64, false));
        assertTrue(MachineProcessAction.roomForCasting(2, 64, 64, false));
        assertFalse(MachineProcessAction.roomForCasting(2, 80, 64, false));
        assertTrue(MachineProcessAction.roomForCasting(3, 80, 64, false));
        assertFalse(MachineProcessAction.roomForCasting(3, 33, 16, false));
        assertFalse(MachineProcessAction.roomForCasting(36, Integer.MAX_VALUE, 64, false));
        assertFalse(MachineProcessAction.roomForCasting(3, 1, 0, false));
    }

    private static final Fluid LIQUID = new Fluid("water");

    static FluidStack fluid(int amount) {
        FluidStack stack = org.mockito.Mockito.mock(FluidStack.class);
        stack.amount = amount;
        org.mockito.Mockito.when(stack.getFluid()).thenReturn(LIQUID);
        org.mockito.Mockito.when(stack.copy()).thenAnswer(invocation -> fluid(stack.amount));
        org.mockito.Mockito.when(stack.isFluidEqual(org.mockito.ArgumentMatchers.any(FluidStack.class)))
                .thenAnswer(invocation -> ((FluidStack)invocation.getArgument(0)).getFluid() == LIQUID);
        return stack;
    }

    static class Cell extends Item implements IFluidContainerItem {
        public FluidStack getFluid(ItemStack s) {
            int n = s.hasTagCompound() ? s.getTagCompound().getInteger("amount") : 0;
            return n == 0 ? null : fluid(n);
        }

        public int getCapacity(ItemStack s) { return 1000; }
        public int fill(ItemStack s, FluidStack f, boolean commit) {
            if (getFluid(s) != null || f.getFluid() != LIQUID) return 0;
            int n = Math.min(f.amount, getCapacity(s));
            if (commit) {
                s.setTagCompound(new NBTTagCompound());
                s.getTagCompound().setInteger("amount", n);
            }
            return n;
        }

        public FluidStack drain(ItemStack s, int amount, boolean commit) {
            var f = getFluid(s);
            if (f == null || amount < f.amount) return null;
            if (commit) s.setTagCompound(null);
            return f;
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"molten.glass,288,32405", "molten.tin,144,0"})
    void checksTheFilledMoltenCellAndSwitchesToLargeOrUniversal(String name, int amount, int meta) {
        var mc = mock(net.minecraft.client.Minecraft.class);
        mc.thePlayer = mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        var bag = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var window = new ContainerChest(bag, new InventoryBasic("tank", false, 9));
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        var liquid = mock(FluidStack.class);
        liquid.amount = amount;
        when(liquid.getFluid()).thenReturn(new Fluid(name));
        when(liquid.copy()).thenReturn(liquid);
        var regular = new ItemStack(new Cell() {
            @Override public int fill(ItemStack stack, FluidStack fluid, boolean commit) {
                return 144;
            }
        });
        var safe = new ItemStack(new Cell() {
            @Override public int getCapacity(ItemStack stack) { return meta == 0 ? 1000 : 32000; }
            @Override public int fill(ItemStack stack, FluidStack fluid, boolean commit) {
                return fluid.amount;
            }
        }, 1, meta);
        bag.setInventorySlotContents(9, regular);
        try (var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS);
             var safety = mockStatic(HotItemSafetyHelper.class, CALLS_REAL_METHODS)) {
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(regular.getItem())).thenReturn("IC2:itemCellEmpty");
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(safe.getItem()))
                    .thenReturn(meta == 0 ? "IC2:itemFluidCell" : "gregtech:gt.metaitem.01");
            adapter.when(() -> ItemKeyAdapter.isPartialFluidContainer(regular)).thenReturn(false);
            safety.when(() -> HotItemSafetyHelper.isHotItem(any())).thenAnswer(call -> {
                ItemStack filled = call.getArgument(0);
                boolean hot = filled.getItem() == regular.getItem();
                return HotItemSafetyHelper.ProtectionPolicy.isLiveStackScaldOrFrostHazard(hot ? 3f : 0f,
                        hot ? "gregtech:gt.metaitem.99" : ItemKeyAdapter.getCachedRegistryId(filled.getItem()),
                        filled.getItemDamage(), name, 1500, false, null, null);
            });
            var danger = FluidGuiHelper.preferSafeContainer(mc, slots, liquid, Map.of(), null, false, amount);
            var supply = new com.gtnhrts.production.execution.DrainResupply();
            assertNull(supply.usable(mc, danger));
            assertSame(regular, danger.source().getStack());
            assertEquals(144, danger.unitMb());
            assertFalse(HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, danger.filled()));
            bag.setInventorySlotContents(10, safe);
            assertSame(regular, FluidGuiHelper.findDrainContainer(slots, liquid, Map.of()).source().getStack());
            var fit = FluidGuiHelper.preferSafeContainer(mc, slots, liquid, Map.of(), null, false, amount);
            assertSame(fit, supply.usable(mc, fit));
            assertSame(safe, fit.source().getStack());
            assertEquals(amount, fit.unitMb());
            assertTrue(HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, fit.filled()));
            when(mc.thePlayer.isImmuneToFire()).thenReturn(true);
            assertSame(regular, FluidGuiHelper.preferSafeContainer(mc, slots, liquid, Map.of(), null, false, amount)
                    .source().getStack());
        }
    }

    @Test void dangerousFilledCellStaysInTheMachineUnlessThereIsASafeAlternative() {
        var player = new InventoryPlayer(null);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        var regular = new ItemStack(new Cell(), 4);
        var insulated = new ItemStack(new Cell());
        player.setInventorySlotContents(9, regular);
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        java.util.function.Predicate<ItemStack> safe = filled -> {
            assertEquals(1000, ((Cell) filled.getItem()).getFluid(filled).amount);
            return filled.getItem() == insulated.getItem();
        };
        assertNull(FluidGuiHelper.findCarryableContainer(slots, fluid(1000), Map.of(), null, safe));
        player.setInventorySlotContents(10, insulated);
        var result = FluidGuiHelper.findCarryableContainer(slots, fluid(1000), Map.of(), null, safe);
        assertNotNull(result);
        assertSame(insulated, result.source().getStack());
        assertFalse(regular.hasTagCompound());
        assertEquals(4, regular.stackSize);
        assertFalse(insulated.hasTagCompound());
    }

    @Test void finishedCablesDoNotRequireRecoveringLiquidFromAnEmptyPrivateAssembler() {
        var key = ItemKey.fluid("molten.rubber");
        var machine = WorldStation.gtMachine(new BlockPos3(1, 2, 3), "gt.recipe.assembler", "test", 1, 1, -1);
        var recipe = new RecipeStep("wire", RecipeStep.Kind.GT_MACHINE, machine.machineId, 1, -1, 10,
                List.of(IngredientSpec.consumed(key, 144)), List.of(), false, ItemKey.of("test:cable"), 1, List.of());
        var run = new ActiveMachineRun(new PlannedStage(0, recipe, machine, 4, 4, Map.of(key, 576), List.of()), 0);
        run.remainingFluidsToLoad.clear();
        run.borrowedFluid = "molten.rubber";
        run.borrowedMb = 2448;
        run.recordPouredInputFluid(run.borrowedFluid, 3024);
        assertFalse(run.retireEmptyInputRemainder());
        run.collectedOutput = 4;
        assertTrue(run.retireEmptyInputRemainder());
        assertFalse(run.hasFluidReturns());
        assertEquals(4, run.collectedOutput);
        assertFalse(run.retireEmptyInputRemainder());
    }

    private static ActiveMachineRun runWithEighteen() {
        var key = ItemKey.fluid("water");
        var machine = WorldStation.gtMachine(new BlockPos3(1, 2, 3), "gt.recipe.fluidsolidifier", "test", 1, 1, -1);
        var recipe = new RecipeStep("test", RecipeStep.Kind.GT_MACHINE, machine.machineId, 1, -1, 10,
                List.of(IngredientSpec.consumed(key, 18)), List.of(), false, ItemKey.of("test:part"), 1, List.of());
        return new ActiveMachineRun(new PlannedStage(0, recipe, machine, 1, 1, Map.of(key, 18), List.of()), 0);
    }

    @Test void partialLiquidIsReplenishedOnlyWhenTheNextBatchIsShort() {
        var run = runWithEighteen();
        var key = ItemKey.fluid("water");
        run.remainingFluidsToLoad.put(key, 6);
        run.requestFluidIfShort(key, true);
        assertFalse(run.waitingForInput());
        run.lastFluidLoadStoppedByTankFull = true;
        run.requestFluidIfShort(key, false);
        assertFalse(run.waitingForInput());
        run.lastFluidLoadStoppedByTankFull = false;
        run.requestFluidIfShort(key, false);
        assertTrue(run.waitingForInput());
        assertEquals(Map.of(key, 6), run.getRemainingTopUpDeficits());
        run.remainingFluidsToLoad.put(key, 0);
        assertFalse(run.waitingForInput());
    }

    @Test void gtTankAcceptsRegisteredFullCellsOnlyWhenTheWholeAmountAndReturnAreKnown() {
        var water = fluid(1000);
        var fixed = new Cell() {
            @Override public int getCapacity(ItemStack s) { return 0; }
            @Override public FluidStack getFluid(ItemStack s) { return water; }
        };
        var full = new ItemStack(fixed, 5, 30013);
        var empty = new ItemStack(new Cell());
        java.util.function.Function<ItemStack, ItemStack> drain = one -> {
            assertNotSame(full, one);
            assertEquals(1, one.stackSize);
            return empty;
        };
        assertNull(FluidDisposeAction.TankFeed.select(full, true, 1000, one -> null));
        var accepted = FluidDisposeAction.TankFeed.select(full, true, 1000, drain);
        assertSame(water, accepted.fluid());
        assertSame(empty, accepted.fixedReturn());
        assertNull(FluidDisposeAction.TankFeed.select(full, true, 999, drain));
        assertNull(FluidDisposeAction.TankFeed.select(full, false, 1000, drain));
        assertEquals(5, full.stackSize);
        empty.stackSize = 2;
        assertNull(FluidDisposeAction.TankFeed.select(full, true, 1000, drain));
    }

    private static net.minecraft.tileentity.TileEntity tieredTank(FluidTank backing) throws Exception {
        var tile = mock(net.minecraft.tileentity.TileEntity.class, withSettings().extraInterfaces(
                gregtech.api.interfaces.tileentity.IGregTechTileEntity.class));
        Class<?> type = gtPlusPlus.xmod.gregtech.common.tileentities.storage.MTETieredTank.class;
        Object meta = mock(type);
        // GTNHLib 仅在测试运行时加载，编译期不展开 IGregTechTileEntity 的父接口。
        when(tile.getClass().getMethod("getMetaTileEntity").invoke(tile)).thenReturn(meta);
        when(type.getMethod("getCapacity").invoke(meta)).thenReturn(32000);
        when(type.getMethod("getFluid").invoke(meta)).thenAnswer(c -> backing.getFluid());
        when(type.getMethod("getDrainableStack").invoke(meta)).thenAnswer(c -> backing.getFluid());
        return tile;
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {4284, 16000, 1000})
    void lineUsesRealTieredTankSpaceAndNeverPretendsToMeterALargerCarrier(int space) throws Exception {
        var mc = mock(net.minecraft.client.Minecraft.class);
        mc.theWorld = mock(net.minecraft.client.multiplayer.WorldClient.class);
        mc.thePlayer = mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        var bag = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var window = new ContainerChest(bag, new InventoryBasic("tank", false, 9));
        window.windowId = 7;
        var pos = new BlockPos3(3, 64, 2);
        var station = WorldStation.gtMachine(pos.offset(1,0,0), "gt.recipe.mixer", "mixer", 1, 1, -1);
        var key = ItemKey.fluid("water");
        var recipe = new RecipeStep("mix", RecipeStep.Kind.GT_MACHINE, station.machineId, 1, -1, 20,
                List.of(IngredientSpec.consumed(key, 4284)), List.of(), false, ItemKey.of("test:out"), 1, List.of());
        var run = new ActiveMachineRun(new PlannedStage(0, recipe, station, 1, 1, Map.of(key, 4284), List.of()), 0);
        var line = run.boundLine = ProductionLine.singleMachineProxy("mix", "mix", station.pos,
                List.of(new ProductionLine.PortBinding(pos, ProductionLine.PortRole.INPUT_PORT, Set.of(), "", true)),
                List.of(), null);
        var item = new PortableTank();
        var carrier = new ItemStack(item);
        item.fill(carrier, fluid(16000), true);
        bag.setInventorySlotContents(9, carrier);
        var backing = new FluidTank(32000);
        backing.setFluid(fluid(32000 - space));
        var surface = new FluidSlotSyncHandler(backing).canFillSlot(true);
        surface.setValue(backing.getFluid(), false, false);
        var tile = tieredTank(backing);
        when(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(tile);
        when(mc.theWorld.blockExists(pos.x, pos.y, pos.z)).thenReturn(true);
        assertTrue(UnifiedStorageBridge.isGtDigitalTank(tile));
        assertFalse(GtStorageTank.safeForRefill(tile, 32000));
        assertEquals(32000, GtStorageTank.storageCapacity(tile));
        mc.playerController = mock(net.minecraft.client.multiplayer.PlayerControllerMP.class);
        when(mc.playerController.windowClick(eq(7), anyInt(), anyInt(), anyInt(), same(mc.thePlayer)))
                .thenAnswer(c -> window.slotClick(c.getArgument(1), c.getArgument(2), c.getArgument(3), mc.thePlayer));
        try (var access = mockStatic(StorageAccessConfig.class);
             var gui = mockStatic(FluidGuiHelper.class, CALLS_REAL_METHODS);
             var walks = mockConstruction(WalkAndOpenAction.class, (walk, ctx) -> when(walk.tick(mc)).thenAnswer(c -> {
                 mc.thePlayer.openContainer = window;
                 com.gtnhrts.interaction.window.ChestWindowSync.applied(window, 7, window.inventorySlots.size());
                 return IExecutionStep.Status.DONE;
             }));
             var windows = mockStatic(HeadlessContainerHelper.class);
             var registry = mockStatic(StationRegistry.class)) {
            var rules = mock(StorageAccessConfig.class);
            access.when(StorageAccessConfig::get).thenReturn(rules);
            when(rules.isLinePermitted(line)).thenReturn(true);
            when(rules.isLinePortPermitted(line, pos)).thenReturn(true);
            when(rules.isPublicStationPermitted(station, null)).thenReturn(true);
            registry.when(StationRegistry::get).thenReturn(mock(StationRegistry.class));
            windows.when(() -> HeadlessContainerHelper.getOpenServerContainer(mc)).thenAnswer(c -> mc.thePlayer.openContainer);
            windows.when(() -> HeadlessContainerHelper.closeServerContainerSafely(mc)).thenAnswer(c -> mc.thePlayer.openContainer = null);
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(List.of(surface));
            gui.when(() -> FluidGuiHelper.clickFluidSlot(surface, true)).thenAnswer(c -> {
                var drained = item.drain(bag.getItemStack(), space, true);
                assertEquals(space, backing.fill(drained, true));
                return true;
            });
            var action = new ProductionLineAction(run, line, ProductionLineAction.Mode.LOAD_ONLY);
            var status = IExecutionStep.Status.RUNNING;
            // 读完余量、交给投液动作后关窗。保留原容器，重开时重新核定 4284 L 缺口。
            boolean lost = false;
            for (int i = 0; i < 100 && status == IExecutionStep.Status.RUNNING; i++) {
                status = action.tick(mc);
                if (!lost && space == 4284 && action.hasPendingTransfer()) {
                    verifyNoInteractions(mc.playerController);
                    mc.thePlayer.openContainer = null;
                    lost = true;
                }
            }
            if (space == 4284) {
                assertTrue(lost);
                assertEquals(2, walks.constructed().size());
            }
            boolean fits = space <= 4284;
            assertEquals(fits ? IExecutionStep.Status.DONE : IExecutionStep.Status.FAILED, status, action::getFailureReason);
            if (!fits) {
                assertTrue(action.getFailureReason().contains("4284 L"), action::getFailureReason);
                assertTrue(action.getFailureReason().contains("16000 L"), action::getFailureReason);
            }
            assertEquals(4284 - (fits ? space : 0), run.remainingFluidsToLoad.get(key));
            assertEquals(16000 - (fits ? space : 0), item.getFluid(bag.mainInventory[9]).amount);
            assertNull(bag.getItemStack());
            gui.verify(() -> FluidGuiHelper.clickFluidSlot(surface, true), times(fits ? 1 : 0));
        }
    }

    @Test void outputTankReopensBeforeRecordingOldStockInsteadOfTrustingAnUnsyncedZero() throws Exception {
        verifyOutputBaseline(false);
    }

    @Test void lostReadOnlyTankWindowWaitsForPlayerAndResyncsOldStock() throws Exception {
        verifyOutputBaseline(true);
    }

    private void verifyOutputBaseline(boolean interrupt) throws Exception {
        var mc = mock(net.minecraft.client.Minecraft.class);
        mc.theWorld = mock(net.minecraft.client.multiplayer.WorldClient.class);
        mc.thePlayer = mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        var bag = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var pos = new BlockPos3(3, 64, 2);
        var station = WorldStation.gtMachine(pos.offset(1,0,0), "gt.recipe.mixer", "mixer", 1, 1, -1);
        var recipe = new RecipeStep("mix", RecipeStep.Kind.GT_MACHINE, station.machineId, 1, -1, 20,
                List.of(), List.of(), false, ItemKey.fluid("water"), 1000, List.of());
        var run = new ActiveMachineRun(new PlannedStage(0, recipe, station, 1, 1000, Map.of(), List.of()), 0);
        var line = run.boundLine = ProductionLine.singleMachineProxy("mix", "mix", station.pos, List.of(),
                List.of(new ProductionLine.PortBinding(pos, ProductionLine.PortRole.OUTPUT_PORT, Set.of(), "", true)), null);
        var backing = new FluidTank(32000);
        var tile = tieredTank(backing);
        when(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(tile);
        when(mc.theWorld.blockExists(pos.x, pos.y, pos.z)).thenReturn(true);
        try (var access = mockStatic(StorageAccessConfig.class);
             var windows = mockStatic(HeadlessContainerHelper.class);
             var walks = mockConstruction(WalkAndOpenAction.class, (walk, ctx) -> when(walk.tick(mc)).thenAnswer(c -> {
                 var open = new ContainerChest(bag, new InventoryBasic("tank", false, 9));
                 mc.thePlayer.openContainer = open;
                 open.windowId = ctx.getCount();
                 if (ctx.getCount() == 2) {
                     assertTrue(run.baselineOutputSnapshot.isEmpty());
                     backing.setFluid(fluid(11716));
                     com.gtnhrts.interaction.window.ChestWindowSync.applied(open, 2, open.inventorySlots.size());
                 }
                 return IExecutionStep.Status.DONE;
             }))) {
            var rules = mock(StorageAccessConfig.class);
            access.when(StorageAccessConfig::get).thenReturn(rules);
            when(rules.isLinePermitted(line)).thenReturn(true);
            when(rules.isLinePortPermitted(line, pos)).thenReturn(true);
            when(rules.isPublicStationPermitted(station, null)).thenReturn(true);
            windows.when(() -> HeadlessContainerHelper.getOpenServerContainer(mc)).thenAnswer(c -> mc.thePlayer.openContainer);
            windows.when(() -> HeadlessContainerHelper.closeServerContainerSafely(mc)).thenAnswer(c -> mc.thePlayer.openContainer = null);
            var action = new ProductionLineAction(run, line, ProductionLineAction.Mode.LOAD_ONLY);
            var status = IExecutionStep.Status.RUNNING;
            var playerWindow = new ContainerChest(bag, new InventoryBasic("player", false, 9));
            boolean replaced = false;
            for (int i = 0; i < 90 && status == IExecutionStep.Status.RUNNING; i++) {
                status = action.tick(mc);
                if (interrupt && !replaced && walks.constructed().size() == 1) {
                    mc.thePlayer.openContainer = playerWindow;
                    for (int wait = 0; wait < 4; wait++) assertEquals(IExecutionStep.Status.RUNNING, action.tick(mc));
                    assertSame(playerWindow, mc.thePlayer.openContainer);
                    assertTrue(run.baselineOutputSnapshot.isEmpty());
                    mc.thePlayer.openContainer = null;
                    replaced = true;
                }
            }
            assertEquals(interrupt, replaced);
            assertEquals(IExecutionStep.Status.DONE, status, action::getFailureReason);
            assertEquals(2, walks.constructed().size());
            walks.constructed().forEach(walk -> verify(walk).requireReachableStand());
            assertEquals(11716, run.baselineOutputSnapshot.get(pos));
            assertEquals(0, run.collectedOutput);
        }
    }

    @Test void manualLegacyDepositUsesOnlyThePhysicalInputAndHonorsTheRequestedCount() throws Exception {
        var mc = mock(net.minecraft.client.Minecraft.class);
        mc.theWorld = mock(net.minecraft.client.multiplayer.WorldClient.class);
        mc.thePlayer = mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        var bag = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var window = new ContainerChest(bag, new InventoryBasic("tank", false, 9));
        window.windowId = 7;
        mc.thePlayer.openContainer = window;
        var pos = new BlockPos3(3, 64, 2);
        var backing = new FluidTank(32000);
        backing.setFluid(fluid(28000));
        var tile = tieredTank(backing);
        when(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(tile);
        var cell = new Cell();
        var stack = new ItemStack(cell, 5);
        cell.fill(stack, fluid(1000), true);
        bag.setInventorySlotContents(9, stack);
        mc.playerController = mock(net.minecraft.client.multiplayer.PlayerControllerMP.class);
        when(mc.playerController.windowClick(eq(7), anyInt(), anyInt(), anyInt(), same(mc.thePlayer)))
                .thenAnswer(c -> window.slotClick(c.getArgument(1), c.getArgument(2), c.getArgument(3), mc.thePlayer));
        try (var access = mockStatic(StorageAccessConfig.class);
             var walks = mockConstruction(WalkAndOpenAction.class, (walk, ctx) ->
                     when(walk.tick(mc)).thenReturn(IExecutionStep.Status.DONE));
             var windows = mockStatic(HeadlessContainerHelper.class);
             var registry = mockStatic(StationRegistry.class)) {
            var rules = mock(StorageAccessConfig.class);
            access.when(StorageAccessConfig::get).thenReturn(rules);
            when(rules.canPutDirectly(pos)).thenReturn(true);
            registry.when(StationRegistry::get).thenReturn(mock(StationRegistry.class));
            windows.when(() -> HeadlessContainerHelper.getOpenServerContainer(mc)).thenReturn(window);
            var action = new PutItemAction(pos, ItemKeyAdapter.fromStack(stack), 2);
            var status = IExecutionStep.Status.RUNNING;
            for (int i = 0; i < 50 && status == IExecutionStep.Status.RUNNING; i++) status = action.tick(mc);
            assertEquals(IExecutionStep.Status.DONE, status, action::getFailureReason);
            assertEquals(2, window.getSlot(0).getStack().stackSize);
            assertNull(window.getSlot(1).getStack());
            assertNull(window.getSlot(2).getStack());
            assertEquals(3, bag.mainInventory[9].stackSize);
            assertNull(bag.getItemStack());
        }
    }

    @Test void anExternalTankCannotPromiseToReturnAnOverfillLikeADirectMachine() {
        var cell = new Cell();
        var held = new ItemStack(cell);
        cell.fill(held, fluid(30), true);
        assertNull(FluidDisposeAction.TankFeed.select(held, true, 18));
        assertEquals(30, FluidDisposeAction.TankFeed.select(held, true, 30).fluid().amount);
        assertEquals(30, cell.getFluid(held).amount);
    }

    @Test void bothMachineAndExternalFeedPreserveSolidCellReservations() {
        var player = new InventoryPlayer(null);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        var cell = new Cell();
        var stack = new ItemStack(cell, 3);
        cell.fill(stack, fluid(30), true);
        player.setInventorySlotContents(9, stack);
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        var tank = new FluidSlotSyncHandler(new FluidTank(1000)).canDrainSlot(true).canFillSlot(true);
        var run = runWithEighteen();
        var reserved = ItemKeyAdapter.fromStack(stack);
        var water = ItemKey.fluid("water");
        var one = FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 18, Map.of(reserved, 2), run, tank);
        assertNotNull(one);
        assertEquals(1, one.maxPourableCount);
        assertNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 18, Map.of(reserved, 3), run, tank));
        assertNull(LinePortInventory.fluidFeed(slots.playerSlots, water, 18, Map.of()));
        var feed = LinePortInventory.fluidFeed(slots.playerSlots, water, 60, Map.of(reserved, 2));
        assertNotNull(feed);
        assertEquals(1, feed.count());
        assertEquals(30, feed.volume());
        assertNull(LinePortInventory.fluidFeed(slots.playerSlots, water, 90, Map.of(reserved, 3)));
        assertEquals(3, stack.stackSize);
        assertEquals(30, cell.getFluid(stack).amount);
    }

    @Test void onlySharedHatchesRequireTheWholeFillToFitTheQuota() {
        var player = new InventoryPlayer(null);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        var full = new ItemStack(new Cell());
        var small = new ItemStack(new Cell() {
            @Override public int getCapacity(ItemStack s) { return 250; }
        });
        player.setInventorySlotContents(9, full);
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        var ordinary = FluidGuiHelper.findDrainContainer(slots, fluid(3000), Map.of(), null, false);
        assertNotNull(ordinary);
        assertSame(full, ordinary.source().getStack());
        assertEquals(1000, ordinary.unitMb());
        assertNull(FluidGuiHelper.findDrainContainer(slots, fluid(3000), Map.of(), null, false, 250));
        player.setInventorySlotContents(10, small);
        var fit = FluidGuiHelper.findDrainContainer(slots, fluid(3000), Map.of(), null, false, 250);
        assertNotNull(fit);
        assertEquals(250, fit.unitMb());
        assertSame(small, fit.source().getStack());
        assertNull(FluidGuiHelper.findDrainContainer(slots, fluid(3000), Map.of(), null, false, 249));
        assertEquals(125, FluidGuiHelper.findDrainContainer(slots, fluid(125), Map.of(), null, false, 125).unitMb());
        assertFalse(full.hasTagCompound());
        assertFalse(small.hasTagCompound());
    }

    @Test void noSparePartialCellIsNeededWhenTheDedicatedTankCanKeepTheRemainder() {
        var player = new InventoryPlayer(null);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        var cell = new Cell() {
            @Override public int fill(ItemStack s, FluidStack f, boolean commit) {
                return f.amount == 30 ? super.fill(s, f, commit) : 0;
            }
        };
        var full = new ItemStack(cell);
        cell.fill(full, fluid(30), true);
        player.setInventorySlotContents(9, full);
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        var tank = new FluidSlotSyncHandler(new FluidTank(1000)).canDrainSlot(true).canFillSlot(true);
        var run = runWithEighteen();
        assertTrue(MachineProcessAction.conflictsWithOutput(fluid(1), "chlorine"));
        assertFalse(MachineProcessAction.conflictsWithOutput(fluid(1), "water"));
        assertNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 18, Map.of(), run, tank, false));
        assertSame(full, FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 18, Map.of(), run, tank, true)
                .slot.getStack());
        assertSame(full, FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 18, Map.of(), run,
                tank.canDrainSlot(false), true).slot.getStack(), "独立槽能留 12 L，投液无需先能抽回");
        tank.canDrainSlot(true);
        run.sharedFluidDemand.add("water");
        assertNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 18, Map.of(), run, tank, true));
        assertEquals(30, cell.getFluid(full).amount);
    }

    @Test void exactCarrierWinsAndAnExistingInputBalancePreventsOverfill() {
        var player = new InventoryPlayer(null);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        var cell = new Cell();
        var larger = new ItemStack(cell);
        var exact = new ItemStack(cell);
        cell.fill(larger, fluid(30), true);
        cell.fill(exact, fluid(18), true);
        player.setInventorySlotContents(9, larger);
        player.setInventorySlotContents(10, exact);
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        var tank = new FluidSlotSyncHandler(new FluidTank(1000)).canDrainSlot(true).canFillSlot(true);
        var run = runWithEighteen();
        assertSame(exact, FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 18, Map.of(), run, tank).slot.getStack());
        player.setInventorySlotContents(10, null);
        run.recordInitialStandingInputFluid("water", 2);
        assertNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 16, Map.of(), run, tank));
        assertEquals(30, cell.getFluid(larger).amount);
    }

    @Test void preferACompleteSafePourToStrandingTheLastPartOfASolidifierBatch() {
        var player = new InventoryPlayer(null);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        var cell = new Cell();
        var partial = new ItemStack(cell);
        var enough = new ItemStack(cell);
        var exact = new ItemStack(cell);
        cell.fill(partial, fluid(14), true);
        cell.fill(enough, fluid(30), true);
        cell.fill(exact, fluid(18), true);
        player.setInventorySlotContents(9, partial);
        player.setInventorySlotContents(10, enough);
        var tank = new FluidSlotSyncHandler(new FluidTank(8000)).canDrainSlot(true).canFillSlot(true);
        var run = runWithEighteen();
        var chosen = FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 18, Map.of(), run, tank, true);
        assertSame(enough, chosen.slot.getStack());
        player.setInventorySlotContents(11, exact);
        chosen = FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 18, Map.of(), run, tank, true);
        assertSame(exact, chosen.slot.getStack());
    }

    @Test void aRodMoldCanUseOneExactCellAndLeaveEightLitresInTheOriginalTank() {
        var player = new InventoryPlayer(null);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        var cell = new Cell();
        var held = new ItemStack(cell);
        cell.fill(held, fluid(144), true);
        player.setInventorySlotContents(9, held);
        var input = new FluidTank(1000);
        input.setFluid(fluid(8));
        var tank = new FluidSlotSyncHandler(input).canDrainSlot(true).canFillSlot(true);
        tank.setValue(fluid(8), false, false);
        var key = ItemKey.fluid("water");
        var mold = ItemKey.of("test:rod_mold");
        var machine = WorldStation.gtMachine(new BlockPos3(1, 2, 3), "gt.recipe.fluidsolidifier", "HV", 3, 1, -1);
        var step = new RecipeStep("rod", RecipeStep.Kind.GT_MACHINE, machine.machineId, 1, -1, 10,
                List.of(IngredientSpec.consumed(key, 72), IngredientSpec.nonConsumedCatalyst(mold)),
                null, false, ItemKey.of("test:rod"), 1, List.of());
        var run = new ActiveMachineRun(new PlannedStage(0, step, machine, 2, 2, Map.of(key, 144), List.of(mold)), 0);
        run.recordInitialStandingInputFluid("water", 8);
        assertEquals(136, run.creditStandingInput(key, 8));
        var topUp = new ItemStack(cell);
        cell.fill(topUp, fluid(136), true);
        player.setInventorySlotContents(10, topUp);
        var normal = FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 136, Map.of(), run, tank, true);
        assertSame(topUp, normal.slot.getStack());
        player.setInventorySlotContents(10, null);
        assertSame(held, FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 136, Map.of(), run, tank, true)
                .slot.getStack());
        assertNull(MachineProcessAction.exactSolidifierCell(run, slots, key, Map.of(ItemKeyAdapter.fromStack(held), 1), tank));
        tank.setValue(fluid(9), false, false);
        assertNull(MachineProcessAction.exactSolidifierCell(run, slots, key, Map.of(), tank));
        tank.setValue(fluid(8), false, false);
        held.getTagCompound().setInteger("amount", 152);
        assertNull(MachineProcessAction.exactSolidifierCell(run, slots, key, Map.of(), tank));
        assertEquals(136, run.remainingFluidsToLoad.get(key));
        held.getTagCompound().setInteger("amount", 144);
        var chosen = MachineProcessAction.exactSolidifierCell(run, slots, key, Map.of(), tank);
        assertNotNull(chosen);
        assertSame(held, chosen.slot.getStack());
        assertEquals(1, chosen.maxPourableCount);
        assertEquals(144, run.remainingFluidsToLoad.get(key));
        assertEquals(144, cell.getFluid(held).amount);
        assertEquals(8, tank.getValue().amount);
        assertEquals(0, run.getPouredInputFluidMb("water"));
        assertEquals(144, run.confirmFluidInput(machine.pos, key, 144, null, true));
        assertFalse(run.hasFluidReturns());
        assertFalse(run.canKeepInput("water"));
    }

    @Test void lastCellFollowsConsumptionUntilFirstClickButKeepsItsReceiptBaselineAfterwards() {
        var mc = mock(net.minecraft.client.Minecraft.class);
        mc.thePlayer = mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        var bag = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var window = new ContainerChest(bag, new InventoryBasic("chest", false, 27));
        var cell = new Cell();
        var full = new ItemStack(cell, 2);
        cell.fill(full, fluid(1000), true);
        bag.setInventorySlotContents(9, full);
        var storage = new FluidTank(fluid(5200), 32000);
        var tank = new FluidSlotSyncHandler(storage).canDrainSlot(true).canFillSlot(true);
        tank.setValue(storage.getFluid(), false, false);
        try (var gui = org.mockito.Mockito.mockStatic(FluidGuiHelper.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(List.of(tank));
            var move = new MachineTransfer.Fluid(mc, window, tank, full, fluid(1000), ItemKey.fluid("water"),
                    new ItemStack(cell), 1000, 1, false, false, true);
            move.finishCell = true;
            storage.setFluid(fluid(3800));
            tank.setValue(storage.getFluid(), false, false);
            assertFalse(move.readyToPour(tank, false));
            assertTrue(move.readyToPour(tank, true));
            assertEquals(3800, move.tankBefore);
            storage.setFluid(fluid(4200));
            tank.setValue(storage.getFluid(), false, false);
            assertFalse(move.readyToPour(tank, true));
            storage.setFluid(fluid(600));
            tank.setValue(storage.getFluid(), false, false);
            assertTrue(move.readyToPour(tank, true));
            move.sent = 1;
            storage.setFluid(null);
            tank.setValue(null, false, false);
            assertFalse(move.readyToPour(tank, true));
            assertEquals(600, move.tankBefore);
        }
    }

    @Test void settledCellsSurviveAnIgnoredClickAndALateThirdPour() {
        var mc = mock(net.minecraft.client.Minecraft.class);
        mc.thePlayer = mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        var bag = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var window = new ContainerChest(bag, new InventoryBasic("chest", false, 27));
        var cell = new Cell();
        var full = new ItemStack(cell, 10);
        cell.fill(full, fluid(144), true);
        var empty = new ItemStack(cell);
        bag.setInventorySlotContents(9, full);
        bag.setInventorySlotContents(10, empty);
        var tank = new FluidSlotSyncHandler(new FluidTank(32000)).canDrainSlot(true).canFillSlot(true);
        try (var gui = org.mockito.Mockito.mockStatic(FluidGuiHelper.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(List.of(tank));
            var move = new MachineTransfer.Fluid(mc, window, tank, full, fluid(144), ItemKey.fluid("water"),
                    empty, 144, 9, false, false, false);
            move.sent = 1;
            assertTrue(move.unchangedClick(mc, tank));
            move.sent = 3;
            move.witnessed = 288;
            full.stackSize -= 2;
            empty.stackSize += 2;
            assertFalse(move.unchangedClick(mc, tank));
            assertEquals(0, move.received(mc, tank, true));
            assertEquals(288, move.afterClose(mc));
            move.finishingClicks = true;
            assertEquals(288, move.received(mc, tank, false));
            full.stackSize--;
            assertEquals(0, move.afterClose(mc));
            empty.stackSize++;
            assertEquals(432, move.reopenedPour(mc, tank));
            assertEquals(432, move.received(mc, tank, false));
            assertEquals(432, move.witnessed);
        }
    }

    @Test void reopenedMachineConsumedPartOfTheFirstOfFourPours() {
        var mc = mock(net.minecraft.client.Minecraft.class);
        mc.thePlayer = mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        var bag = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var window = new ContainerChest(bag, new InventoryBasic("chest", false, 27));
        var cell = new Cell() { @Override public int getCapacity(ItemStack s) { return 8000; } };
        var full = new ItemStack(cell, 5);
        cell.fill(full, fluid(8000), true);
        var empty = new ItemStack(cell);
        bag.setInventorySlotContents(9, full);
        bag.setInventorySlotContents(10, empty);
        var tank = new FluidSlotSyncHandler(new FluidTank(32000)).canDrainSlot(true).canFillSlot(true);
        try (var gui = org.mockito.Mockito.mockStatic(FluidGuiHelper.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(List.of(tank));
            var move = new MachineTransfer.Fluid(mc, window, tank, full, fluid(8000), ItemKey.fluid("water"),
                    empty, 8000, 4, false, false, false);
            move.sent = 1;
            tank.setValue(fluid(7000), false, false);
            assertEquals(0, move.reopenedPour(mc, tank));
            full.stackSize--;
            assertEquals(0, move.reopenedPour(mc, tank));
            empty.stackSize++;
            assertEquals(0, move.received(mc, tank, false));
            assertEquals(8000, move.reopenedPour(mc, tank));
            tank.setValue(null, false, false);
            assertEquals(8000, move.reopenedPour(mc, tank));
            move.restoring = true;
            assertEquals(0, move.reopenedPour(mc, tank));
        }
    }

    @Test void onlyTheVerifiedRemainderOnTheSameLiveTankCanBeReusedOrMoved() {
        var mc = org.mockito.Mockito.mock(net.minecraft.client.Minecraft.class);
        mc.thePlayer = org.mockito.Mockito.mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        var player = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        var tile = org.mockito.Mockito.mock(net.minecraft.tileentity.TileEntity.class);
        var other = org.mockito.Mockito.mock(net.minecraft.tileentity.TileEntity.class);
        var cell = new Cell();
        var full = new ItemStack(cell);
        cell.fill(full, fluid(30), true);
        var slot = new FluidSlotSyncHandler(new FluidTank(1000)).canDrainSlot(true).canFillSlot(true);
        var first = runWithEighteen();
        try (var gui = org.mockito.Mockito.mockStatic(FluidGuiHelper.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(List.of(slot));
            var receipt = new MachineTransfer.Fluid(mc, window, slot, full, fluid(30), ItemKey.fluid("water"),
                    new ItemStack(cell), 30, 1, false, false, true);
            assertEquals(18, receipt.confirmInput(first, first.assignedStation.pos, tile, 30, null, true));
            slot.setValue(fluid(12), false, false);
            assertTrue(MachineTransfer.leftByUs(tile, window, slot));
            assertFalse(MachineTransfer.leftByUs(other, window, slot));
            assertFalse(MachineTransfer.hasFinishedRemainder(first, tile));
            assertNull(MachineTransfer.finishedRemainder(first, tile, window), "still producing");
            first.collectedOutput = 1;
            assertTrue(MachineTransfer.hasFinishedRemainder(first, tile), "return to the machine after collecting from a chest");
            assertFalse(MachineTransfer.hasFinishedRemainder(first, other));
            assertSame(slot, MachineTransfer.finishedRemainder(first, tile, window));
            assertNull(MachineTransfer.finishedRemainder(first, other, window));
            first.sharedFluidDemand.add("water");
            assertFalse(first.canKeepInput("water"), "another stage still needs this water");
            assertTrue(MachineTransfer.hasFinishedRemainder(first, tile), "reclaim the verified remainder for that stage");
            assertSame(slot, MachineTransfer.finishedRemainder(first, tile, window));
            first.sharedFluidDemand.clear();
            var next = runWithEighteen();
            next.recordInitialStandingInputFluid("water", 12);
            assertFalse(next.canKeepInput("water"));
            MachineTransfer.reuseInput(next, tile, window, slot, 12, 6);
            slot.setValue(fluid(6), false, false);
            assertTrue(MachineTransfer.leftByUs(tile, window, slot));
            assertTrue(next.canKeepInput("water"));
            // A foreign top-up voids the attribution even if the level matches again later.
            slot.setValue(fluid(7), false, false);
            assertNull(MachineTransfer.finishedRemainder(first, tile, window));
            assertFalse(MachineTransfer.hasFinishedRemainder(first, tile), "a change in volume voids the return");
            assertFalse(MachineTransfer.leftByUs(tile, window, slot));
            slot.setValue(fluid(6), false, false);
            assertFalse(MachineTransfer.leftByUs(tile, window, slot));
        }
    }

    @Test void checksTheFilledCellAndActualSpaceBeforeDeclaringAFluidSafeToCollect() {
        var player = new InventoryPlayer(null);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        var normal = new Cell();
        var safe = new Cell();
        player.setInventorySlotContents(9, new ItemStack(normal));
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        java.util.function.Predicate<ItemStack> canCarry = stack ->
                stack.getItem() == safe && safe.getFluid(stack).amount == 144;
        assertNull(FluidGuiHelper.findCarryableContainer(slots, fluid(144), Map.of(), null, canCarry));
        var group = new ItemStack(safe, 4);
        player.setInventorySlotContents(10, group);
        var fit = FluidGuiHelper.findCarryableContainer(slots, fluid(144), Map.of(), null, canCarry);
        assertNotNull(fit);
        assertSame(group, fit.source().getStack());
        assertFalse(group.hasTagCompound());
        assertNull(FluidGuiHelper.findCarryableContainer(slots, fluid(145), Map.of(), null, canCarry));
        for (int i = 0; i < 36; i++) if (player.getStackInSlot(i) == null)
            player.setInventorySlotContents(i, new ItemStack(normal, 64));
        assertNull(FluidGuiHelper.findCarryableContainer(slots, fluid(144), Map.of(), null, canCarry));
        group.stackSize = 1;
        assertNotNull(FluidGuiHelper.findCarryableContainer(slots, fluid(144), Map.of(), null, canCarry));
    }

    @Test void selectsThirtyForEighteenWithoutModifyingTheActualCell() {
        var player = new InventoryPlayer(null);
        var window = new ContainerChest(player, new InventoryBasic("chest",false,27));
        var cell = new Cell();
        ItemStack held = new ItemStack(cell);
        cell.fill(held, fluid(30),true);
        player.setInventorySlotContents(9,held);
        var slots = ContainerSlotAdapter.inspect(window,null,null);
        var handler = new FluidSlotSyncHandler(new FluidTank(1000)).canDrainSlot(true).canFillSlot(true);
        var fluid = ItemKey.fluid("water");
        var run = runWithEighteen();
        var machine = run.assignedStation;
        var selected = FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water",18,Map.of(),run,handler);
        assertNotNull(selected);
        assertSame(held,selected.slot.getStack());
        assertEquals(30,cell.getFluid(held).amount);
        assertNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots,"water",18,Map.of(),run,handler.canDrainSlot(false)));
        // 真实空满容器在测试物品栏中完成一次投液、配方消耗与再装回。
        var original = held.copy();
        assertEquals(30,cell.drain(held,30,true).amount);
        var empty = ItemKey.of("test:cell");
        assertEquals(18,run.confirmFluidInput(machine.pos,fluid,30,empty));
        run.collectedOutput = 1;
        run.solidifierSettled = true;
        assertEquals(0,run.remainingFluidsToLoad.get(fluid));
        assertEquals(12,run.borrowedMb);
        assertFalse(run.canReleaseStation());
        var fit = FluidGuiHelper.findDrainContainer(slots,fluid(12),Map.of(),handler.canDrainSlot(true),true);
        assertNotNull(fit);
        assertEquals(12,fit.unitMb());
        assertEquals(12,cell.getFluid(fit.filled()).amount);
        run.confirmReturn(fit.unitMb());
        assertTrue(run.canReleaseStation());
        player.setInventorySlotContents(9,original);
        original.getTagCompound().setInteger("amount",36);
        assertNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots,"water",18,Map.of(),run,handler.canDrainSlot(true)));
    }

    private static ActiveMachineRun diodeRunWithStandingPolymer() {
        var polymer = ItemKey.fluid("water");
        var wire = ItemKey.of("test:fine_wire");
        var diode = ItemKey.of("test:diode");
        var machine = WorldStation.gtMachine(new BlockPos3(3581, 100, 659), "gt.recipe.assembler", "HV Assembler", 3, 1, -1);
        var recipe = new RecipeStep("diode", RecipeStep.Kind.GT_MACHINE, machine.machineId, 1, -1, 200,
                List.of(IngredientSpec.consumed(polymer, 144), IngredientSpec.consumed(wire, 4)),
                List.of(), false, diode, 4, List.of());
        var run = new ActiveMachineRun(new PlannedStage(0, recipe, machine, 4, 16,
                Map.of(polymer, 576, wire, 16), List.of()), 0);
        run.recordInitialStandingInputFluid("water", 524);
        assertEquals(52, run.creditStandingInput(polymer, 524));
        return run;
    }

    @Test void workstationFixedCellsFinishTheLast52LitresWhileProtectingSiblingDemandAndSolidReservations() {
        var mc = org.mockito.Mockito.mock(net.minecraft.client.Minecraft.class);
        mc.thePlayer = org.mockito.Mockito.mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        var player = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        // 定量单元：只能装满 144 L，无法回收 92 L 尾数。
        var fixedCell = new Cell() {
            @Override public int getCapacity(ItemStack s) { return 144; }
            @Override public int fill(ItemStack s, FluidStack f, boolean commit) {
                return f.amount == 144 ? super.fill(s, f, commit) : 0;
            }
        };
        var full23 = new ItemStack(fixedCell, 23);
        fixedCell.fill(full23, fluid(144), true);
        var empty20 = new ItemStack(fixedCell, 20);
        player.setInventorySlotContents(9, full23);
        player.setInventorySlotContents(10, empty20);

        var slots = ContainerSlotAdapter.inspect(window, null, null);
        var backing = new FluidTank(32000);
        backing.setFluid(fluid(524));
        var tank = new FluidSlotSyncHandler(backing).canDrainSlot(true).canFillSlot(true);
        tank.setValue(fluid(524), false, false);

        var run = diodeRunWithStandingPolymer();
        run.sharedFluidDemand.add("water");
        run.sharedFluidDemandMb.put("water", 576);

        // #77 回归：背包有 23 只 144 L 定量单元和 20 只空定量单元，倒入 1 只后仍余 3168 L >= 576 L。
        var chosen = FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 52, Map.of(), run, tank, true);
        assertNotNull(chosen);
        assertSame(full23, chosen.slot.getStack());
        assertEquals(1, chosen.maxPourableCount);
        assertTrue(chosen.keepSharedRemainder);

        // 模拟真实倾倒 1 只单元，核对入账不欠借液且登记本机 92 L 余液。
        var tile = org.mockito.Mockito.mock(net.minecraft.tileentity.TileEntity.class);
        try (var gui = org.mockito.Mockito.mockStatic(FluidGuiHelper.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(List.of(tank));
            var receipt = new MachineTransfer.Fluid(mc, window, tank, full23, fluid(144), ItemKey.fluid("water"),
                    new ItemStack(fixedCell), 144, 1, false, false, true);
            receipt.keepSharedRemainder = chosen.keepSharedRemainder;
            full23.stackSize = 22;
            long liveRemaining = FluidGuiHelper.countUnreservedFluidMb(mc, "water", Map.of());
            assertEquals(22L * 144, liveRemaining);
            assertEquals(52, receipt.confirmInput(run, run.assignedStation.pos, tile, 144,
                    ItemKeyAdapter.fromStack(empty20), true, liveRemaining));
            assertEquals(0, run.borrowedMb);
            assertFalse(run.hasFluidReturns());
            tank.setValue(fluid(92), false, false);
            assertTrue(MachineTransfer.leftByUs(tile, window, tank));
        }

        // 背包余量不足后续工序需求时必须拒绝，严禁挪用后续工序预留。
        var tightRun = diodeRunWithStandingPolymer();
        tightRun.sharedFluidDemand.add("water");
        tightRun.sharedFluidDemandMb.put("water", 576);
        full23.stackSize = 4; // 4 * 144 = 576，倒完 1 只后仅剩 432 < 576
        assertNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 52, Map.of(), tightRun, tank, true));
        var resupply = FluidGuiHelper.sharedSupplyForWholePour(
                slots, ItemKey.fluid("water"), 52, Map.of(), tightRun, tank);
        assertNotNull(resupply);
        assertEquals(144, resupply.missing(576));
        assertEquals(576, resupply.missing(144));
        assertEquals(0, resupply.missing(720));
        assertEquals(0, resupply.missing(2_147_483_648L));

        // 拆堆容器叠合实体预留时禁止重复记账：2 格各 3 只共 6 只，预留 2 只作物品后仅余 4 只（576 L），倒 1 只剩 432 < 576 必拒。
        var stackA = new ItemStack(fixedCell, 3);
        var stackB = new ItemStack(fixedCell, 3);
        fixedCell.fill(stackA, fluid(144), true);
        fixedCell.fill(stackB, fluid(144), true);
        player.setInventorySlotContents(9, stackA);
        player.setInventorySlotContents(10, stackB);
        var cellKey = ItemKeyAdapter.fromStack(stackA);
        assertEquals(4L * 144, FluidGuiHelper.countUnreservedFluidMb(mc, "water", Map.of(cellKey, 2)));
        assertNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 52, Map.of(cellKey, 2), tightRun, tank, true));
        // 仅预留 1 只作物品时，未预留 5 只（720 L），倒 1 只剩 576 L == 576 L，允许且仅倒 1 只。
        var exactSpare = FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 52, Map.of(cellKey, 1), tightRun, tank, true);
        assertNotNull(exactSpare);
        assertEquals(1, exactSpare.maxPourableCount);
        assertTrue(exactSpare.keepSharedRemainder);

        // 若背包有可分装的通用空单元，仍优先走原回收路径（keepSharedRemainder == false），不把可回收余液留在机内。
        player.setInventorySlotContents(11, new ItemStack(new Cell()));
        var recoverable = FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 52, Map.of(cellKey, 1), tightRun, tank, true);
        assertNotNull(recoverable);
        assertFalse(recoverable.keepSharedRemainder);

        // 允许用完末只普通单元，但必须给其他工序留足同种液体。
        var solidifier = runWithEighteen();
        solidifier.sharedFluidDemand.add("water");
        solidifier.sharedFluidDemandMb.put("water", 18);
        var bigFixed = new Cell() {
            @Override public int fill(ItemStack s, FluidStack f, boolean commit) {
                return f.amount == 1000 ? super.fill(s, f, commit) : 0;
            }
        };
        var bigCells = new ItemStack(bigFixed, 4);
        bigFixed.fill(bigCells, fluid(1000), true);
        player.setInventorySlotContents(9, bigCells);
        player.setInventorySlotContents(10, null);
        player.setInventorySlotContents(11, null);
        var last = FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 18, Map.of(), solidifier, tank, true);
        assertNotNull(last);
        assertTrue(last.finishCell);
        assertEquals(1, last.maxPourableCount);
        bigCells.stackSize = 1;
        assertNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 18, Map.of(), solidifier, tank, true));
        assertNull(FluidGuiHelper.sharedSupplyForWholePour(
                slots, ItemKey.fluid("water"), 18, Map.of(), solidifier, tank));
    }

    @Test void assemblerUsesTheSamePartlyFilledTankTwiceToGetAllTheSiliconeBack() {
        var mc = org.mockito.Mockito.mock(net.minecraft.client.Minecraft.class);
        mc.thePlayer = org.mockito.Mockito.mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        var player = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        var tile = org.mockito.Mockito.mock(net.minecraft.tileentity.TileEntity.class);
        var key = ItemKey.fluid("water");
        var station = WorldStation.gtMachine(new BlockPos3(20, 66, 82), "gt.recipe.assembler", "assembler", 1, 1, -1);
        var recipe = new RecipeStep("cable", RecipeStep.Kind.GT_MACHINE, station.machineId, 1, -1, 10,
                List.of(IngredientSpec.consumed(key, 144)), List.of(), false, ItemKey.of("test:cable"), 1, List.of());
        var run = new ActiveMachineRun(new PlannedStage(0, recipe, station, 64, 64, Map.of(key, 9_216), List.of()), 0);
        var backing = new FluidTank(64_000);
        var tank = new FluidSlotSyncHandler(backing).canDrainSlot(true).canFillSlot(true);
        var bulk = new Cell() {
            @Override public int getCapacity(ItemStack s) { return 128_000_000; }
            @Override public int fill(ItemStack s, FluidStack f, boolean commit) {
                int held = getFluid(s) == null ? 0 : getFluid(s).amount;
                int add = Math.min(f.amount, getCapacity(s) - held);
                if (commit) {
                    if (!s.hasTagCompound()) s.setTagCompound(new NBTTagCompound());
                    s.getTagCompound().setInteger("amount", held + add);
                }
                return add;
            }
            @Override public FluidStack drain(ItemStack s, int amount, boolean commit) {
                int held = getFluid(s).amount;
                if (commit) s.getTagCompound().setInteger("amount", Math.max(0, held - amount));
                return fluid(Math.min(amount, held));
            }
        };
        var carrier = new ItemStack(bulk);
        bulk.fill(carrier, fluid(108_432), true);
        player.setInventorySlotContents(9, carrier);
        try (var gui = org.mockito.Mockito.mockStatic(FluidGuiHelper.class, org.mockito.Mockito.CALLS_REAL_METHODS);
             var adapter = org.mockito.Mockito.mockStatic(ItemKeyAdapter.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(List.of(tank));
            adapter.when(() -> ItemKeyAdapter.isBulkFluidCarrier(org.mockito.ArgumentMatchers.any())).thenReturn(true);
            var pour = new MachineTransfer.Fluid(mc, window, tank, carrier, fluid(108_432), key,
                    new ItemStack(bulk), 108_432, 1, true, false, true);
            bulk.drain(carrier, 64_000, true);
            assertEquals(9_216, pour.confirmInput(run, station.pos, tile, 64_000, null, true));
            run.collectedOutput = 64;
            backing.setFluid(fluid(54_784));
            tank.setValue(fluid(54_784), false, false);
            assertSame(tank, MachineTransfer.finishedRemainder(run, tile, window));
            assertFalse(FluidGuiHelper.canDrainInto(tank, carrier));
            ItemStack second = new ItemStack(bulk);
            bulk.fill(second, fluid(5_000), true);
            player.setInventorySlotContents(1, second);
            var refill = MachineTransfer.returnTank(mc, tile, tank.getValue(), Map.of());
            assertNotNull(refill);
            assertEquals(9, refill.inventoryIndex(), "use the original tank, not the first one of the same model");
            assertEquals(9_216, refill.plan().poured());
            assertEquals(44_432, bulk.getFluid(carrier).amount, "simulation must leave the real tank alone");
            var drain = new MachineTransfer.Fluid(mc, window, tank, carrier, tank.getValue(), null,
                    refill.plan().result(), 54_784, 1, false, true, false);
            var clicks = new GuiClickDriver();
            gui.when(() -> FluidGuiHelper.clickFluidSlot(tank, false)).thenReturn(true);
            player.setInventorySlotContents(9, null);
            player.setItemStack(carrier);
            assertEquals(0, drain.advanceRefill(mc, window, tank, clicks));
            bulk.drain(carrier, 9_216, true);
            assertEquals(0, drain.advanceRefill(mc, window, tank, clicks), "wait for the matching tank update");
            gui.verify(() -> FluidGuiHelper.clickFluidSlot(tank, false), times(1));
            backing.setFluid(fluid(64_000));
            tank.setValue(fluid(64_000), false, false);
            assertEquals(0, drain.advanceRefill(mc, window, tank, clicks));
            assertEquals("FLUID_IN", pour.transferKind());
            assertEquals("POUR_THEN_DRAIN", drain.transferKind());
            assertTrue(FluidGuiHelper.canDrainInto(tank, carrier));
            assertEquals(35_216, bulk.getFluid(carrier).amount);
            bulk.fill(carrier, fluid(64_000), true);
            backing.setFluid(null);
            tank.setValue(null, false, false);
            assertEquals(0, drain.advanceRefill(mc, window, tank, clicks));
            player.setItemStack(null);
            player.setInventorySlotContents(9, carrier);
            int received = drain.advanceRefill(mc, window, tank, clicks);
            assertEquals(54_784, received);
            drain.confirmDrain(tile, received);
            assertEquals(99_216, bulk.getFluid(carrier).amount);
            assertEquals(5_000, bulk.getFluid(second).amount);
            assertEquals(64_000, run.getPouredInputFluidMb("water"), "the first return click is not another input");
            assertNull(MachineTransfer.retainedInput(run, tile));
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"true,false,2300", "true,false,117", "false,true,2300"})
    void inputHatchReturnsUnsentCellThenVerifiesConcurrentPour(boolean shared, boolean active, int finalLevel) {
        var mc = mock(net.minecraft.client.Minecraft.class);
        mc.thePlayer = mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        var bag = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var open = new ContainerChest(bag, new InventoryBasic("hatch", false, 27));
        var port = mock(MultiblockWindow.class);
        when(port.container()).thenReturn(open);
        when(port.port()).thenReturn(MultiblockTransfers.Port.INPUT_HATCH);
        when(port.ownerActive(mc)).thenReturn(active);
        var backing = new FluidTank(3000);
        var tank = new FluidSlotSyncHandler(backing).canDrainSlot(true).canFillSlot(true);
        backing.setFluid(fluid(1000));
        tank.setValue(backing.getFluid(), false, false);
        var source = open.getSlot(27);
        var item = new PortableTank();
        var cell = new ItemStack(item);
        item.fill(cell, fluid(1000), true);
        source.putStack(cell);
        var clicks = mock(GuiClickDriver.class);
        when(clicks.isIdle()).thenReturn(true);
        when(clicks.ensureCursorEmpty(mc, open, false, source)).thenAnswer(call -> {
            source.putStack(bag.getItemStack());
            bag.setItemStack(null);
            return true;
        });
        try (var gui = mockStatic(FluidGuiHelper.class, CALLS_REAL_METHODS)) {
            gui.when(() -> FluidGuiHelper.findFluidHandlers(open)).thenReturn(List.of(tank));
            gui.when(() -> FluidGuiHelper.clickFluidSlot(tank, false)).thenReturn(true);
            for (int attempt = 0; attempt < 2; attempt++) {
                var click = new MultiblockFluidClick(mc, clicks, port, tank, source, item.getFluid(cell),
                        null, 1000, false, 0, shared);
                source.putStack(null);
                bag.setItemStack(cell);
                if (attempt == 0) {
                    backing.setFluid(fluid(2700));
                    tank.setValue(backing.getFluid(), false, false);
                    assertEquals(0, click.advance(mc, clicks, false));
                    assertEquals(-1, click.advance(mc, clicks, false));
                    assertSame(cell, source.getStack());
                    assertNull(bag.getItemStack());
                    gui.verify(() -> FluidGuiHelper.clickFluidSlot(tank, false), never());
                    backing.setFluid(fluid(1000));
                    tank.setValue(backing.getFluid(), false, false);
                    continue;
                }
                assertEquals(0, click.advance(mc, clicks, false));
                item.drain(cell, 1000, true);
                backing.setFluid(fluid(finalLevel));
                tank.setValue(backing.getFluid(), false, false);
                assertEquals(0, click.advance(mc, clicks, false));
                assertEquals(0, click.advance(mc, clicks, false));
                assertEquals(1000, click.advance(mc, clicks, false));
                assertNull(bag.getItemStack());
                assertNull(item.getFluid(source.getStack()));
                gui.verify(() -> FluidGuiHelper.clickFluidSlot(tank, false), times(1));
            }
        }
    }

    @Test void privateByproductHatchReturnsLargeTankBeforeReplanningAtHigherLevel() {
        var mc = mock(net.minecraft.client.Minecraft.class);
        mc.thePlayer = mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        var bag = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var open = new ContainerChest(bag, new InventoryBasic("hatch", false, 27));
        var port = mock(MultiblockWindow.class);
        when(port.container()).thenReturn(open);
        when(port.port()).thenReturn(MultiblockTransfers.Port.OUTPUT_HATCH);
        var backing = new FluidTank(4_000_000);
        var tank = new FluidSlotSyncHandler(backing).canDrainSlot(true).canFillSlot(true);
        backing.setFluid(fluid(1000));
        tank.setValue(fluid(1000), false, false);
        var clicks = mock(GuiClickDriver.class);
        when(clicks.isIdle()).thenReturn(true);
        var source = open.getSlot(27);
        var item = new PortableTank();
        var empty = new ItemStack(item);
        source.putStack(empty);
        var filled = empty.copy();
        item.fill(filled, fluid(1000), true);
        try (var gui = mockStatic(FluidGuiHelper.class, CALLS_REAL_METHODS)) {
            gui.when(() -> FluidGuiHelper.findFluidHandlers(open)).thenReturn(List.of(tank));
            gui.when(() -> FluidGuiHelper.clickFluidSlot(tank, false)).thenReturn(true);
            var first = new MultiblockFluidClick(mc, clicks, port, tank, source, tank.getValue(), filled,
                    1000, false, 0, false);
            source.putStack(null);
            bag.setItemStack(empty);
            backing.setFluid(fluid(2000));
            tank.setValue(fluid(2000), false, false);
            assertEquals(0, first.advance(mc, clicks, false));
            when(clicks.ensureCursorEmpty(mc, open, false, source)).thenAnswer(call -> {
                source.putStack(bag.getItemStack());
                bag.setItemStack(null);
                return true;
            });
            assertEquals(-1, first.advance(mc, clicks, false));
            assertSame(empty, source.getStack());
            assertNull(bag.getItemStack());
            gui.verify(() -> FluidGuiHelper.clickFluidSlot(tank, false), never());

            item.fill(filled, fluid(1000), true);
            var next = new MultiblockFluidClick(mc, clicks, port, tank, source, tank.getValue(), filled,
                    2000, false, 0, false);
            source.putStack(null);
            bag.setItemStack(empty);
            assertEquals(0, next.advance(mc, clicks, false));
            gui.verify(() -> FluidGuiHelper.clickFluidSlot(tank, false), times(1));
            // 发包后又产出 500 L，实际全部进入大罐。
            item.fill(empty, fluid(2500), true);
            backing.setFluid(null);
            tank.setValue(null, false, false);
            assertEquals(0, next.advance(mc, clicks, false));
            assertEquals(0, next.advance(mc, clicks, false));
            assertEquals(2500, next.advance(mc, clicks, false));
            assertNull(bag.getItemStack());
        }
    }

    static class PortableTank extends Cell {
        @Override public int getCapacity(ItemStack s) { return 4_000_000; }
        @Override public int fill(ItemStack s, FluidStack f, boolean commit) {
            int before = getFluid(s) == null ? 0 : getFluid(s).amount;
            int gain = Math.min(f.amount, getCapacity(s) - before);
            if (commit) {
                s.setTagCompound(new NBTTagCompound());
                s.getTagCompound().setInteger("amount", before + gain);
            }
            return gain;
        }
        @Override public FluidStack drain(ItemStack s, int amount, boolean commit) {
            int before = getFluid(s).amount;
            int poured = Math.min(before, amount);
            if (commit) {
                if (before == poured) s.setTagCompound(null);
                else s.getTagCompound().setInteger("amount", before - poured);
            }
            return fluid(poured);
        }
    }

    @Test void remainingPlasticCanUseAStoredPartialTankWithoutTakingReservedFluid() {
        var mc = mock(net.minecraft.client.Minecraft.class);
        mc.thePlayer = mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var port = new BlockPos3(2, 3, 4);
        var store = new BlockPos3(1, 2, 3);
        var stored = ItemKey.of("demo:tank#fluid=water", 0).withBulkContents(4_000_000, 20_000, 1);
        var empty = ItemKey.of("demo:tank", 0);
        var loans = mock(MachineInputLoans.class);
        try (var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS);
             var registry = mockStatic(StationRegistry.class)) {
            var stores = mock(StationRegistry.class);
            registry.when(StationRegistry::get).thenReturn(stores);
            when(stores.getFetchSnapshot(anyMap())).thenReturn(Map.of(store, Map.of(stored, 1)));
            adapter.when(() -> ItemKeyAdapter.toStack(empty)).thenAnswer(call -> new ItemStack(new PortableTank()));
            adapter.when(() -> ItemKeyAdapter.toFluidStack(ItemKey.fluid("water"), 20_000)).thenAnswer(call -> fluid(20_000));
            adapter.when(() -> ItemKeyAdapter.isBulkFluidCarrier(any())).thenReturn(true);
            for (int left : List.of(10_832, 32)) {
                var backing = new FluidTank(64_000);
                var tank = new FluidSlotSyncHandler(backing).canDrainSlot(true).canFillSlot(true);
                backing.setFluid(fluid(left));
                tank.setValue(fluid(left), false, false);
                var supply = new com.gtnhrts.production.execution.DrainResupply();
                supply.requestReturn(port, tank.getValue());
                supply.planReturnCarrier(mc, tank, true, Map.of(ItemKey.fluid("water"), 1), loans);
                assertNull(supply.fetch(mc, Map.of()));
                supply.planReturnCarrier(mc, tank, true, Map.of(), loans);
                var pickup = supply.fetch(mc, Map.of());
                assertNotNull(pickup);
                assertEquals(store, pickup.getChestPos());
                assertEquals(1, pickup.remainingUnits(stored));
                assertEquals(left, backing.getFluidAmount());
            }
        }
    }

    @Test void largeTankForSixtyFiveRodsAccountsForExistingLiquidBeforeCasting() {
        var key = ItemKey.fluid("water");
        var mold = ItemKey.of("test:rod_mold");
        var machine = WorldStation.gtMachine(new BlockPos3(1, 2, 3), "gt.recipe.fluidsolidifier", "HV", 3, 3, -1);
        var recipe = new RecipeStep("rod", RecipeStep.Kind.GT_MACHINE, machine.machineId, 3, -1, 100,
                List.of(IngredientSpec.consumed(key, 72), IngredientSpec.nonConsumedCatalyst(mold)),
                null, false, ItemKey.of("test:rod"), 1, List.of());
        var stage = new PlannedStage(0, recipe, machine, 65, 65, Map.of(key, 4680), List.of(mold));
        var bag = new InventoryPlayer(null);
        var slots = ContainerSlotAdapter.inspect(new ContainerChest(bag, new InventoryBasic("test", false, 9)), null, null);
        var item = new PortableTank();
        try (var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS)) {
            adapter.when(() -> ItemKeyAdapter.isBulkFluidCarrier(any())).thenReturn(true);
            for (int initial : List.of(0, 144)) {
                int carried = initial == 0 ? 4896 : 9648;
                var run = new ActiveMachineRun(stage, 0);
                run.catalystsLoaded.add(run.catalystsToLoad.remove(0));
                var tank = new FluidSlotSyncHandler(new FluidTank(64000)).canDrainSlot(true).canFillSlot(true);
                if (initial > 0) {
                    var standing = fluid(initial);
                    ((FluidTank) tank.getFluidTank()).setFluid(standing);
                    tank.setValue(standing, false, false);
                    assertEquals(initial, tank.getFluidTank().getFluidAmount());
                    run.recordInitialStandingInputFluid("water", initial);
                    assertEquals(4536, run.creditStandingInput(key, initial));
                }
                var carrier = new ItemStack(item);
                item.fill(carrier, fluid(carried), true);
                bag.setInventorySlotContents(9, carrier);
                var selected = FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 4680 - initial,
                        Map.of(), run, tank, true, true);
                assertNotNull(selected, "existing " + initial);
                assertTrue(selected.watchMold || selected.finishCell);
                assertEquals(4680 - initial, run.confirmFluidInput(machine.pos, key, carried, null));
                assertEquals(carried + initial - 4680, run.borrowedMb);
                assertEquals(0, run.collectedOutput);
            }
        }
    }

    @Test void steelCellFeedsCopperBlockAndReturnsOnlyTheUnspentMetal() {
        var copper = new Fluid("molten.copper");
        var key = ItemKey.fluid(copper.getName());
        var mold = ItemKey.of("test:block_mold");
        var pos = new BlockPos3(83, 65, -173);
        var machine = WorldStation.gtMachine(pos.offset(1, 0, 0), "gt.recipe.fluidsolidifier", "进阶流体固化器 II", 3, 3, -1);
        var recipe = new RecipeStep("copper", RecipeStep.Kind.GT_MACHINE, machine.machineId, 3, -1, 100,
                List.of(IngredientSpec.consumed(key, 1296), IngredientSpec.nonConsumedCatalyst(mold)),
                null, false, ItemKey.of("test:copper_block"), 1, List.of());
        var stage = new PlannedStage(2, recipe, machine, 1, 1, Map.of(key, 1296), List.of(mold));
        var steel = new Cell() {
            @Override public int getCapacity(ItemStack s) { return 64000; }
            @Override public FluidStack getFluid(ItemStack s) {
                var content = super.getFluid(s);
                if (content == null) return null;
                when(content.getFluid()).thenReturn(copper);
                when(content.copy()).thenAnswer(call -> {
                    var copy = fluid(content.amount);
                    when(copy.getFluid()).thenReturn(copper);
                    return copy;
                });
                when(content.isFluidEqual(any(FluidStack.class))).thenAnswer(c ->
                        ((FluidStack)c.getArgument(0)).getFluid() == copper);
                return content;
            }
            @Override public int fill(ItemStack s, FluidStack f, boolean commit) {
                return f.getFluid() == copper ? super.fill(s, fluid(f.amount), commit) : 0;
            }
        };
        var bag = new InventoryPlayer(null);
        var slots = ContainerSlotAdapter.inspect(new ContainerChest(bag, new InventoryBasic("test", false, 9)), null, null);
        var tank = new FluidSlotSyncHandler(new FluidTank(64000)).canDrainSlot(true).canFillSlot(true);
        try (var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS)) {
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(steel)).thenReturn("gregtech:gt.metaitem.01");
            for (int scenario : List.of(1, 2, 3)) {
                int initial = scenario == 3 ? 144 : 0;
                int blocks = scenario == 2 ? 2 : 1;
                var carrier = new ItemStack(steel, 1, 32405);
                carrier.setTagCompound(new NBTTagCompound());
                carrier.getTagCompound().setInteger("amount", 3072);
                var fetch = new StorageFetchAction(pos, stage.consumedInputs);
                fetch.planFluidPortions(stage, null);
                assertTrue(fetch.fitsPortion(key, carrier, 1296));
                var strict = StorageFetchAction.direct(pos, key, 1296);
                assertFalse(strict.fitsPortion(key, carrier, 1296));
                assertTrue(strict.skipReason().contains("3072"));
                assertTrue(strict.skipReason().contains("1296"));
                assertTrue(strict.skipReason().contains(pos.toString()));
                bag.setInventorySlotContents(9, carrier);
                var run = new ActiveMachineRun(stage, 0);
                run.catalystsLoaded.add(run.catalystsToLoad.remove(0));
                if (initial > 0) {
                    var standing = steel.getFluid(carrier);
                    standing.amount = initial;
                    ((FluidTank) tank.getFluidTank()).setFluid(standing);
                    tank.setValue(standing, false, false);
                    assertEquals(initial, tank.getFluidTank().getFluidAmount());
                    assertTrue(standing.isFluidEqual(tank.getValue()));
                    run.recordInitialStandingInputFluid(copper.getName(), initial);
                    assertEquals(1152, run.creditStandingInput(key, initial));
                }
                var selected = FluidGuiHelper.selectPlayerSlotWithFluid(slots, copper.getName(), 1296 - initial,
                        Map.of(), run, tank, true, true);
                assertNotNull(selected);
                assertTrue(selected.watchMold);
                assertEquals(1, selected.maxPourableCount);
                var poured = steel.drain(carrier, 3072, true);
                assertEquals(1296 - initial, run.confirmFluidInput(machine.pos, key, poured.amount, ItemKeyAdapter.fromStack(carrier)));
                run.meteredCast = true;
                assertEquals(2, run.pickupLimit());
                assertTrue(run.watchingMold());
                run.catalystsLoaded.clear();
                run.solidifierSettled = true;
                run.collectedOutput = blocks;
                poured.amount += initial - blocks * 1296;
                if (blocks == 2) assertTrue(run.reconcileExtraCast(poured.amount));
                assertEquals(initial > 0 ? 1920 : blocks == 1 ? 1776 : 480, poured.amount);
                assertTrue(run.matchesReturnLevel(poured.amount));
                run.confirmReturn(steel.fill(carrier, poured, true));
                assertEquals(3072 + initial - blocks * 1296, steel.getFluid(carrier).amount);
                assertTrue(run.canReleaseStation());
            }
        }
    }

    @Test void materialSearchPrefersSmallCellsAndAllowsOneWholeTank() {
        var mc = mock(net.minecraft.client.Minecraft.class);
        mc.thePlayer = mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        var bag = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var window = new ContainerChest(bag, new InventoryBasic("tank", false, 9));
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        var large = new ItemStack(new Cell() {
            @Override public int getCapacity(ItemStack s) { return 16_000; }
        });
        var small = new ItemStack(new Cell(), 5);
        var source = fluid(64_000);
        var port = new BlockPos3(2, 3, 4);
        var reserve = new com.gtnhrts.production.execution.DrainResupply();
        reserve.requestMaterial(port, source, 4284);
        bag.setInventorySlotContents(9, large);
        try (var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS)) {
            adapter.when(() -> ItemKeyAdapter.isBulkFluidCarrier(large)).thenReturn(true);
            assertTrue(reserve.hasCompatible(mc, Map.of()));
            var quota = new com.gtnhrts.production.execution.DrainResupply();
            quota.request(port, source, false, 0, 5000);
            assertFalse(quota.hasCompatible(mc, Map.of()), "shared output quota");
            var fit = FluidGuiHelper.materialContainer(mc, slots, source, Map.of(), null, 5000);
            assertEquals(16000, fit.unitMb());
            assertSame(large, fit.source().getStack());
            bag.setInventorySlotContents(10, small);
            fit = FluidGuiHelper.materialContainer(mc, slots, source, Map.of(), null, 5000);
            assertSame(small, fit.source().getStack());
            assertEquals(1000, fit.unitMb());
            assertNull(ItemKeyAdapter.getContainedFluid(large));
        }
    }

    @Test void resupplyFetchesOnlyUnreservedTankOrFiveSmallCellsFor4284() {
        var mc = mock(net.minecraft.client.Minecraft.class);
        mc.thePlayer = mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var large = new ItemStack(new Cell() {
            @Override public int getCapacity(ItemStack s) { return 16_000; }
        });
        var small = new ItemStack(new Cell());
        var tank = ItemKey.of("demo:tank", 0);
        var cell = ItemKey.of("IC2:itemFluidCell", 0);
        var port = new BlockPos3(2, 3, 4);
        var store = new BlockPos3(1, 2, 3);
        var supply = new com.gtnhrts.production.execution.DrainResupply();
        supply.requestMaterial(port, fluid(64_000), 4284);
        try (var adapter = mockStatic(ItemKeyAdapter.class);
             var registry = mockStatic(StationRegistry.class)) {
            var stores = mock(StationRegistry.class);
            registry.when(StationRegistry::get).thenReturn(stores);
            when(stores.getFetchSnapshot(anyMap())).thenReturn(Map.of(store, Map.of(tank, 1)));
            adapter.when(ItemKeyAdapter::getUniversalFluidCellKey).thenReturn(cell);
            adapter.when(() -> ItemKeyAdapter.toStack(tank)).thenReturn(large);
            adapter.when(() -> ItemKeyAdapter.toStack(cell)).thenReturn(small);
            adapter.when(() -> ItemKeyAdapter.canSupplyMachineFluid(any(ItemStack.class))).thenReturn(true);
            adapter.when(() -> ItemKeyAdapter.isEmptyFluidContainer(any(ItemStack.class))).thenReturn(true);
            adapter.when(() -> ItemKeyAdapter.isPartialFluidContainer(any(ItemStack.class))).thenReturn(true);
            assertNull(supply.fetch(mc, Map.of(tank, 1)));
            var onlyTank = supply.fetch(mc, Map.of());
            assertNotNull(onlyTank);
            assertEquals(1, onlyTank.remainingUnits(tank));
            when(stores.getFetchSnapshot(anyMap())).thenReturn(Map.of(store, Map.of(tank, 1, cell, 8)));
            var smaller = supply.fetch(mc, Map.of());
            assertNotNull(smaller);
            assertEquals(5, smaller.remainingUnits(cell));
        }
    }

    @Test void onlyProductionMayUseOneOversizedSteelCell() {
        var rubber = new Fluid("molten.rubber");
        var tank = fluid(16_000);
        when(tank.getFluid()).thenReturn(rubber);
        when(tank.copy()).thenAnswer(invocation -> {
            var copy = fluid(tank.amount);
            when(copy.getFluid()).thenReturn(rubber);
            return copy;
        });
        var steel = new Cell() {
            @Override public int getCapacity(ItemStack s) { return 8000; }
            @Override public FluidStack getFluid(ItemStack s) {
                var content = super.getFluid(s);
                if (content != null) {
                    when(content.getFluid()).thenReturn(rubber);
                    when(content.isFluidEqual(tank)).thenReturn(true);
                }
                return content;
            }
            @Override public int fill(ItemStack s, FluidStack f, boolean commit) {
                return f.getFluid() == rubber ? super.fill(s, fluid(f.amount), commit) : 0;
            }
        };
        var cells = new ItemStack(steel, 15, 32405);
        var mc = mock(net.minecraft.client.Minecraft.class);
        mc.thePlayer = mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        var bag = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        bag.setInventorySlotContents(9, cells);
        var slots = ContainerSlotAdapter.inspect(new ContainerChest(bag, new InventoryBasic("tank", false, 9)), null, null);
        var key = ItemKey.fluid("molten.rubber");
        var request = new DirectFetchAction(key, 1000);
        var pos = new BlockPos3(1225, 105, -41);
        var manual = request.beginVisit(pos, null);
        var visit = new StorageFetchAction(pos, Map.of(key, 1000));
        try (var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS);
             var safety = mockStatic(com.gtnhrts.production.execution.HotItemSafetyHelper.class)) {
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(steel)).thenReturn("gregtech:gt.metaitem.01");
            assertTrue(ItemKeyAdapter.isGtLargeFluidCell(cells));
            assertNull(manual.findEmptyFluidContainerGuiSlot(mc, slots, tank, 1000, null, null));
            assertEquals(-1, manual.findEmptyFluidContainerPlayerInvSlot(mc, tank, 1000, true));
            assertEquals(9, visit.findEmptyFluidContainerPlayerInvSlot(mc, tank, 1000, true));
            assertEquals(-1, visit.findEmptyFluidContainerPlayerInvSlot(mc, tank, 1000, false));
            safety.when(() -> com.gtnhrts.production.execution.HotItemSafetyHelper.unsafeCarrier(
                    eq(mc.thePlayer), any())).thenReturn(true);
            assertNull(visit.findEmptyFluidContainerGuiSlot(mc, slots, tank, 1000, null, null));
            safety.reset();
            for (int i = 0; i < 36; i++) if (i != 9) bag.setInventorySlotContents(i, new ItemStack(new Item()));
            assertNull(visit.findEmptyFluidContainerGuiSlot(mc, slots, tank, 1000, null, null));
            bag.setInventorySlotContents(10, null);
            var selected = visit.findEmptyFluidContainerGuiSlot(mc, slots, tank, 1000, null, null);
            assertNotNull(selected);
            assertSame(cells, selected.getStack());
            assertEquals(15, cells.stackSize);
            assertFalse(cells.hasTagCompound());
            assertEquals(8000, FluidGuiHelper.drainFit(slots, selected, tank).unitMb());
            assertEquals(1, GtTankClick.cells(15, 15, 8000, 8000, 16_000, true));
            var small = new ItemStack(new Cell() {
                @Override public int fill(ItemStack s, FluidStack f, boolean commit) {
                    return super.fill(s, fluid(f.amount), commit);
                }
            });
            bag.setInventorySlotContents(10, small);
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(small.getItem())).thenReturn("IC2:itemFluidCell");
            assertSame(small, visit.findEmptyFluidContainerGuiSlot(mc, slots, tank, 1000, null, null).getStack());
            bag.setInventorySlotContents(11, null);
            String old = com.gtnhrts.RtsConfig.preferredFluidContainer;
            // Forge's fixed-container registry is unavailable headlessly. Model the known IC2 sneak interaction.
            try (var fills = mockStatic(TankContainerFill.class, call ->
                    call.getMethod().getName().equals("check") && call.getArgument(0) == small
                            ? TankContainerFill.SNEAK : call.callRealMethod())) {
                for (String preference : List.of("METAL", "gregtech:gt.metaitem.01@32405")) {
                    com.gtnhrts.RtsConfig.preferredFluidContainer = preference;
                    var choice = manual.findEmptyFluidContainerGuiSlot(mc, slots, tank, 1000, null, null);
                    assertNotNull(choice);
                    assertEquals(1000, FluidGuiHelper.drainFit(slots, choice, tank).unitMb(), preference);
                    assertSame(small, choice.getStack(), preference);
                    assertSame(cells, visit.findEmptyFluidContainerGuiSlot(mc, slots, tank, 1000, null, null).getStack());
                    assertEquals(9, visit.findEmptyFluidContainerPlayerInvSlot(mc, tank, 1000, true));
                }
            } finally {
                com.gtnhrts.RtsConfig.preferredFluidContainer = old;
            }
            visit.settleTankFill(key, 8000);
            assertEquals(0, visit.remainingUnits(key));
            assertEquals(1000, request.remaining());
            manual.settleTankFill(key, 1000);
            assertTrue(request.inventoryMatches(300, 1300));
            assertFalse(request.inventoryMatches(300, 8300));
        }
    }

    @Test void surfaceBypassDoesNotClaimAnOldItemEvenAfterTheTankEmpties() {
        var visit = new StorageFetchAction(new BlockPos3(1, 2, 3), Map.of(ItemKey.fluid("water"), 144));
        var open = new ContainerChest(new InventoryPlayer(null), new InventoryBasic("tank", false, 9));
        var backing = new FluidTank(8000);
        var tank = new FluidSlotSyncHandler(backing).canDrainSlot(true);
        try (var gui = mockStatic(FluidGuiHelper.class, CALLS_REAL_METHODS)) {
            gui.when(() -> FluidGuiHelper.findFluidHandlers(open)).thenReturn(List.of(tank));
            assertFalse(visit.bypassTankOutput(open, true));
            tank.setValue(fluid(144), false, false);
            assertFalse(visit.bypassTankOutput(open, false));
            assertTrue(visit.bypassTankOutput(open, true));
            tank.setValue(null, false, false);
            assertTrue(visit.bypassTankOutput(open, true));
        }
    }

    @Test void partialPourCanUseOriginalCarrierOnlyWhenTheBidirectionalInputCanBeStopped() {
        var bag = new InventoryPlayer(null);
        var item = new PortableTank();
        var carrier = new ItemStack(item, 1, 32405);
        item.fill(carrier, fluid(80_000), true);
        bag.setInventorySlotContents(4, carrier);
        var slots = ContainerSlotAdapter.inspect(new ContainerChest(bag, new InventoryBasic("tank", false, 9)), null, null);
        var run = diodeRunWithStandingPolymer();
        run.sharedFluidDemand.add("water");
        run.sharedFluidDemandMb.put("water", 576);
        var backing = new FluidTank(64000);
        backing.setFluid(fluid(524));
        var tank = new FluidSlotSyncHandler(backing).canDrainSlot(true).canFillSlot(true);
        tank.setValue(fluid(524), false, false);
        try (var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS)) {
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(item)).thenReturn("gregtech:gt.metaitem.01");
            assertNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 52, Map.of(), run, tank, true, false));
            assertNotNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 52, Map.of(), run, tank, true, true));
            tank.canDrainSlot(false);
            assertNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 52, Map.of(), run, tank, true, true));
            assertEquals(80_000, item.getFluid(carrier).amount);
        }
    }

    @Test void productionUsesMetalOnlyForVerifiedColumnsAndCanDrainWithoutASourceHint() {
        var mc = mock(net.minecraft.client.Minecraft.class);
        mc.thePlayer = mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        var bag = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var item = new PortableTank();
        var cell = new ItemStack(item, 1, 32405);
        bag.setInventorySlotContents(4, cell);
        var key = ItemKey.fluid("water");
        var visit = new StorageFetchAction(new BlockPos3(1, 2, 3), Map.of(key, 144));
        var window = new ContainerChest(bag, new InventoryBasic("tank", false, 9));
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        try (var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS)) {
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(item)).thenReturn("gregtech:gt.metaitem.01");
            assertEquals(4, visit.findEmptyFluidContainerPlayerInvSlot(mc, fluid(8000), 144, true));
            assertEquals(-1, visit.findEmptyFluidContainerPlayerInvSlot(mc, fluid(8000), 144, false));
            var fit = FluidGuiHelper.findDrainContainer(slots, fluid(144), Map.of());
            assertNotNull(fit);
            assertEquals(144, fit.unitMb());
            for (int i = 9; i < 36; i++) bag.setInventorySlotContents(i, new ItemStack(new Item()));
            item.fill(cell, fluid(500), true);
            assertTrue(FluidGuiHelper.canReturnRefill(slots, fit.source(), fit.filled()));
            bag.setInventorySlotContents(4, null);
            bag.setItemStack(fit.filled());
            var driver = spy(new GuiClickDriver());
            assertFalse(driver.ensureCursorEmpty(mc, window, false, fit.source()));
            verify(driver).enqueueLeftClick(window, fit.source().slotNumber);
            bag.setItemStack(null);
            bag.setInventorySlotContents(4, cell);
            assertEquals(-1, visit.findEmptyFluidContainerPlayerInvSlot(mc, fluid(8000), 144, true));
            assertNull(FluidGuiHelper.findDrainContainer(slots, fluid(144), Map.of()));
            assertEquals(500, item.getFluid(cell).amount);
        }
    }

    @Test void tankPourCreditsOnlyWhatLeftTheCarrierWhenTheMachineConsumesItImmediately() {
        var mc = mock(net.minecraft.client.Minecraft.class);
        mc.thePlayer = mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        var bag = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var window = new ContainerChest(bag, new InventoryBasic("tank", false, 9));
        var tile = mock(net.minecraft.tileentity.TileEntity.class);
        var backing = new FluidTank(16000);
        backing.setFluid(fluid(15000));
        var tank = new FluidSlotSyncHandler(backing).canFillSlot(true);
        tank.setValue(backing.getFluid(), false, false);
        var item = new PortableTank();
        var carrier = new ItemStack(item);
        item.fill(carrier, fluid(4284), true);
        bag.setInventorySlotContents(9, carrier);
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        var clicks = mock(GuiClickDriver.class);
        when(clicks.isIdle()).thenReturn(true);
        try (var gui = mockStatic(FluidGuiHelper.class, CALLS_REAL_METHODS);
             var safety = mockStatic(GtStorageTank.class)) {
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(List.of(tank));
            gui.when(() -> FluidGuiHelper.clickFluidSlot(tank, true)).thenReturn(true);
            safety.when(() -> GtStorageTank.matchesWindow(window, tile)).thenReturn(true);
            safety.when(() -> GtStorageTank.storageCapacity(tile)).thenReturn(16000);
            var click = GtTankClick.put(mc, clicks, window, tile, slots, window.getSlot(9), 1);
            assertNotNull(click);
            assertEquals(0, click.advance(mc, window, tile, clicks));
            bag.setInventorySlotContents(9, null);
            bag.setItemStack(carrier);
            assertEquals(0, click.advance(mc, window, tile, clicks));
            assertEquals(0, click.afterClose(mc));
            item.drain(carrier, 800, true);
            bag.setItemStack(null);
            bag.setInventorySlotContents(9, carrier);
            assertEquals(800, click.afterClose(mc));
            assertEquals(3484, item.getFluid(carrier).amount);
            gui.verify(() -> FluidGuiHelper.clickFluidSlot(tank, true), times(1));
        }
    }

    @Test void gtRefillEmptiesCarrierAndCreditsOnlyOriginalStock() {
        exerciseRefill(20_000, 500_000, 20_000, 500_000, false, false);
    }

    @Test void gtRefillFillsSourceFirstAndReturnsOnlyFreeCapacity() {
        exerciseRefill(2_109_000, 3_000_000, 1_000_000, 1_891_000, false, false);
    }

    @Test void gtRefillCreditsOnlyNetIfAPipeRemovedOneLitre() {
        exerciseRefill(20_000, 500_000, 20_000, 500_000, true, false);
    }

    @Test void outputHatchChecksQuotaBeforePourAndCreditsOnlyNet() {
        exerciseRefill(2_109_000, 3_000_000, 1_000_000, 1_891_000, false, true);
    }

    private void exerciseRefill(int b, int t, int pour, int net, boolean pipe, boolean hatch) {
        var mc = mock(net.minecraft.client.Minecraft.class);
        mc.thePlayer = mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        var player = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        var tile = mock(net.minecraft.tileentity.TileEntity.class);
        var backing = new FluidTank(4_000_000);
        var tank = new FluidSlotSyncHandler(backing).canDrainSlot(true).canFillSlot(true);
        backing.setFluid(fluid(t));
        tank.setValue(fluid(t), false, false);
        var item = new PortableTank();
        var carrier = new ItemStack(item);
        item.fill(carrier, fluid(b), true);
        player.setInventorySlotContents(9, carrier);
        var small = new ItemStack(new Cell());
        player.setInventorySlotContents(10, small);
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        var clicks = mock(GuiClickDriver.class);
        when(clicks.isIdle()).thenReturn(true);
        when(clicks.ensureCursorEmpty(eq(mc), eq(window), eq(false), any(net.minecraft.inventory.Slot.class)))
                .thenAnswer(call -> player.getItemStack() == null);
        try (var gui = mockStatic(FluidGuiHelper.class, CALLS_REAL_METHODS);
             var safety = mockStatic(GtStorageTank.class, CALLS_REAL_METHODS);
             var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS)) {
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(List.of(tank));
            gui.when(() -> FluidGuiHelper.clickFluidSlot(tank, false)).thenReturn(true);
            adapter.when(() -> ItemKeyAdapter.isBulkFluidCarrier(any())).thenAnswer(call ->
                    call.<ItemStack>getArgument(0).getItem() == item);
            var fit = FluidGuiHelper.preferSafeContainer(mc, slots, tank.getValue(), Map.of(), tank, true, net, true);
            assertSame(carrier, fit.source().getStack());
            assertEquals(net, fit.unitMb());
            var fallback = FluidGuiHelper.preferSafeContainer(mc, slots, tank.getValue(), Map.of(), tank, true, net - 1, true);
            assertSame(small, fallback.source().getStack());
            assertSame(small, FluidGuiHelper.preferSafeContainer(mc, slots, tank.getValue(), Map.of(), tank, true, net)
                    .source().getStack(), "input hatch without a controller switch");
            assertNull(GtTankClick.take(mc, clicks, window, tile, slots, fit.source(), tank, 1, net, true));
            safety.when(() -> GtStorageTank.safeForRefill(tile, 4_000_000)).thenReturn(true);
            java.util.function.IntSupplier advance;
            if (hatch) {
                var port = mock(MultiblockWindow.class);
                when(port.port()).thenReturn(MultiblockTransfers.Port.OUTPUT_HATCH);
                when(port.container()).thenReturn(window);
                when(port.tile()).thenReturn(tile);
                var click = new MultiblockFluidClick(mc, clicks, port, tank, fit.source(), tank.getValue(),
                        fit.filled(), net, false, 1000, true);
                assertFalse(click.pouring());
                advance = () -> click.advance(mc, clicks, false);
            } else {
                var click = GtTankClick.take(mc, clicks, window, tile, slots, fit.source(), tank, 1, net, true);
                assertNotNull(click);
                advance = () -> click.advance(mc, window, tile, clicks);
                assertEquals(0, advance.getAsInt());
            }
            player.setInventorySlotContents(9, null);
            player.setItemStack(carrier);
            assertEquals(0, advance.getAsInt());
            assertEquals(pour, item.drain(carrier, pour, true).amount);
            assertEquals(0, advance.getAsInt());
            gui.verify(() -> FluidGuiHelper.clickFluidSlot(tank, false), times(1));
            int middle = t + pour - (pipe ? 1 : 0);
            backing.setFluid(fluid(middle));
            tank.setValue(fluid(middle), false, false);
            int actual = net - (pipe ? 1 : 0);
            assertEquals(0, advance.getAsInt());
            assertEquals(pour + actual, item.fill(carrier, fluid(middle), true));
            backing.setFluid(t == net ? null : fluid(t - net));
            tank.setValue(backing.getFluid(), false, false);
            assertEquals(0, advance.getAsInt());
            player.setItemStack(null);
            player.setInventorySlotContents(9, carrier);
            assertEquals(actual, advance.getAsInt());
            assertEquals(b + actual, item.getFluid(carrier).amount);
            assertEquals((long) b + t - (pipe ? 1 : 0), (long) backing.getFluidAmount() + item.getFluid(carrier).amount);
            gui.verify(() -> FluidGuiHelper.clickFluidSlot(tank, false), times(2));
        }
    }

    @Test void drawerWaitsForBothEndsAndActivationIntervalBeforeRightClickingAgain() {
        var mc = mock(net.minecraft.client.Minecraft.class);
        mc.thePlayer = mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        mc.thePlayer.capabilities = new net.minecraft.entity.player.PlayerCapabilities();
        mc.theWorld = mock(net.minecraft.client.multiplayer.WorldClient.class);
        mc.playerController = mock(net.minecraft.client.multiplayer.PlayerControllerMP.class);
        var inv = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var tile = mock(net.minecraft.tileentity.TileEntity.class);
        var pos = new BlockPos3(1, 2, 3);
        when(mc.theWorld.getTileEntity(1, 2, 3)).thenReturn(tile);
        var item = new PortableTank();
        var carrier = new ItemStack(item);
        item.fill(carrier, fluid(20_000), true);
        inv.setInventorySlotContents(2, carrier);
        var view = new java.util.concurrent.atomic.AtomicReference<>(drawer(500_000));
        var hit = mock(net.minecraft.util.MovingObjectPosition.class);
        var aim = new InputOverrideHandler.AimHit(new com.gtnhrts.navigation.api.Rotation(0, 0), hit);
        var navigation = mock(NavigationEngine.class);
        when(navigation.input()).thenReturn(mock(InputOverrideHandler.class));
        var registry = mock(StationRegistry.class);
        try (var drawers = mockStatic(FunctionalDrawer.class, CALLS_REAL_METHODS);
             var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS);
             var nav = mockStatic(NavigationEngine.class);
             var clicks = mockStatic(InputOverrideHandler.class);
             var stations = mockStatic(StationRegistry.class)) {
            stations.when(StationRegistry::get).thenReturn(registry);
            nav.when(NavigationEngine::get).thenReturn(navigation);
            drawers.when(() -> FunctionalDrawer.tanks(tile)).thenAnswer(call -> view.get());
            drawers.when(() -> FunctionalDrawer.aim(mc, pos, tile, 0)).thenReturn(aim);
            adapter.when(() -> ItemKeyAdapter.isBulkFluidCarrier(any())).thenReturn(true);
            var action = FunctionalDrawerAction.fill(mc, pos, tile, new GuiClickDriver(), view.get(),
                    ItemKey.fluid("water"), 500_000, Map.of(), stack -> true);
            assertNotNull(action);
            assertEquals(2, action.activationCount());
            for (int i = 0; i < 12; i++) action.tick(mc);
            assertTrue(action.pending());
            item.drain(carrier, 20_000, true);
            action.tick(mc);
            view.set(drawer(520_000));
            action.tick(mc);
            for (int i = 0; i < 11; i++) action.tick(mc);
            clicks.verify(() -> InputOverrideHandler.rightClickBlockWithSneak(mc, carrier, 1, 2, 3, 0, null, false), times(1));
            action.tick(mc);
            clicks.verify(() -> InputOverrideHandler.rightClickBlockWithSneak(mc, carrier, 1, 2, 3, 0, null, false), times(2));
            view.set(drawer(0));
            assertEquals(IExecutionStep.Status.RUNNING, action.tick(mc));
            item.fill(carrier, fluid(520_000), true);
            assertEquals(IExecutionStep.Status.DONE, action.tick(mc));
            assertEquals(500_000, action.amount());
            assertEquals(0, inv.currentItem);
            assertFalse(action.pending());
        }
    }

    private static FunctionalDrawer.Tanks drawer(int level) {
        return new FunctionalDrawer.Tanks(List.of(new FunctionalDrawer.Tank(0, level == 0 ? null : fluid(1),
                level, 4_000_000, false)), false, false);
    }

    @Test void workSwitchRequiresFreshOffAndOnReadbacksAndNeverEnablesAnInitiallyStoppedMachine() {
        var control = new MachineProcessAction.RefillSwitch();
        var on = mock(BooleanSyncValue.class);
        var off = mock(BooleanSyncValue.class);
        when(on.getBoolValue()).thenReturn(true);
        assertFalse(control.stop(on));
        verify(on).setBoolValue(false);
        for (int tick = 1; tick < 5; tick++) assertFalse(control.stop(on));
        assertTrue(control.stop(off));
        assertFalse(control.restore(off));
        verify(off).setBoolValue(true);
        for (int tick = 1; tick < 5; tick++) assertFalse(control.restore(off));
        assertTrue(control.restore(on));
        var disabled = mock(BooleanSyncValue.class);
        var initiallyOff = new MachineProcessAction.RefillSwitch();
        assertTrue(initiallyOff.stop(disabled));
        assertTrue(initiallyOff.restore(disabled));
        verify(disabled, never()).setBoolValue(anyBoolean());
    }

    @Test void delayedSwitchRetriesOnceAndHoldsOnlyAtTwentyTicks() {
        var control = new MachineProcessAction.RefillSwitch();
        var on = mock(BooleanSyncValue.class);
        var off = mock(BooleanSyncValue.class);
        when(on.getBoolValue()).thenReturn(true);
        for (int tick = 0; tick < 20; tick++) assertFalse(control.stop(on));
        verify(on, times(2)).setBoolValue(false);
        assertThrows(ClickReceipts.Hold.class, () -> control.stop(on));
        assertTrue(control.stop(off));
        for (int tick = 0; tick < 20; tick++) assertFalse(control.restore(off));
        verify(off, times(2)).setBoolValue(true);
        assertThrows(ClickReceipts.Hold.class, () -> control.restore(off));
    }

    @Test void wholeBulkTankRequiresSpareSupplyAndVerifiedRemainderBeforeTheReturnTrip() {
        var mc = org.mockito.Mockito.mock(net.minecraft.client.Minecraft.class);
        mc.thePlayer = org.mockito.Mockito.mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        var player = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var window = new ContainerChest(player, new InventoryBasic("chest", false, 27));
        // 只能整罐装卸，无法原样接回 31,948 L，必须等工序结束后另取容器。
        var bulk = new Cell() {
            @Override public int getCapacity(ItemStack s) { return 32_000; }
            @Override public int fill(ItemStack s, FluidStack f, boolean commit) {
                return f.amount == getCapacity(s) ? super.fill(s, f, commit) : 0;
            }
        };
        var full = new ItemStack(bulk);
        assertEquals(32_000, bulk.fill(full, fluid(32_000), true));
        player.setInventorySlotContents(9, full);
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        var backing = new FluidTank(64_000);
        backing.setFluid(fluid(524));
        var tank = new FluidSlotSyncHandler(backing).canDrainSlot(true).canFillSlot(true);
        tank.setValue(fluid(524), false, false);
        var run = diodeRunWithStandingPolymer();
        run.sharedFluidDemand.add("water");
        run.sharedFluidDemandMb.put("water", 576);
        var tile = org.mockito.Mockito.mock(net.minecraft.tileentity.TileEntity.class);
        try (var adapter = org.mockito.Mockito.mockStatic(ItemKeyAdapter.class, org.mockito.Mockito.CALLS_REAL_METHODS);
             var gui = org.mockito.Mockito.mockStatic(FluidGuiHelper.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            adapter.when(() -> ItemKeyAdapter.isBulkFluidCarrier(full)).thenReturn(true);
            gui.when(() -> FluidGuiHelper.findFluidHandlers(window)).thenReturn(List.of(tank));
            assertNull(FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 52, Map.of(), run, tank, true));
            var supply = FluidGuiHelper.sharedSupplyForWholePour(
                    slots, ItemKey.fluid("water"), 52, Map.of(), run, tank);
            assertNotNull(supply);
            assertEquals(576, supply.missing(32_000));

            // 另一只不可拆分的同型罐覆盖后续工序，本台只投一只。
            var second = full.copy();
            player.setInventorySlotContents(10, second);
            adapter.when(() -> ItemKeyAdapter.isBulkFluidCarrier(second)).thenReturn(true);
            var selected = FluidGuiHelper.selectPlayerSlotWithFluid(slots, "water", 52, Map.of(), run, tank, true);
            assertNotNull(selected);
            assertEquals(1, selected.maxPourableCount);
            assertTrue(selected.keepSharedRemainder);
            var move = new MachineTransfer.Fluid(mc, window, tank, full, fluid(32_000), ItemKey.fluid("water"),
                    new ItemStack(bulk), 32_000, 1, false, false, true);
            move.keepSharedRemainder = true;
            assertEquals(52, move.confirmInput(run, run.assignedStation.pos, tile, 32_000, null, true, 32_000L));
            run.remainingItemsToLoad.clear();
            run.collectedOutput = 16;
            tank.setValue(fluid(31_948), false, false);
            assertSame(tank, MachineTransfer.finishedRemainder(run, tile, window));
            assertNull(MachineTransfer.retainedInput(run, org.mockito.Mockito.mock(net.minecraft.tileentity.TileEntity.class)));
            // 同一台机器被别人补过液，也绝不按旧数回抽。
            tank.setValue(fluid(31_949), false, false);
            assertNull(MachineTransfer.finishedRemainder(run, tile, window));
            assertNull(MachineTransfer.retainedInput(run, tile));
        }
    }
}
