package com.gtnhrts.dev;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.GtCraftTools;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageAccessConfig.TransferMode;
import gregtech.api.enums.ItemList;
import gregtech.api.enums.Materials;
import gregtech.api.enums.OrePrefixes;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.util.GTOreDictUnificator;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.common.DimensionManager;

import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.function.BiConsumer;

/** Run only in the development harness's isolated integrated-server world. */
final class OrderStorageE2E {
    private static final int HIGH = 125;
    private static final int LOW = -42;
    private final ItemKey mortar = GtCraftTools.Role.MORTAR.key();
    private final ItemKey hammer = GtCraftTools.Role.HARD_HAMMER.key();
    private final ItemKey clay = ItemKeyAdapter.fromStack(new ItemStack(Blocks.clay));
    private final ItemKey powder = material(OrePrefixes.dust, Materials.Clay);
    private final ItemKey coal = ItemKeyAdapter.fromStack(new ItemStack(Items.coal));
    private final ItemKey coalDust = material(OrePrefixes.dust, Materials.Coal);
    private final ItemKey ingot = material(OrePrefixes.ingot, Materials.Invar);
    private final ItemKey rod = material(OrePrefixes.stick, Materials.Invar);
    private BlockPos3 source, high, blocked, lathe, removed, takeOnly;
    private RecipeStep grind, turn, grindOwned;
    private RecipeStep.ItemAmount extra;
    private int next, stage, idle;
    private volatile String error;
    private volatile Sample sample;
    private boolean borrowed, sawExtra;
    private boolean replacingSource;
    private int fullExtras;
    private TileEntity lendingChest;
    private Runnable restoreSettings, restoreAccess;

    private record Sample(int boxTools, int bagTools, int ownHammers, int otherTools, int powder,
                          int rods, int bagExtras, int highExtras, int lowExtras, int blockedExtras,
                          int coal, int coalDust, boolean clear, int removedExtras, int takeOnlyExtras) {}

    private static ItemKey material(OrePrefixes form, Materials material) {
        return ItemKeyAdapter.fromStack(GTOreDictUnificator.get(form, material, 1));
    }

    boolean tick(Minecraft mc, int tick, Queue<Runnable> server, BiConsumer<Boolean, String> check) {
        boolean done = true;
        try {
            done = advance(mc, tick, server, check);
            return done;
        } finally {
            if (done && restoreSettings != null) restoreSettings.run();
            if (done && restoreAccess != null) restoreAccess.run();
        }
    }

