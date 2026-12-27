package com.gtnhrts.dev;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.gui.ClickReceipts;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import gregtech.api.enums.Materials;
import gregtech.api.enums.OrePrefixes;
import gregtech.api.util.GTOreDictUnificator;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.ContainerFurnace;
import net.minecraft.inventory.ICrafting;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.FurnaceRecipes;
import net.minecraft.network.play.server.S2FPacketSetSlot;
import net.minecraft.tileentity.TileEntityFurnace;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;

import java.util.Arrays;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/** 一次真实盘点及一张熔炼订单。可选场景会在第二次收货时补送一帧延迟的背包槽位。 */
final class FurnaceBatchE2E {
    private static final int FURNACES = 8, SMALL_ORDER = 16;
    private final boolean small;
    private int activeOvens, total, each, largest;
    private static final int SPARE = 4;
    private final ItemKey coal = ItemKeyAdapter.fromStack(new ItemStack(Items.coal));
    private ItemKey raw, product;
    private RecipeStep recipe;
    private BlockPos3 source;
    private List<BlockPos3> furnaces;
    private int perFurnace, readyAt, idle, beforeOrder;
    private boolean indexing, ordered;
    private volatile String error;
    private volatile Sample sample;
    private final DelayedReceipt delay;
    private final boolean delayedOpen;
    private OpenLatency latency;

    FurnaceBatchE2E(String scenario) {
        delay = "furnace_receipt_e2e".equalsIgnoreCase(scenario) ? new DelayedReceipt() : null;
        delayedOpen = "window_delay_e2e".equalsIgnoreCase(scenario);
        small = delayedOpen || "furnace_small_e2e".equalsIgnoreCase(scenario);
    }

    // 以下计数只在集成服线程更新。窗口对象比可能循环使用的窗口编号可靠。
    private Container previous;
    private int chestOpens, furnaceOpens, peak;
    private final int[] firstInput = new int[FURNACES], firstFuel = new int[FURNACES];
    private final int[] visits = new int[FURNACES];
    private record Sample(int opens, int visits, int peak, String first, boolean loaded, boolean visitsMatch,
                          int boxRaw, int boxCoal, int bagRaw, int bagCoal, int products,
                          int furnaceItems, boolean clear) {}

    boolean tick(Minecraft mc, int tick, Queue<Runnable> server, BiConsumer<Boolean, String> check) {
        boolean done = true;
        try {
            if (latency != null) latency.tick(mc);
            done = advance(mc, tick, server, check);
            return done;
        } finally {
            if (done && latency != null) {
                latency.release();
                MinecraftForge.EVENT_BUS.unregister(latency);
                latency = null;
            }
        }
    }

