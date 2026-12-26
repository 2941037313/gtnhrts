package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.ProductionJob;
import com.gtnhrts.production.execution.gui.ChestWindowSync;
import com.gtnhrts.production.execution.gui.ClickReceipts;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import cpw.mods.fml.common.Loader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntityChest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.Map;

import static com.gtnhrts.production.execution.actions.IExecutionStep.Status.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 单击走原版箱子和背包，单独控制服务端回执、窗口丢失和重新同步的时机。 */
class PausedStorageWithdrawalTest {
    private final Minecraft mc = mock(Minecraft.class);
    private final NetHandlerPlayClient link = mock(NetHandlerPlayClient.class);
    private final EntityClientPlayerMP player = mock(EntityClientPlayerMP.class);
    private final InventoryPlayer bag = new InventoryPlayer(player);
    private final InventoryBasic chest = new InventoryBasic("coal", false, 54);
    private final TileEntityChest host = new TileEntityChest();
    private final BlockPos3 pos = new BlockPos3(1, 64, 2);
    private final ItemStack coal = new ItemStack(new Item(), 48);
    private final ItemKey key = ItemKeyAdapter.fromStack(coal);
    private final ClickReceipts receipts = ClickReceipts.live();
    private ContainerChest window;
    private StorageFetchAction fetch;
    private MockedStatic<Loader> loader;
    private MockedStatic<StationRegistry> registry;
    private short sent, confirmed;