    private boolean advance(Minecraft mc, int tick, Queue<Runnable> server, BiConsumer<Boolean, String> check) {
        var jobs = TaskManager.get();
        if (error != null) throw new IllegalStateException(error);
        if (tick > 3200) throw new IllegalStateException("Return stage " + stage + " " + sample + " " + jobs.getLastNotice());
        if (stage == 0) {
            var recipes = InGameRecipeSource.get();
            recipes.triggerAsyncWarmup();
            if (!recipes.isIndexed()) return false;
            grind = recipes.enabledProductionRecipes(powder).stream()
                    .filter(r -> r.isCraftingRecipe() && r.inputs.size() == 2 && r.inputs.stream().anyMatch(i -> i.accepts(clay))
                            && r.inputs.stream().anyMatch(i -> i.accepts(mortar))).findFirst().orElseThrow();
            grindOwned = recipes.enabledProductionRecipes(coalDust).stream()
                    .filter(r -> r.isCraftingRecipe() && r.inputs.size() == 2 && r.inputs.stream().anyMatch(i -> i.accepts(coal))
                            && r.inputs.stream().anyMatch(i -> i.accepts(mortar))).findFirst().orElseThrow();
            turn = recipes.enabledProductionRecipes(rod).stream()
                    .filter(r -> "gt.recipe.lathe".equals(r.machineId) && r.inputs.stream().anyMatch(i -> i.accepts(ingot))
                            && r.extraOutputs.stream().anyMatch(e -> !e.item.isFluid() && !e.item.equals(rod)))
                    .findFirst().orElseThrow(() -> new IllegalStateException("Missing Invar lathe recipe with solid byproduct"));
            extra = turn.extraOutputs.stream().filter(e -> !e.item.isFluid() && !e.item.equals(rod)).findFirst().orElseThrow();
            var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            source = feet.offset(0, 0, -2);
            blocked = feet.offset(-2, 0, 0);
            high = feet.offset(0, 0, 4);
            lathe = feet.offset(2, 0, 0);
            removed = feet.offset(2, 0, 2);
            takeOnly = feet.offset(2, 0, -2);
            boolean savedReturn = RtsConfig.returnBorrowedTools;
            String savedList = RtsConfig.toolReturnList;
            boolean savedStore = RtsConfig.storeByproducts;
            restoreSettings = () -> {
                RtsConfig.returnBorrowedTools = savedReturn;
                RtsConfig.toolReturnList = savedList;
                RtsConfig.storeByproducts = savedStore;
            };
            RtsConfig.returnBorrowedTools = RtsConfig.storeByproducts = true;
            RtsConfig.toolReturnList = "tools";
            server.add(this::prepare);
            next = tick + 50;
            stage++;
            return false;
        }
        server.add(this::measure);
        if (tick < next || sample == null) return false;
        var s = sample;
        var rules = StorageAccessConfig.get();
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (stage == 1) {
            var initialPolicy = rules.getFilterMode();
            var sourceMode = rules.transferMode(source);
            var highMode = rules.transferMode(high);
            var sourceRank = rules.depositPriority(source);
            var highRank = rules.depositPriority(high);
            var blockedRank = rules.depositPriority(blocked);
            boolean alreadyBlocked = rules.isInStorageBlacklist(blocked);
            boolean alreadyAllowed = rules.isInStorageWhitelist(source);
            restoreAccess = () -> {
                rules.setFilterMode(initialPolicy);
                rules.setTransferMode(source, sourceMode);
                rules.setTransferMode(high, highMode);
                rules.setDepositPriority(high, highRank);
                rules.setDepositPriority(source, sourceRank);
                rules.setDepositPriority(blocked, blockedRank);
                if (!alreadyBlocked) rules.removeBlacklistBlock(blocked);
                if (!alreadyAllowed) rules.removeWhitelistBlock(source);
            };
            rules.markStorage(source, true);
            rules.setFilterMode(StorageAccessConfig.StorageFilterMode.WHITELIST);
            check.accept(rules.isStorageReadable(source, feet) && rules.isStorageWritable(source, feet)
                            && !rules.isStorageReadable(high, feet) && !rules.isStorageWritable(high, feet),
                    "Whitelist allows only its listed chest for both reads and writes");
            rules.setFilterMode(StorageAccessConfig.StorageFilterMode.BLACKLIST);
            if (!alreadyAllowed) rules.removeWhitelistBlock(source);
            rules.setTransferMode(source, TransferMode.FETCH_ONLY);
            rules.setTransferMode(high, TransferMode.DEPOSIT_ONLY);
            rules.setDepositPriority(high, HIGH);
            rules.setDepositPriority(source, LOW);
            rules.setDepositPriority(blocked, HIGH);
            rules.markStorage(blocked, false);
            check.accept(rules.isStorageReadable(source, feet) && !rules.isStorageWritable(source, feet)
                            && !rules.isStorageReadable(high, feet) && rules.isStorageWritable(high, feet)
                            && !rules.isStorageReadable(blocked, feet) && !rules.isStorageWritable(blocked, feet),
                    "Source takes only, preferred destination accepts only, blacklist wins over high priority");
            rules.setTransferMode(source, TransferMode.DEFAULT);
            mc.displayGuiScreen(new LiquidCommanderScreen(LiquidCommanderScreen.Route.CRAFTING));
            boolean ok = jobs.startStorageIndex(false);
            check.accept(ok, "Index actual containers with one borrowed steel mortar + one personal hammer");
            stage++;
            return !ok;
        }
        if ((stage == 3 || stage == 6) && s.boxTools == 0) borrowed = true;
        if ((stage == 4 || stage == 12) && s.bagExtras == 3 + extra.count) sawExtra = true;
        if (stage == 9 && !borrowed && s.boxTools == 0 && s.bagTools == 1 && s.clear && s.powder == 0) {
            // Wait for the server to close the actual lending GUI before changing the source.
            borrowed = true;
            if (replacingSource) server.add(this::replaceChest);
            else rules.setTransferMode(source, TransferMode.FETCH_ONLY);
        }
        var active = jobs.getActiveJob();
        if (active != null && active.isUserPaused())
            throw new IllegalStateException("Unexpected pause " + active.getCurrentStepText() + " " + s + " " + jobs.getLastNotice());
        if (jobs.terminalBusy()) {
            idle = 0;
            return false;
        }
        if (++idle < 12) return false;
        idle = 0;
        if (stage == 3) {
            boolean ok = borrowed && s.boxTools == 1 && s.bagTools == 0 && s.otherTools == 0 && s.ownHammers == 1
                    && s.powder == grind.primaryOutputCount && count(mc.thePlayer.inventory, powder) == s.powder
                    && count(mc.thePlayer.inventory, hammer) == 1 && count(mc.thePlayer.inventory, mortar) == 0
                    && s.clear && mc.thePlayer.inventory.getItemStack() == null;
            check.accept(ok, "Mortar left and returned to original low-priority chest. Own hammer and product stayed. " + s);
            if (!ok) return true;
        }
        if (stage == 4) {
            boolean ok = sawExtra && s.rods == turn.primaryOutputCount && s.bagExtras == 3
                    && s.highExtras == extra.count && s.lowExtras == 0 && s.blockedExtras == 0 && s.ownHammers == 1
                    && s.boxTools == 1 && s.clear && count(mc.thePlayer.inventory, extra.item) == 3
                    && count(mc.thePlayer.inventory, rod) == s.rods && mc.thePlayer.inventory.getItemStack() == null;
            check.accept(ok, "Lathe sent only confirmed extras to preferred chest. Own three, target and cursor verified. " + s);
            if (!ok) return true;
            server.add(this::prepareOwned);
            borrowed = false;
            next = tick + 12;
            stage++;
            return false;
        }
        if (stage == 5) {
            boolean ready = s.boxTools == 1 && s.bagTools == 1 && s.coal == 1 && s.coalDust == 0
                    && count(mc.thePlayer.inventory, mortar) == 1 && count(mc.thePlayer.inventory, coal) == 1;
            check.accept(ready, "Same steel mortar in backpack and available from storage before second grind");
            if (!ready) return true;
        }
        if (stage == 6) {
            boolean ok = !borrowed && s.boxTools == 1 && s.bagTools == 1 && s.otherTools == 0
                    && s.coal == 0 && s.coalDust == grindOwned.primaryOutputCount && s.ownHammers == 1
                    && count(mc.thePlayer.inventory, mortar) == 1 && count(mc.thePlayer.inventory, coalDust) == s.coalDust
                    && s.clear && mc.thePlayer.inventory.getItemStack() == null;
            check.accept(ok, "The player's mortar stayed with them after use and the spare stayed in its chest. " + s);
            if (!ok) return true;
            return prepareProtection(server, tick);
        }
        if (stage == 7) {
            boolean ready = s.bagTools == 0 && s.boxTools == 1 && s.otherTools == 0 && s.powder == 0 && s.clear
                    && StationRegistry.get().acceptsTerminalDeposit(source, feet)
                    && StationRegistry.get().acceptsTerminalDeposit(high, feet) && s.highExtras == extra.count
                    && rules.depositPriority(high) == HIGH;
            check.accept(ready, "Writable lender and alternative high-priority chest before loan " + s);
            if (!ready) return true;
            lendingChest = mc.theWorld.getTileEntity(source.x, source.y, source.z);
            StationRegistry.get().invalidateStorageSnapshot(source);
            if (lendingChest == null || jobs.checkStorage(false) == TaskManager.StockCheck.UNAVAILABLE)
                throw new IllegalStateException("Could not re-index the lending chest");
            stage++;
            return false;
        }
        if (stage == 9) {
            TileEntity live = mc.theWorld.getTileEntity(source.x, source.y, source.z);
            boolean changed = replacingSource
                    ? live != null && live != lendingChest && StationRegistry.get().acceptsTerminalDeposit(source, feet)
                    : live == lendingChest && rules.isStorageReadable(source, feet) && !rules.isStorageWritable(source, feet);
            boolean ok = borrowed && changed && s.boxTools == 0 && s.bagTools == 1 && s.otherTools == 0
                    && s.ownHammers == 1 && s.powder == grind.primaryOutputCount && s.clear
                    && count(mc.thePlayer.inventory, mortar) == 1 && count(mc.thePlayer.inventory, powder) == s.powder
                    && mc.thePlayer.inventory.getItemStack() == null && s.highExtras == extra.count
                    && StationRegistry.get().acceptsTerminalDeposit(high, feet)
                    && rules.depositPriority(high) == HIGH;
            check.accept(ok, (replacingSource ? "New writable chest at the lender's coordinates" : "Lender changed to take-only")
                    + " after withdrawal. No redirection to the preferred chest. Borrowed tool retained. "
                    + s + " loan=" + borrowed + " changed=" + changed);
            if (!ok) return true;
            if (replacingSource) {
                prepareOverflow(rules, server, tick);
                return false;
            }
            replacingSource = true;
            return prepareProtection(server, tick);
        }
        if (stage == 10) {
            var registry = StationRegistry.get();
            for (var pos : List.of(source, high, removed, takeOnly)) registry.invalidateStorageSnapshot(pos);
            if (jobs.checkStorage(false) == TaskManager.StockCheck.UNAVAILABLE)
                throw new IllegalStateException("Could not inspect full chest");
            stage++;
            return false;
        }
        if (stage == 11) {
            var registry = StationRegistry.get();
            var indexed = registry.getStorageContentsSnapshot();
            boolean ready = fullExtras > 0 && s.highExtras == fullExtras && s.lowExtras == 0
                    && indexed.getOrDefault(high, Map.of()).getOrDefault(extra.item, 0) == fullExtras
                    && registry.getKnownFreeSlots(high) == 0 && registry.acceptsTerminalDeposit(high, feet)
                    && rules.depositPriority(high) == HIGH
                    && rules.removed(removed, true) && rules.depositPriority(removed) == HIGH
                    && !registry.acceptsTerminalDeposit(removed, feet) && !indexed.containsKey(removed)
                    && rules.depositPriority(takeOnly) == HIGH && rules.isStorageReadable(takeOnly, feet)
                    && !registry.acceptsTerminalDeposit(takeOnly, feet) && !registry.acceptsTerminalDeposit(blocked, feet)
                    && registry.acceptsTerminalDeposit(source, feet) && rules.depositPriority(source) == LOW
                    && s.removedExtras == 1 && s.takeOnlyExtras == 1 && s.blockedExtras == 0
                    && s.rods == 0 && s.bagExtras == 3 && s.clear && count(mc.thePlayer.inventory, ingot) == 1;
            check.accept(ready, "Full matching preferred chest, removed and take-only preferred chests, writable low chest. " + s);
            if (!ready) return true;
        }
        if (stage == 12) {
            boolean ok = sawExtra && s.highExtras == fullExtras && s.lowExtras == extra.count
                    && s.removedExtras == 1 && s.takeOnlyExtras == 1 && s.blockedExtras == 0
                    && s.bagExtras == 3 && count(mc.thePlayer.inventory, extra.item) == 3
                    && s.rods == turn.primaryOutputCount && count(mc.thePlayer.inventory, rod) == s.rods
                    && s.bagTools == 1 && s.ownHammers == 1 && s.powder == grind.primaryOutputCount
                    && count(mc.thePlayer.inventory, ingot) == 0 && s.clear && mc.thePlayer.inventory.getItemStack() == null;
            check.accept(ok, "Only new lathe byproducts reached the low-priority chest. Personal stock, tools and products stayed. " + s);
            return true;
        }
        RecipeStep recipe = stage == 3 || stage == 11 ? turn : stage == 5 ? grindOwned : grind;
        int row = ProductionQueue.get().addNewEntryWithPinnedRecipe(recipe.primaryOutput,
                ItemKeyAdapter.toStack(recipe.primaryOutput), recipe.primaryOutputCount,
                recipe == turn ? PinnedRecipeSpec.encodeIndexedChoice(recipe) : PinnedRecipeSpec.encodeMenuChoice(recipe, null));
        boolean started = jobs.startQueueEntry(row);
        check.accept(started, "Start " + recipe.recipeId + " from " + s);
        stage++;
        return !started;
    }