    private boolean advance(Minecraft mc, int tick, Queue<Runnable> server, BiConsumer<Boolean, String> check) {
        var jobs = TaskManager.get();
        if (error != null) throw new IllegalStateException(error);
        if (tick > 4200) throw new IllegalStateException("Furnace order timeout " + sample + " " + jobs.getLastNotice());
        if (source == null) {
            var recipes = InGameRecipeSource.get();
            recipes.triggerAsyncWarmup();
            if (!recipes.isIndexed()) return false;
            int burn = TileEntityFurnace.getItemBurnTime(new ItemStack(Items.coal));
            if (burn <= 0) throw new IllegalStateException("No coal burn time");
            selectRecipe(recipes, burn);
            perFurnace = 1 + (largest * recipe.durationTicks - 1) / burn;
            if (perFurnace <= 0 || perFurnace * activeOvens + SPARE > 64)
                throw new IllegalStateException("Unexpected fuel requirement " + perFurnace);
            var p = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            source = p.offset(0, 0, -2);
            furnaces = List.of(p.offset(-2, 0, -1), p.offset(-2, 0, 0), p.offset(-2, 0, 1), p.offset(-1, 0, 2),
                    p.offset(1, 0, 2), p.offset(2, 0, 1), p.offset(2, 0, 0), p.offset(2, 0, -1));
            server.add(this::prepare);
            readyAt = tick + 50;
            return false;
        }
        server.add(this::observe);
        Sample s = sample;
        if (tick < readyAt || s == null) return false;
        if (delay != null) delay.observeClient(mc);
        int fuel = perFurnace * activeOvens;
        if (!indexing) {
            var registry = StationRegistry.get();
            registry.scanAroundPlayer();
            boolean ready = furnaces.stream().map(registry::getStationAt)
                    .allMatch(st -> st != null && st.type == StationType.VANILLA_FURNACE)
                    && s.boxRaw == total && s.boxCoal == fuel + SPARE && s.furnaceItems == 0
                    && s.bagRaw == 0 && s.bagCoal == 0 && s.products == 0 && s.clear;
            check.accept(ready, "Eight empty furnaces, one chest, " + recipe.recipeId + ", " + s);
            if (!ready) return true;
            mc.displayGuiScreen(new LiquidCommanderScreen(LiquidCommanderScreen.Route.HOME));
            if (delayedOpen) {
                if (!mc.isIntegratedServerRunning() || RtsConfig.storageOpenTimeoutTicks != 40
                        || RtsConfig.storageOpenRetries < 1) throw new IllegalStateException("Expected isolated default client");
                latency = new OpenLatency(source, furnaces);
                MinecraftForge.EVENT_BUS.register(latency);
            }
            indexing = jobs.startStorageIndex(false);
            check.accept(indexing, "Started real storage inspection");
            return !indexing;
        }
        var job = jobs.getActiveJob();
        if (job != null && job.isUserPaused()) {
            check.accept(false, "Furnace order interrupted " + job.getFailureReason() + " " + s);
            return true;
        }
        if (job != null || jobs.terminalBusy()) {
            idle = 0;
            return false;
        }
        if (++idle < 15) return false;
        if (!ordered) {
            beforeOrder = s.opens;
            boolean indexed = beforeOrder > 0 && s.clear && StationRegistry.get().findStoragesContaining(raw).contains(source)
                    && StationRegistry.get().findStoragesContaining(coal).contains(source);
            check.accept(indexed, "Verified raw material and coal in the same source. Inspection opens=" + beforeOrder);
            if (!indexed) return true;
            if (latency != null) {
                check.accept(latency.boxClicks == 2 && beforeOrder == 1,
                        "One denied inspection followed by exactly one successful retry. Clicks=" + latency.boxClicks);
                latency.order = true;
            }
            int row = ProductionQueue.get().addNewEntryWithPinnedRecipe(product, ItemKeyAdapter.toStack(product),
                    total, PinnedRecipeSpec.encodeIndexedChoice(recipe));
            ordered = jobs.startQueueEntry(row);
            check.accept(ordered, "One pinned order of " + total + " products at " + recipe.durationTicks
                    + " ticks each. Expected ovens=" + activeOvens + ", fuel=" + fuel);
            idle = 0;
            return !ordered;
        }
        int opens = s.opens - beforeOrder;
        if (delay != null) {
            check.accept(delay.staleTicks > 0 && delay.rereads == 1 && delay.reconciled && !delay.reclicked,
                    "Second pickup accepted, old bag + empty output for " + delay.staleTicks
                            + " ticks, same furnace rereads=" + delay.rereads + ", corrected=" + delay.reconciled
                            + ", repeated click=" + delay.reclicked);
        }
        check.accept(opens == 1, "Supply chest opens after indexing=" + opens);
        int expectedVisits = 2 * activeOvens + (delay == null ? 0 : 1);
        if (latency != null) {
            check.accept(latency.boxClicks == 3 && latency.ovenClicks == expectedVisits && latency.delays == 2
                            && !latency.popup && !latency.timedOut,
                    "Server held first supply chest and furnace for 75/125 client ticks. No repeat, no visible GUI. "
                            + "Chest clicks including denied inspection=" + latency.boxClicks + ", oven clicks="
                            + latency.ovenClicks + ", delays=" + latency.delays + ", popup=" + latency.popup
                            + ", timeout=" + latency.timedOut);
        }
        check.accept(s.visitsMatch && s.visits == expectedVisits,
                "One load and one pickup per active furnace, plus only the injected reread if applicable. "
                        + "Expected=" + expectedVisits + ", actual=" + s.visits + ", " + s.first);
        check.accept(s.loaded, "First loaded visit to each furnace " + s.first);
        check.accept(s.peak == activeOvens, "Furnaces cooking simultaneously=" + s.peak);
        check.accept(s.boxCoal == SPARE && s.bagCoal == 0 && count(mc.thePlayer.inventory, coal) == 0
                        && s.furnaceItems == 0, "Consumed exactly " + fuel + " coal, left the spare coal in storage. " + s);
        check.accept(s.products == total && s.boxRaw == 0 && s.bagRaw == 0 && count(mc.thePlayer.inventory, raw) == 0
                        && count(mc.thePlayer.inventory, product) == total && s.clear
                        && mc.thePlayer.inventory.getItemStack() == null,
                "All products delivered, no inputs left and both cursors empty. " + s + " " + jobs.getLastNotice());
        return true;
    }

