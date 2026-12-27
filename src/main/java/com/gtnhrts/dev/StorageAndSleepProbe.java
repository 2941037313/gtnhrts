package com.gtnhrts.dev;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.features.sleep.AutoSleepController;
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
import com.gtnhrts.world.StationType;
import gregtech.api.enums.ItemList;
import gregtech.api.enums.Materials;
import gregtech.api.enums.OrePrefixes;
import gregtech.api.metatileentity.BaseMetaTileEntity;
import gregtech.api.metatileentity.implementations.MTEBasicTank;
import gregtech.api.util.GTOreDictUnificator;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.monster.IMob;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.AxisAlignedBB;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;

import java.util.EnumSet;
import java.util.List;
import java.util.Queue;
import java.util.function.BiConsumer;

/**
 * 独立开发客户端实机探针：验证 GT 超级缸流体识别、#74 锻造锤工作台批量合成、#75 夜间自动找床睡眠。
 * 复用现有开发客户端已含依赖（GT5U + MUI2 + NEI），不依赖额外模组，可直接挂载到 {@code RtsDevE2EHarness}。
 */
public final class StorageAndSleepProbe {
    public enum Scenario {
        SUPER_TANK,
        FORGE_HAMMER_BATCH,
        AUTO_SLEEP
    }

    private static final int TANK_WATER_MB = 16_000;
    private static final int HAMMER_BATCHES = 96;

    private final EnumSet<Scenario> enabled;
    private Scenario active;
    private int stepStartTick = -1;
    private int waitUntilTick;
    private volatile String serverError;

    // 1. GT 超级缸流体识别场景状态
    private BlockPos3 tankPos;
    private ItemKey waterKey;
    private boolean tankPrepared;
    private boolean tankIndexStarted;

    // 2. #74 锻造锤工作台批量合成场景状态
    private BlockPos3 tablePos;
    private RecipeStep hammerRecipe;
    private ItemKey hammerOutputKey;
    private ItemKey hammerInputKey;
    private int hammerInputPerBatch;
    private boolean hammerPrepared;
    private boolean hammerSubmitted;
    private int prevHammerOutputCount;
    private int maxSingleTickOutputGain;
    private LiquidCommanderScreen hammerScreen;

    // 3. #75 夜间自动找床睡眠场景状态
    private BlockPos3 bedFootPos;
    private BlockPos3 bedHeadPos;
    private boolean sleepPrepared;
    private boolean savedAutoSleep;
    private boolean autoSleepSaved;
    private boolean sawSleepControllerActive;
    private boolean sawPlayerSleeping;

    public StorageAndSleepProbe() {
        this(EnumSet.allOf(Scenario.class));
    }

    public StorageAndSleepProbe(EnumSet<Scenario> scenarios) {
        this.enabled = scenarios == null || scenarios.isEmpty()
                ? EnumSet.allOf(Scenario.class)
                : EnumSet.copyOf(scenarios);
        this.active = nextScenario(null);
    }

    public static StorageAndSleepProbe superTankOnly() {
        return new StorageAndSleepProbe(EnumSet.of(Scenario.SUPER_TANK));
    }

    public static StorageAndSleepProbe forgeHammerOnly() {
        return new StorageAndSleepProbe(EnumSet.of(Scenario.FORGE_HAMMER_BATCH));
    }

    public static StorageAndSleepProbe autoSleepOnly() {
        return new StorageAndSleepProbe(EnumSet.of(Scenario.AUTO_SLEEP));
    }

    /**
     * 每客户端 tick 推进一次，风格与 {@link SteamMachineE2E} / {@link InventoryReturnE2E} 对齐。
     *
     * @return 全部选中场景完成时返回 {@code true}。
     */
    public boolean tick(Minecraft mc, int tick, Queue<Runnable> server, BiConsumer<Boolean, String> check) {
        if (serverError != null) {
            cleanupClient(mc);
            throw new IllegalStateException(serverError);
        }
        if (active == null) return true;
        if (stepStartTick < 0) stepStartTick = tick;

        boolean finished = switch (active) {
            case SUPER_TANK -> tickSuperTank(mc, tick, server, check);
            case FORGE_HAMMER_BATCH -> tickForgeHammerBatch(mc, tick, server, check);
            case AUTO_SLEEP -> tickAutoSleep(mc, tick, server, check);
        };
        if (!finished) return false;

        active = nextScenario(active);
        stepStartTick = -1;
        waitUntilTick = 0;
        if (active == null) {
            cleanupClient(mc);
            return true;
        }
        return false;
    }