    private void prepareOverflow(StorageAccessConfig rules, Queue<Runnable> server, int tick) {
        var restore = restoreAccess;
        var oldMode = rules.transferMode(takeOnly);
        var oldTakeRank = rules.depositPriority(takeOnly);
        var oldRemovedRank = rules.depositPriority(removed);
        if (rules.isRemovedHere(removed, true) || rules.isRemovedHere(takeOnly, true))
            throw new IllegalStateException("Expected two unused storage positions");
        restoreAccess = () -> {
            if (rules.removed(removed, true)) rules.setRemoved(List.of(removed), true, false);
            rules.setTransferMode(takeOnly, oldMode);
            rules.setDepositPriority(takeOnly, oldTakeRank);
            rules.setDepositPriority(removed, oldRemovedRank);
            restore.run();
        };
        rules.setTransferMode(high, TransferMode.DEFAULT);
        rules.setDepositPriority(removed, HIGH);
        rules.setDepositPriority(takeOnly, HIGH);
        rules.setRemoved(List.of(removed), true, true);
        rules.setTransferMode(takeOnly, TransferMode.FETCH_ONLY);
        sawExtra = false;
        stage = 10;
        next = tick + 20;
        server.add(() -> {
            try {
                var world = DimensionManager.getWorld(0);
                var player = (EntityPlayer) world.playerEntities.get(0);
                GtE2EScenario.resetTestChest(world, source);
                var preferred = GtE2EScenario.resetTestChest(world, high);
                int limit = Math.min(preferred.getInventoryStackLimit(), ItemKeyAdapter.toStack(extra.item).getMaxStackSize());
                for (int slot = 0; slot < preferred.getSizeInventory(); ++slot)
                    preferred.setInventorySlotContents(slot, ItemKeyAdapter.toStack(extra.item, limit));
                preferred.markDirty();
                for (var pos : List.of(removed, takeOnly)) {
                    var box = GtE2EScenario.resetTestChest(world, pos);
                    box.setInventorySlotContents(0, ItemKeyAdapter.toStack(extra.item, 1));
                    box.markDirty();
                }
                // Personal hotbar slots are protected separately. Test fallback with ordinary backpack stock.
                if (player.inventory.mainInventory[25] != null || player.inventory.mainInventory[26] != null)
                    throw new IllegalStateException("No room for the second lathe order");
                player.inventory.setInventorySlotContents(25, ItemKeyAdapter.toStack(ingot, 1));
                player.inventory.setInventorySlotContents(26, ItemKeyAdapter.toStack(extra.item, 3));
                player.inventoryContainer.detectAndSendChanges();
                fullExtras = limit * preferred.getSizeInventory();
            } catch (RuntimeException | LinkageError e) {
                error = "Full preferred chest setup failed " + e;
            }
        });
    }