    /** Only registered for this isolated integrated-server test. Delay real requests, never fabricate a GUI or receipt. */
    public static final class OpenLatency {
        private final BlockPos3 box;
        private final List<BlockPos3> ovens;
        private volatile boolean order, timedOut;
        private volatile int boxClicks, ovenClicks, delays;
        private volatile CountDownLatch gate;
        private int remaining;
        private boolean popup;

        OpenLatency(BlockPos3 box, List<BlockPos3> ovens) {
            this.box = box;
            this.ovens = ovens;
        }

        @SubscribeEvent
        public void onUse(PlayerInteractEvent event) {
            if (event.world.isRemote || event.action != PlayerInteractEvent.Action.RIGHT_CLICK_BLOCK) return;
            var pos = new BlockPos3(event.x, event.y, event.z);
            if (box.equals(pos)) {
                if (++boxClicks == 1) event.setCanceled(true);
                else if (order && boxClicks == 3) hold(75);
            } else if (order && ovens.contains(pos) && ++ovenClicks == 1) {
                hold(125);
            }
        }

        private void hold(int ticks) {
            var current = new CountDownLatch(1);
            remaining = ticks;
            delays++;
            gate = current;
            try {
                if (!current.await(12, TimeUnit.SECONDS)) timedOut = true;
            } catch (InterruptedException e) {
                timedOut = true;
                Thread.currentThread().interrupt();
            }
        }

        void tick(Minecraft mc) {
            if (mc.currentScreen instanceof net.minecraft.client.gui.inventory.GuiChest
                    || mc.currentScreen instanceof net.minecraft.client.gui.inventory.GuiFurnace) popup = true;
            if (gate != null && --remaining <= 0) release();
        }

        void release() {
            var current = gate;
            gate = null;
            if (current != null) current.countDown();
        }
    }

    private void selectRecipe(InGameRecipeSource recipes, int burn) {
        for (var stack : new ItemStack[]{GTOreDictUnificator.get(OrePrefixes.dust, Materials.Iron, 1),
                new ItemStack(Items.clay_ball), new ItemStack(Blocks.cobblestone)}) {
            if (stack == null) continue;
            var result = FurnaceRecipes.smelting().getSmeltingResult(stack);
            if (result == null || result.stackSize != 1) continue;
            raw = ItemKeyAdapter.fromStack(stack);
            product = ItemKeyAdapter.fromStack(result);
            recipe = recipes.enabledProductionRecipes(product).stream().filter(r -> r.kind == RecipeStep.Kind.SMELTING
                    && r.primaryOutputCount == 1 && r.inputs.size() == 1 && r.inputs.get(0).count == 1
                    && r.inputs.get(0).accepts(raw)).findFirst().orElse(null);
            if (recipe == null || recipe.durationTicks <= 0) continue;
            // Keep eight full ovens even when CutCorners doubles throughput. The small order stays at 16.
            int full = Math.max(1, burn / recipe.durationTicks);
            total = small ? SMALL_ORDER : FURNACES * full;
            activeOvens = Math.min(FURNACES, 1 + (total - 1) / full);
            each = total / activeOvens;
            largest = 1 + (total - 1) / activeOvens;
            // Injecting the delayed receipt requires both outputs to merge into the same player slot.
            if (stack.getMaxStackSize() >= largest && result.getMaxStackSize() >= largest * (delay == null ? 1 : 2))
                return;
        }
        throw new IllegalStateException("Missing a one-for-one vanilla smelting recipe");
    }