    private Scenario nextScenario(Scenario current) {
        boolean seenCurrent = (current == null);
        for (Scenario candidate : Scenario.values()) {
            if (!seenCurrent) {
                if (candidate == current) seenCurrent = true;
                continue;
            }
            if (enabled.contains(candidate)) return candidate;
        }
        return null;
    }

    // ==================== 场景 1：GT 超级缸流体识别 ====================

    private boolean tickSuperTank(Minecraft mc, int tick, Queue<Runnable> server, BiConsumer<Boolean, String> check) {
        if (tick - stepStartTick > 1400) {
            check.accept(false, "SUPER_TANK timed out: " + TaskManager.get().getLastNotice());
            return true;
        }
        if (!tankPrepared) {
            BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            tankPos = feet.offset(0, 0, -2);
            waterKey = ItemKeyAdapter.fromFluid(new FluidStack(FluidRegistry.WATER, TANK_WATER_MB));
            tankPrepared = true;
            waitUntilTick = tick + 40;
            server.add(this::prepareSuperTankServer);
            return false;
        }
        if (tick < waitUntilTick) return false;

        TaskManager tasks = TaskManager.get();
        StationRegistry registry = StationRegistry.get();
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);

        if (!tankIndexStarted) {
            registry.invalidateStorageSnapshot(tankPos);
            registry.scanAroundPlayer();
            registry.refreshNearbyClientSyncedStorages(mc.theWorld, feet);
            var station = registry.getStationAt(tankPos);
            TileEntity clientTe = mc.theWorld.getTileEntity(tankPos.x, tankPos.y, tankPos.z);
            boolean discovered = station != null && station.type == StationType.STORAGE
                    && UnifiedStorageBridge.isGtDigitalTank(clientTe);
            boolean needsInspect = registry.needsStorageInspection(tankPos);
            check.accept(discovered, "SUPER_TANK discovered as GT storage @" + tankPos);
            check.accept(needsInspect, "SUPER_TANK marked needing GUI inspection before opening");
            if (!discovered || !needsInspect) return true;

            tankIndexStarted = tasks.startStorageIndex(false);
            check.accept(tankIndexStarted, "SUPER_TANK started ChestIndexAction");
            return !tankIndexStarted;
        }

        if (tasks.terminalBusy()) return false;

        int observedMb = registry.getStoredCountIn(tankPos, waterKey);
        boolean readOk = observedMb == TANK_WATER_MB;
        check.accept(readOk, "SUPER_TANK fluid recognized after inspection: " + observedMb + "/" + TANK_WATER_MB + " mB");