    @BeforeEach void start() {
        loader = mockStatic(Loader.class);
        // 无头环境没有 Forge 流体注册表，也不应把模拟库存写入实际仓储缓存。
        registry = mockStatic(StationRegistry.class);
        var stations = mock(StationRegistry.class);
        registry.when(StationRegistry::get).thenReturn(stations);
        receipts.reset();
        mc.theWorld = mock(WorldClient.class);
        when(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(host);
        mc.thePlayer = player;
        player.inventory = bag;
        when(mc.getNetHandler()).thenReturn(link);
        mc.playerController = mock(PlayerControllerMP.class);
        when(mc.playerController.windowClick(anyInt(), anyInt(), anyInt(), anyInt(), same(player))).thenAnswer(call -> {
            int id = call.getArgument(0), slot = call.getArgument(1);
            int button = call.getArgument(2), mode = call.getArgument(3);
            assertSame(window, player.openContainer);
            assertEquals(window.windowId, id);
            var result = window.slotClick(slot, button, mode, player);
            receipts.sent(link, id, slot, button, mode, ++sent);
            return result;
        });
        chest.setInventorySlotContents(19, coal.copy());
        // 故障快照里同箱还有三组煤，不能用“非空箱”代替本次窗口收到 S30 的证据。
        chest.setInventorySlotContents(20, new ItemStack(coal.getItem(), 64));
        chest.setInventorySlotContents(21, new ItemStack(coal.getItem(), 64));
        chest.setInventorySlotContents(22, new ItemStack(coal.getItem(), 19));
        ClickReceipts.enterDispatch();
    }

    @AfterEach void stop() {
        ClickReceipts.leaveDispatch();
        receipts.reset();
        registry.close();
        loader.close();
    }

    private void open(int id) {
        player.openContainer = window = new ContainerChest(bag, chest);
        window.windowId = id;
        fetch.bindFetchWindow(window);
    }

    private void pickup(int need) {
        fetch = new StorageFetchAction(pos, Map.of(key, need));
        open(89);
        ChestWindowSync.applied(window, 89, 90);
        assertEquals(RUNNING, fetch.tick(mc));
        assertEquals(1, sent);
        assertEquals(48, bag.getItemStack().stackSize);
        assertNull(chest.getStackInSlot(19));
    }

    private void acknowledge() {
        if (sent == confirmed) return;
        while (confirmed < sent) receipts.confirmed(link, window.windowId, ++confirmed, true);
        assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, window, window.windowId));
        receipts.reset();
    }

    private void reopen(int keep) {
        acknowledge();
        for (int i = 0; i < keep && keep < 48; i++) window.slotClick(65, 1, 0, player);
        window.slotClick(keep == 48 ? 65 : 19, 0, 0, player);
        assertNull(bag.getItemStack());
        player.openContainer = null;
        assertEquals(RUNNING, fetch.tick(mc));
        open(91);
    }

    private void complete() {
        for (int i = 0; i < 100; i++) {
            acknowledge();
            var state = fetch.tick(mc);
            if (state == DONE) return;
            assertEquals(RUNNING, state, fetch.getFailureReason());
        }
        fail(fetch.diagnosticDetail());
    }

    @Test void pauseBeforeFirstAckFinishesOnlyTheStartedSplit() throws Exception {
        pickup(1);
        var input = IngredientSpec.consumed(key, 1);
        var recipe = new RecipeStep("test", RecipeStep.Kind.CRAFTING_2X2, "inventory", 0, -1, 1,
                List.of(input), List.of(input), false, key, 1, List.of());
        var stage = new ProductionPlan.PlannedStage(0, recipe, null, 1, 1, Map.of(key, 1), List.of());
        var job = new ProductionJob(ProductionPlan.ok(key, 1, List.of(stage), Map.of(), Map.of(), null));
        var step = ProductionJob.class.getDeclaredField("activeStep");
        step.setAccessible(true);
        step.set(job, fetch);
        job.pauseByUser(mc);
        for (int i = 0; i < 10; i++) job.tick(mc);
        assertEquals(1, sent);
        for (int i = 0; i < 35; i++) {
            acknowledge();
            job.tick(mc);
        }
        assertTrue(job.isUserPaused());
        assertEquals(3, sent);
        assertNull(bag.getItemStack());
        assertEquals(47, chest.getStackInSlot(19).stackSize);
        assertEquals(1, StorageFetchAction.countInPlayerMainInv(mc, key));
        job.resumeFromPause();
        complete();
        assertEquals(3, sent);
        assertEquals(1, fetch.getTotalFetchedCount());
    }

    @Test void wholeStackInBagAfterReopenIsCreditedOnceAfterSync() {
        pickup(1);
        fetch.pauseSplit();
        reopen(48);
        for (int i = 0; i < 8; i++) assertEquals(RUNNING, fetch.tick(mc));
        assertEquals(1, fetch.remainingUnits(key));
        ChestWindowSync.applied(window, 91, 90);
        complete();
        assertEquals(0, fetch.remainingUnits(key));
        assertEquals(48, fetch.getTotalFetchedCount());
        assertEquals(48, bag.mainInventory[20].stackSize);
        assertEquals(1, sent);
    }

    @Test void allReturnedReplansWithoutReplayingOldClicks() {
        pickup(1);
        fetch.pauseSplit();
        reopen(0);
        ChestWindowSync.applied(window, 91, 90);
        complete();
        assertEquals(4, sent);
        assertEquals(47, chest.getStackInSlot(19).stackSize);
        assertEquals(1, fetch.getTotalFetchedCount());
        assertNull(bag.getItemStack());
    }

    @Test void onlyMissingAmountIsTakenAfterPartialReturn() {
        pickup(4);
        fetch.pauseSplit();
        reopen(3);
        ChestWindowSync.applied(window, 91, 90);
        complete();
        assertEquals(44, chest.getStackInSlot(19).stackSize);
        assertEquals(4, fetch.getTotalFetchedCount());
        assertEquals(4, StorageFetchAction.countInPlayerMainInv(mc, key));
    }

    @Test void manualPlacementInOriginalWindowDiscardsQueuedClicks() {
        pickup(1);
        fetch.pauseSplit();
        acknowledge();
        window.slotClick(65, 0, 0, player);
        fetch.finishPausedSplit(mc);
        complete();
        assertEquals(1, sent);
        assertEquals(48, fetch.getTotalFetchedCount());
        assertNull(bag.getItemStack());
    }

    @Test void changedTargetDuringPauseDoesNotSwapOrOverwrite() {
        pickup(1);
        fetch.pauseSplit();
        acknowledge();
        // 原版玩家槽从第 9 格开始。占满所有可用目标格，避免假定自动选槽顺序。
        for (int i = 0; i < 36; i++) bag.mainInventory[i] = new ItemStack(new Item());
        for (int i = 0; i < 15; i++) fetch.finishPausedSplit(mc);
        assertEquals(1, sent);
        assertEquals(48, bag.getItemStack().stackSize);
        assertThrows(ClickReceipts.Hold.class, () -> fetch.tick(mc));
    }

    @Test void differentChestAtSameCoordinatesCannotAuthorizeRecovery() {
        pickup(1);
        fetch.pauseSplit();
        reopen(48);
        ChestWindowSync.applied(window, 91, 90);
        when(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(new TileEntityChest());
        assertThrows(ClickReceipts.Hold.class, () -> fetch.tick(mc));
        assertEquals(1, sent);
        assertEquals(0, fetch.getTotalFetchedCount());
    }

    private void expectReview() {
        ChestWindowSync.applied(window, 91, 90);
        assertThrows(ClickReceipts.Hold.class, () -> {
            for (int i = 0; i < 45; i++) fetch.tick(mc);
        });
        assertEquals(1, sent);
        assertEquals(0, fetch.getTotalFetchedCount());
        assertEquals(1, fetch.remainingUnits(key));
    }

    @Test void sameAmountWithDifferentTagsIsNotDelivery() {
        pickup(1);
        fetch.pauseSplit();
        reopen(48);
        var tag = new NBTTagCompound();
        tag.setInteger("variant", 5);
        bag.mainInventory[20].setTagCompound(tag);
        expectReview();
    }

    @Test void noCreditForAnUnconfirmedPickupEvenIfBothTotalsMatch() {
        pickup(1);
        fetch.pauseSplit();
        receipts.reset();
        confirmed = sent;
        reopen(48);
        expectReview();
    }

    @Test void unrelatedMovementCannotIncreaseTheConfirmedPickup() {
        pickup(1);
        fetch.pauseSplit();
        reopen(48);
        chest.getStackInSlot(20).stackSize--;
        bag.mainInventory[20].stackSize++;
        expectReview();
    }

    @Test void withoutExplicitPauseOverdeliveryStillStopsTheOrder() {
        pickup(1);
        reopen(48);
        expectReview();
    }
}