    private void prepare() {
        try {
            var world = DimensionManager.getWorld(0);
            var player = (EntityPlayer) world.playerEntities.get(0);
            player.inventory.clearInventory(null, -1);
            player.inventoryContainer.detectAndSendChanges();
            for (var p : furnaces) world.setBlock(p.x, p.y, p.z, Blocks.furnace);
            var box = GtE2EScenario.resetTestChest(world, source);
            int slot = 0;
            for (int left = total; left > 0;) {
                var stack = ItemKeyAdapter.toStack(raw, Math.min(left, box.getInventoryStackLimit()));
                if (stack == null || stack.stackSize <= 0 || slot >= box.getSizeInventory() - 1)
                    throw new IllegalStateException("Could not fit " + total + " inputs in the supply chest");
                box.setInventorySlotContents(slot++, stack);
                left -= stack.stackSize;
            }
            box.setInventorySlotContents(slot, new ItemStack(Items.coal, perFurnace * activeOvens + SPARE));
            box.markDirty();
        } catch (RuntimeException | LinkageError e) {
            error = "Furnace setup failed " + e;
        }
    }

    private void observe() {
        try {
            var world = DimensionManager.getWorld(0);
            var player = (EntityPlayer) world.playerEntities.get(0);
            var box = (IInventory) world.getTileEntity(source.x, source.y, source.z);
            var open = player.openContainer;
            if (open != previous) {
                if (open instanceof ContainerChest chest && chest.getLowerChestInventory() == box) chestOpens++;
                if (open instanceof ContainerFurnace furnace) {
                    furnaceOpens++;
                    if (delay != null) delay.opened((EntityPlayerMP) player, furnace);
                }
            }
            int active = 0, left = 0;
            boolean visitsMatch = true;
            for (int i = 0; i < furnaces.size(); i++) {
                var p = furnaces.get(i);
                var tile = (TileEntityFurnace) world.getTileEntity(p.x, p.y, p.z);
                if (open != previous && open instanceof ContainerFurnace furnace && furnace.getSlot(0).inventory == tile)
                    visits[i]++;
                int input = count(tile, raw), fuel = count(tile, coal), output = count(tile, product);
                left += input + fuel + output;
                if (tile.isBurning() && tile.furnaceCookTime > 0 && input > 0) active++;
                // 等首次投料的窗口关闭，避免把拆分物品时的暂态数量当成整炉投料。
                if (open != previous && previous instanceof ContainerFurnace furnace
                        && furnace.getSlot(0).inventory == tile && firstInput[i] == 0 && input + output > 0) {
                    firstInput[i] = input + output;
                    firstFuel[i] = fuel + (tile.isBurning() ? 1 : 0);
                }
                int expected = firstInput[i] == 0 ? 0 : 2;
                if (delay != null && delay.original == tile) expected++;
                visitsMatch &= visits[i] == expected;
            }
            previous = open;
            peak = Math.max(peak, active);
            boolean loaded = Arrays.stream(firstInput).filter(n -> n > 0).count() == activeOvens
                    && Arrays.stream(firstInput).sum() == total;
            for (int i = 0; i < FURNACES; i++)
                loaded &= firstInput[i] == 0 && firstFuel[i] == 0
                        || (firstInput[i] == each || firstInput[i] == largest) && firstFuel[i] == perFurnace;
            var bag = player.inventory;
            sample = new Sample(chestOpens, furnaceOpens, peak,
                    "input=" + Arrays.toString(firstInput) + ", fuel=" + Arrays.toString(firstFuel)
                            + ", visits=" + Arrays.toString(visits), loaded, visitsMatch,
                    count(box, raw), count(box, coal), count(bag, raw), count(bag, coal), count(bag, product),
                    left, bag.getItemStack() == null && open == player.inventoryContainer);
        } catch (RuntimeException | LinkageError e) {
            error = "Furnace observation failed " + e;
        }
    }