    private boolean prepareProtection(Queue<Runnable> server, int tick) {
        StorageAccessConfig.get().setTransferMode(source, TransferMode.DEFAULT);
        borrowed = false;
        stage = 7;
        next = tick + 16;
        server.add(() -> {
            try {
                var world = DimensionManager.getWorld(0);
                var player = (EntityPlayer) world.playerEntities.get(0);
                var box = GtE2EScenario.resetTestChest(world, source);
                box.setInventorySlotContents(3, tool(mortar));
                box.markDirty();
                player.inventory.clearInventory(null, -1);
                player.inventory.setInventorySlotContents(10, new ItemStack(Blocks.clay));
                player.inventory.setInventorySlotContents(11, tool(hammer));
                player.inventoryContainer.detectAndSendChanges();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                error = "Loan protection setup failed " + e;
            }
        });
        return false;
    }

    private void replaceChest() {
        try {
            var world = DimensionManager.getWorld(0);
            var box = (IInventory) world.getTileEntity(source.x, source.y, source.z);
            if (count(box, mortar) != 0 || !world.setBlock(source.x, source.y, source.z, Blocks.trapped_chest, 0, 3))
                throw new IllegalStateException("Could not replace the empty lending chest");
        } catch (RuntimeException e) {
            error = "Replacing the empty chest failed " + e;
        }
    }