        // 模拟区块重载/重进存档后客户端 mFluid 恢复为 null，再触发周期扫描，确认缓存不被清零覆盖
        clearClientTankFluid(mc, tankPos);
        registry.refreshNearbyClientSyncedStorages(mc.theWorld, feet);
        int preservedMb = registry.getStoredCountIn(tankPos, waterKey);
        check.accept(preservedMb == TANK_WATER_MB,
                "SUPER_TANK cached fluid preserved after client null rescan: " + preservedMb + "/" + TANK_WATER_MB + " mB");
        return true;
    }

    private void prepareSuperTankServer() {
        try {
            var world = DimensionManager.getWorld(0);
            clearArea(world, tankPos.x, tankPos.y, tankPos.z);
            RtsDevE2EHarness.placeGtMetaMachine(world, tankPos.x, tankPos.y, tankPos.z,
                    ItemList.Super_Tank_LV.get(1).getItemDamage());
            TileEntity te = world.getTileEntity(tankPos.x, tankPos.y, tankPos.z);
            if (!(te instanceof BaseMetaTileEntity bmte) || !(bmte.getMetaTileEntity() instanceof MTEBasicTank tank)) {
                throw new IllegalStateException("Placed Super_Tank_LV is not MTEBasicTank: " + te);
            }
            tank.mFluid = new FluidStack(FluidRegistry.WATER, TANK_WATER_MB);
            bmte.markDirty();
        } catch (RuntimeException | LinkageError e) {
            serverError = "SUPER_TANK setup failed: " + e;
        }
    }

    private static void clearClientTankFluid(Minecraft mc, BlockPos3 pos) {
        if (mc.theWorld == null || pos == null) return;
        TileEntity te = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
        if (te instanceof BaseMetaTileEntity bmte && bmte.getMetaTileEntity() instanceof MTEBasicTank tank) {
            tank.mFluid = null;
        }
    }

    // ==================== 场景 2：#74 锻造锤工作台批量合成 ====================

    private boolean tickForgeHammerBatch(Minecraft mc, int tick, Queue<Runnable> server, BiConsumer<Boolean, String> check) {
        if (tick - stepStartTick > 1600) {
            check.accept(false, "FORGE_HAMMER_BATCH timed out: " + TaskManager.get().getLastNotice());
            return true;
        }
        InGameRecipeSource source = InGameRecipeSource.get();
        if (!hammerPrepared) {
            source.triggerAsyncWarmup();
            if (!source.isIndexed()) return false;
            hammerRecipe = resolveForgeHammerRecipe(source);
            if (hammerRecipe == null) {
                check.accept(false, "FORGE_HAMMER_BATCH could not find a GT forge hammer crafting recipe");
                return true;
            }
            hammerOutputKey = hammerRecipe.primaryOutput;
            BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            tablePos = feet.offset(2, 0, -2);
            hammerPrepared = true;
            prevHammerOutputCount = 0;
            maxSingleTickOutputGain = 0;
            waitUntilTick = tick + 40;
            server.add(this::prepareForgeHammerServer);
            return false;
        }
        if (tick < waitUntilTick) return false;

        TaskManager tasks = TaskManager.get();
        if (!hammerSubmitted) {
            StationRegistry.get().scanAroundPlayer();
            hammerScreen = new LiquidCommanderScreen(LiquidCommanderScreen.Route.CRAFTING);
            mc.displayGuiScreen(hammerScreen);
            int wantOutputs = HAMMER_BATCHES * hammerRecipe.primaryOutputCount;
            int row = ProductionQueue.get().addNewEntryWithPinnedRecipe(
                    hammerOutputKey, ItemKeyAdapter.toStack(hammerOutputKey), wantOutputs,
                    PinnedRecipeSpec.encodeMenuChoice(hammerRecipe, null));
            hammerSubmitted = tasks.startQueueEntry(row);
            check.accept(hammerSubmitted, "FORGE_HAMMER_BATCH submitted " + HAMMER_BATCHES + "x " + hammerRecipe.recipeId);
            return !hammerSubmitted;
        }

        int currentOut = countInInventory(mc.thePlayer, hammerOutputKey);
        int delta = currentOut - prevHammerOutputCount;
        if (delta > maxSingleTickOutputGain) maxSingleTickOutputGain = delta;
        prevHammerOutputCount = currentOut;

        if (tasks.terminalBusy()) return false;

        int expectedOut = HAMMER_BATCHES * hammerRecipe.primaryOutputCount;
        int remainingIn = countInInventory(mc.thePlayer, hammerInputKey);
        int remainingHammers = countInInventory(mc.thePlayer, GtCraftTools.Role.HARD_HAMMER.key());
        boolean cursorClear = mc.thePlayer.inventory.getItemStack() == null;
        boolean batched = maxSingleTickOutputGain >= 32 * hammerRecipe.primaryOutputCount;

        check.accept(currentOut == expectedOut && remainingIn == 0 && remainingHammers == 1 && cursorClear,
                "FORGE_HAMMER_BATCH outputs=" + currentOut + "/" + expectedOut
                        + " remainingIn=" + remainingIn + " hammers=" + remainingHammers + " cursorClear=" + cursorClear);
        check.accept(batched, "FORGE_HAMMER_BATCH Shift-batched (max single-tick output gain="
                + maxSingleTickOutputGain + ", perBatch=" + hammerRecipe.primaryOutputCount + ")");
        return true;
    }

    private RecipeStep resolveForgeHammerRecipe(InGameRecipeSource source) {
        ItemKey hammerKey = GtCraftTools.Role.HARD_HAMMER.key();
        // GTNH uses raw ore, not the vanilla ore block. The latter used to silently fall back to plates.
        ItemKey oreKey = ItemKeyAdapter.fromStack(GTOreDictUnificator.get(OrePrefixes.rawOre, Materials.Iron, 1));
        ItemKey crushedIronKey = ItemKeyAdapter.fromStack(GTOreDictUnificator.get(OrePrefixes.crushed, Materials.Iron, 1));
        RecipeStep oreRecipe = findHammerRecipe(source, crushedIronKey, oreKey, hammerKey);
        if (oreRecipe == null && oreKey == null) {
            oreKey = ItemKeyAdapter.fromStack(new ItemStack(Blocks.iron_ore));
            oreRecipe = findHammerRecipe(source, crushedIronKey, oreKey, hammerKey);
        }
        if (oreRecipe != null) {
            hammerInputKey = oreKey;
            hammerInputPerBatch = countSpecInput(oreRecipe, oreKey);
            return oreRecipe;
        }
        if (oreKey != null && crushedIronKey != null && oreKey.registryId.startsWith("gregtech:")) return null;
        ItemKey ingotKey = ItemKeyAdapter.fromStack(new ItemStack(Items.iron_ingot));
        ItemKey plateIronKey = ItemKeyAdapter.fromStack(GTOreDictUnificator.get(OrePrefixes.plate, Materials.Iron, 1));
        RecipeStep plateRecipe = findHammerRecipe(source, plateIronKey, ingotKey, hammerKey);
        if (plateRecipe != null) {
            hammerInputKey = ingotKey;
            hammerInputPerBatch = countSpecInput(plateRecipe, ingotKey);
            return plateRecipe;
        }
        return null;
    }

    private static RecipeStep findHammerRecipe(InGameRecipeSource source, ItemKey output, ItemKey feed, ItemKey hammer) {
        if (output == null || feed == null || hammer == null) return null;
        for (RecipeStep step : source.enabledProductionRecipes(output)) {
            if (!step.isCraftingRecipe()) continue;
            boolean hasHammer = false;
            boolean hasFeed = false;
            boolean onlyExpected = true;
            for (var spec : step.inputs) {
                if (spec == null || spec.isProgrammedCircuit) continue;
                if (spec.nonConsumed && spec.accepts(hammer)) hasHammer = true;
                else if (!spec.nonConsumed && spec.accepts(feed)) hasFeed = true;
                else {
                    onlyExpected = false;
                    break;
                }
            }
            if (hasHammer && hasFeed && onlyExpected) return step;
        }
        return null;
    }

    private static int countSpecInput(RecipeStep step, ItemKey feed) {
        int total = 0;
        for (var spec : step.inputs) {
            if (spec != null && !spec.nonConsumed && !spec.isProgrammedCircuit && spec.accepts(feed)) {
                total += Math.max(1, spec.count);
            }
        }
        return Math.max(1, total);
    }

    private void prepareForgeHammerServer() {
        try {
            var world = DimensionManager.getWorld(0);
            var player = (EntityPlayer) world.playerEntities.get(0);
            player.inventory.clearInventory(null, -1);
            clearArea(world, tablePos.x, tablePos.y, tablePos.z);
            world.setBlock(tablePos.x, tablePos.y, tablePos.z, Blocks.crafting_table, 0, 3);

            ItemKey hammerKey = GtCraftTools.Role.HARD_HAMMER.key();
            Item toolItem = (Item) Item.itemRegistry.getObject(hammerKey.registryId);
            var create = toolItem.getClass().getMethod("getToolWithStats", int.class, int.class,
                    Materials.class, Materials.class, long[].class);
            ItemStack hammerStack = (ItemStack) create.invoke(toolItem, hammerKey.meta, 1,
                    Materials.Steel, Materials.Steel, null);
            player.inventory.mainInventory[9] = hammerStack;

            int needInputs = HAMMER_BATCHES * hammerInputPerBatch;
            ItemStack feedProto = ItemKeyAdapter.toStack(hammerInputKey);
            int slot = 10;
            while (needInputs > 0 && slot < 36) {
                int chunk = Math.min(feedProto.getMaxStackSize(), needInputs);
                ItemStack stack = feedProto.copy();
                stack.stackSize = chunk;
                player.inventory.mainInventory[slot++] = stack;
                needInputs -= chunk;
            }
            player.inventoryContainer.detectAndSendChanges();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            serverError = "FORGE_HAMMER_BATCH setup failed: " + e;
        }
    }

    // ==================== 场景 3：#75 夜间自动找床睡眠 ====================

    private boolean tickAutoSleep(Minecraft mc, int tick, Queue<Runnable> server, BiConsumer<Boolean, String> check) {
        if (tick - stepStartTick > 1000) {
            check.accept(false, "AUTO_SLEEP timed out (sawActive=" + sawSleepControllerActive
                    + ", sawSleeping=" + sawPlayerSleeping + ")");
            restoreSleepState(mc, server);
            return true;
        }
        if (!sleepPrepared) {
            TaskManager.get().stopAll(false);
            mc.displayGuiScreen(null);
            BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            // BlockBed dir=0 (+Z South): foot meta=0 at (x,y,z-4), head meta=8 at (x,y,z-3)
            bedFootPos = feet.offset(0, 0, -4);
            bedHeadPos = feet.offset(0, 0, -3);
            savedAutoSleep = RtsConfig.autoSleepAtNight;
            autoSleepSaved = true;
            RtsConfig.autoSleepAtNight = true;
            sleepPrepared = true;
            // The earlier tank blocks the direct path. Leave it there to exercise finding a visible bedside.
            server.add(this::prepareAutoSleepServer);
            return false;
        }
        // Sample from the first tick. The controller may finish before the client receives the sleep packet.
        sawSleepControllerActive |= AutoSleepController.get().isActive();
        if (mc.thePlayer.isPlayerSleeping()) {
            sawPlayerSleeping = true;
            check.accept(sawSleepControllerActive, "AUTO_SLEEP controller activated and navigated to bed @" + bedHeadPos);
            check.accept(true, "AUTO_SLEEP player entered sleep state during night");
            restoreSleepState(mc, server);
            return true;
        }
        return false;
    }

    private void prepareAutoSleepServer() {
        try {
            var world = DimensionManager.getWorld(0);
            clearArea(world, bedFootPos.x, bedFootPos.y, bedFootPos.z);
            clearArea(world, bedHeadPos.x, bedHeadPos.y, bedHeadPos.z);
            world.setBlock(bedFootPos.x, bedFootPos.y, bedFootPos.z, Blocks.bed, 0, 2);
            world.setBlock(bedHeadPos.x, bedHeadPos.y, bedHeadPos.z, Blocks.bed, 8, 3);
            world.markBlockForUpdate(bedFootPos.x, bedFootPos.y, bedFootPos.z);
            world.markBlockForUpdate(bedHeadPos.x, bedHeadPos.y, bedHeadPos.z);
            // 清除周围 16 格敌对生物，避免原版“附近有怪物”阻止测试入睡
            AxisAlignedBB box = AxisAlignedBB.getBoundingBox(
                    bedHeadPos.x - 16, bedHeadPos.y - 6, bedHeadPos.z - 16,
                    bedHeadPos.x + 16, bedHeadPos.y + 6, bedHeadPos.z + 16);
            @SuppressWarnings("unchecked")
            List<EntityLivingBase> nearby = world.getEntitiesWithinAABB(EntityLivingBase.class, box);
            for (EntityLivingBase entity : nearby) {
                if (entity instanceof IMob) entity.setDead();
            }
            world.setWorldTime(14_000L);
        } catch (RuntimeException | LinkageError e) {
            serverError = "AUTO_SLEEP setup failed: " + e;
        }
    }

    private void restoreSleepState(Minecraft mc, Queue<Runnable> server) {
        cleanupClient(mc);
        server.add(() -> {
            var world = DimensionManager.getWorld(0);
            if (world != null) world.setWorldTime(6_000L);
        });
    }

    private void cleanupClient(Minecraft mc) {
        if (autoSleepSaved) {
            RtsConfig.autoSleepAtNight = savedAutoSleep;
            autoSleepSaved = false;
        }
        AutoSleepController.get().cancel(mc);
    }

    private static void clearArea(net.minecraft.world.World world, int x, int y, int z) {
        if (world.isAirBlock(x, y - 1, z)) world.setBlock(x, y - 1, z, Blocks.stone, 0, 3);
        world.setBlock(x, y, z, Blocks.air, 0, 3);
        world.setBlock(x, y + 1, z, Blocks.air, 0, 3);
        world.setBlock(x, y + 2, z, Blocks.air, 0, 3);
    }

    private static int countInInventory(EntityPlayer player, ItemKey key) {
        int total = 0;
        for (ItemStack stack : player.inventory.mainInventory) {
            if (stack != null && ItemKeyAdapter.stackMatches(stack, key)) total += stack.stackSize;
        }
        return total;
    }
}