    private static int count(IInventory inventory, ItemKey key) {
        int n = 0;
        for (int i = 0; i < inventory.getSizeInventory(); i++) {
            var stack = inventory.getStackInSlot(i);
            if (stack != null && ItemKeyAdapter.stackMatches(stack, key)) n += stack.stackSize;
        }
        return n;
    }

    /**
     * 仅给测试世界第二个收货窗口附加一个原版容器观察者。先保存点击前的真实背包槽位，
     * 等服务端接受 Shift 且确认实收后，再将这帧旧显示送达。绝不改背包、机器或交易回执。
     * 后续只有原版重开时的整窗同步可以修正显示。
     */
    private final class DelayedReceipt implements ICrafting {
        private EntityPlayerMP owner;
        private IInventory original;
        private S2FPacketSetSlot oldSlot;
        private int slot;
        private volatile int delayedWindow = -1, freshWindow = -1, rereads;
        private int staleTicks;
        private boolean reconciled, reclicked;

        void opened(EntityPlayerMP player, ContainerFurnace furnace) {
            var source = furnace.getSlot(2);
            if (original != null) {
                if (source.inventory == original && delayedWindow >= 0) {
                    rereads++;
                    freshWindow = furnace.windowId;
                }
                return;
            }
            if (count(player.inventory, product) != each || !source.getHasStack()
                    || source.getStack().stackSize != each || !ItemKeyAdapter.stackMatches(source.getStack(), product)) return;
            for (int i = 3; i < furnace.inventorySlots.size(); i++) {
                var target = furnace.getSlot(i);
                if (target.inventory != player.inventory || !target.getHasStack() || target.getStack().stackSize != each
                        || !ItemKeyAdapter.stackMatches(target.getStack(), product)) continue;
                owner = player;
                original = source.inventory;
                slot = i;
                oldSlot = new S2FPacketSetSlot(furnace.windowId, slot, target.getStack());
                furnace.addCraftingToCrafters(this);
                return;
            }
        }

        @Override public void sendSlotContents(Container window, int index, ItemStack stack) {
            if (index != slot || delayedWindow >= 0 || !owner.isChangingQuantityOnly || window != owner.openContainer
                    || window.getSlot(2).getHasStack() || stack == null || stack.stackSize != 2 * each
                    || !ItemKeyAdapter.stackMatches(stack, product)) return;
            delayedWindow = window.windowId;
            owner.playerNetServerHandler.sendPacket(oldSlot);
        }

        @Override public void sendContainerAndContentsToPlayer(Container window, List<ItemStack> contents) {}
        @Override public void sendProgressBarUpdate(Container window, int id, int value) {}

        void observeClient(Minecraft mc) {
            if (!(mc.thePlayer.openContainer instanceof ContainerFurnace open)) return;
            if (open.windowId == freshWindow && ClickReceipts.live().owns(open)) reclicked = true;
            if (open.getSlot(2).getHasStack() || ClickReceipts.live().unsettled()
                    || mc.thePlayer.inventory.getItemStack() != null) return;
            int bag = count(mc.thePlayer.inventory, product);
            if (open.windowId == delayedWindow && bag == each) staleTicks++;
            if (open.windowId == freshWindow && bag == 2 * each) reconciled = true;
        }
    }
}