    private void prepareOwned() {
        try {
            var player = (EntityPlayer) DimensionManager.getWorld(0).playerEntities.get(0);
            var inventory = player.inventory;
            if (inventory.mainInventory[27] != null || inventory.mainInventory[28] != null)
                throw new IllegalStateException("No room for personal tool and coal");
            inventory.setInventorySlotContents(27, tool(mortar));
            inventory.setInventorySlotContents(28, new ItemStack(Items.coal));
            player.inventoryContainer.detectAndSendChanges();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            error = "Personal tool setup failed " + e;
        }
    }

    private static ItemStack tool(ItemKey tool) throws ReflectiveOperationException {
        var item = Item.itemRegistry.getObject(tool.registryId);
        var create = item.getClass().getMethod("getToolWithStats", int.class, int.class,
                Materials.class, Materials.class, long[].class);
        return (ItemStack) create.invoke(item, tool.meta, 1, Materials.Steel, Materials.Steel, null);
    }

    private void prepare() {
        try {
            var world = DimensionManager.getWorld(0);
            var player = (EntityPlayer) world.playerEntities.get(0);
            if (!GtE2EScenario.placeGtMachine(world, player, lathe, ItemList.Machine_LV_Lathe.get(1)))
                throw new IllegalStateException("Could not place lathe");
            var box = GtE2EScenario.resetTestChest(world, source);
            GtE2EScenario.resetTestChest(world, high);
            GtE2EScenario.resetTestChest(world, blocked);
            box.setInventorySlotContents(3, tool(mortar));
            box.markDirty();
            player.inventory.clearInventory(null, -1);
            player.inventory.setInventorySlotContents(10, new ItemStack(Blocks.clay));
            player.inventory.setInventorySlotContents(11, tool(hammer));
            player.inventory.setInventorySlotContents(12, ItemKeyAdapter.toStack(ingot, 1));
            player.inventory.setInventorySlotContents(13, ItemKeyAdapter.toStack(extra.item, 3));
            player.inventoryContainer.detectAndSendChanges();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            error = "Return setup failed " + e;
        }
    }

    private void measure() {
        try {
            var world = DimensionManager.getWorld(0);
            var player = (EntityPlayer) world.playerEntities.get(0);
            var machine = (IGregTechTileEntity) world.getTileEntity(lathe.x, lathe.y, lathe.z);
            if (machine.getStoredEU() < machine.getEUCapacity() / 2)
                machine.increaseStoredEnergyUnits(machine.getEUCapacity() - machine.getStoredEU(), true);
            var original = (IInventory) world.getTileEntity(source.x, source.y, source.z);
            var preferred = (IInventory) world.getTileEntity(high.x, high.y, high.z);
            var denied = (IInventory) world.getTileEntity(blocked.x, blocked.y, blocked.z);
            var bag = player.inventory;
            int misplaced = count(preferred, mortar) + count(denied, mortar);
            int removedExtras = 0, takeOnlyExtras = 0;
            if (fullExtras > 0) {
                var omitted = (IInventory) world.getTileEntity(removed.x, removed.y, removed.z);
                var readable = (IInventory) world.getTileEntity(takeOnly.x, takeOnly.y, takeOnly.z);
                removedExtras = count(omitted, extra.item);
                takeOnlyExtras = count(readable, extra.item);
                misplaced += count(omitted, mortar) + count(readable, mortar);
                if (removedExtras != 1 || takeOnlyExtras != 1 || count(denied, extra.item) != 0
                        || count(preferred, extra.item) != fullExtras)
                    throw new IllegalStateException("Unexpected transfer involving a full or restricted chest");
                if (player.openContainer instanceof ContainerChest chest
                        && (chest.getLowerChestInventory() == omitted || chest.getLowerChestInventory() == denied))
                    throw new IllegalStateException("Opened removed or blacklisted storage");
            }
            if (misplaced > 0) throw new IllegalStateException("Mortar moved to a non-lending chest");
            sample = new Sample(count(original, mortar), count(bag, mortar), count(bag, hammer),
                    misplaced, count(bag, powder), count(bag, rod),
                    count(bag, extra.item), count(preferred, extra.item), count(original, extra.item),
                    count(denied, extra.item), count(bag, coal), count(bag, coalDust),
                    bag.getItemStack() == null && player.openContainer == player.inventoryContainer, removedExtras, takeOnlyExtras);
        } catch (RuntimeException | LinkageError e) {
            error = "Return measurement failed " + e;
        }
    }

    private static int count(IInventory inventory, ItemKey item) {
        int amount = 0;
        for (int slot = 0; slot < inventory.getSizeInventory(); ++slot) {
            var stack = inventory.getStackInSlot(slot);
            if (stack != null && ItemKeyAdapter.stackMatches(stack, item)) amount += stack.stackSize;
        }
        return amount;
    }
}
