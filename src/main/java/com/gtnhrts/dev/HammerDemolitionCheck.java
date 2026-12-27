package com.gtnhrts.dev;

import com.gtnhrts.building.projection.DemolitionManager;
import com.gtnhrts.compat.tinkers.TinkersRecipeBridge;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.navigation.world.ToolSet1710;
import com.gtnhrts.production.recipe.GtCraftTools;
import com.gtnhrts.world.BlockPos3;
import cpw.mods.fml.common.Loader;
import gregtech.api.enums.Materials;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.AxisAlignedBB;
import net.minecraftforge.common.DimensionManager;

import java.util.List;
import java.util.Queue;
import java.util.function.BiConsumer;

/** 仅在新建的开发测试世界核对泥土长草及两类锤子的生存模式实际采掘。 */
final class HammerDemolitionCheck {
    private enum Step { PREPARE, DIRT, GRASS, ORE, HARVEST }

    private static final int HAMMER = 3;
    private final NavigationEngine nav = NavigationEngine.get();
    private Step step = Step.PREPARE;
    private int since;
    private BlockPos3 origin, sample;
    private DemolitionManager.DemolitionTarget demolition;
    private boolean withGt, serverSneaked;
    private volatile boolean testingTinkers, ready;
    private volatile String serverError, hammerDrop;

    boolean tick(Minecraft mc, int tick, Queue<Runnable> server, BiConsumer<Boolean, String> check) {
        if (step == Step.PREPARE) {
            if (!mc.isSingleplayer() || mc.getIntegratedServer() == null
                    || !mc.getIntegratedServer().getFolderName().startsWith("gtnhrts-ui-")
                    || mc.thePlayer.dimension != 0) throw new IllegalStateException("Expected a fresh dev world");
            origin = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            sample = origin.offset(0, 0, 2);
            withGt = Loader.isModLoaded("gregtech");
            nav.cancel();
            server.add(this::prepare);
            step = Step.DIRT;
            since = tick;
            return false;
        }
        if (serverError != null) return fail(serverError, mc, check);
        var player = mc.thePlayer;
        if (tick - since > 550) return fail("No sample or tool update", mc, check);
        if (!ready) return false;
        Block current = mc.theWorld.getBlock(sample.x, sample.y, sample.z);
        switch (step) {
            case DIRT -> {
                if (current != Blocks.dirt || !player.onGround || withGt && player.inventory.mainInventory[HAMMER] == null) {
                    return false;
                }
                check.accept(!player.capabilities.isCreativeMode, "Survival mode confirmed by the client");
                demolition = DemolitionManager.directTarget(mc.theWorld, sample);
                if (demolition == null) return fail("Cannot queue ordinary dirt", mc, check);
                server.add(() -> replaceSample(Blocks.grass));
                step = Step.GRASS;
            }
            case GRASS -> {
                if (current != Blocks.grass) return false;
                check.accept(demolition.validIn(mc.theWorld), "Queued ordinary dirt still matches after grass growth");
                server.add(this::placeIronOre);
                step = Step.ORE;
            }
            case ORE -> {
                if (current != Blocks.iron_ore) return false;
                if (!testingTinkers) check.accept(!demolition.validIn(mc.theWorld), "Demolition rejects replacement ore");
                if (withGt) {
                    if (testingTinkers && ToolSet1710.miningUse(player.inventory.mainInventory[HAMMER])
                            != ToolSet1710.MiningUse.SNEAK) return false;
                    int slot = ToolSet1710.getMiningHotbarSlot(player, mc.theWorld, sample.x, sample.y, sample.z);
                    if (slot != HAMMER) return fail("Unexpected mining slot " + slot, mc, check);
                    check.accept(true, "Mining tool selection chose the "
                            + (testingTinkers ? "Tinkers' hammer" : "GT steel hard hammer") + " for iron ore, slot=" + slot);
                    player.inventory.currentItem = slot;
                    mc.playerController.updateController();
                    step = Step.HARVEST;
                    since = tick;
                } else {
                    return true;
                }
            }
            case HARVEST -> {
                if (tick - since > 180) return fail("No confirmed iron ore drop", mc, check);
                if (current == Blocks.iron_ore) {
                    var aim = InputOverrideHandler.findReachableBlockHit(mc, sample);
                    if (aim == null) return fail("Cannot aim at the sample", mc, check);
                    nav.input().clearAllKeys();
                    nav.input().aimToMine(sample, aim, player);
                    // 空闲导航每个客户端 tick 只消费一次按键，不在探针内重复调用 tickBreak。
                } else {
                    nav.input().stopAll(mc);
                    if (hammerDrop != null && mc.theWorld.isAirBlock(sample.x, sample.y, sample.z)) {
                        check.accept(true, "Server confirmed " + (testingTinkers ? "sneaking Tinkers' hammer" : "hard hammer")
                                + " mining, adjacent stone intact, drop=" + hammerDrop);
                        if (!testingTinkers && Loader.isModLoaded("TConstruct")) {
                            var spec = TinkersRecipeBridge.getAvailableTools().stream()
                                    .filter(t -> "TConstruct:hammer".equalsIgnoreCase(t.registryId)).findFirst().orElse(null);
                            var hammer = TinkersRecipeBridge.buildToolStack(spec, 10, 2, 2, 2);
                            if (hammer == null || ToolSet1710.miningUse(hammer) != ToolSet1710.MiningUse.SNEAK) {
                                return fail("Cannot build the registered Tinkers' hammer", mc, check);
                            }
                            // 第二份样本放在玩家的另一侧，避免把硬锤留下的掉落物算进来。
                            testingTinkers = true;
                            sample = origin.offset(0, 0, -2);
                            hammerDrop = null;
                            server.add(() -> {
                                var owner = serverPlayer();
                                owner.inventory.mainInventory[HAMMER] = hammer;
                                owner.inventoryContainer.detectAndSendChanges();
                                placeIronOre();
                            });
                            step = Step.ORE;
                            since = tick;
                            return false;
                        }
                        return true;
                    }
                }
                boolean usingTinkers = testingTinkers;
                server.add(() -> verifyHarvest(usingTinkers));
            }
            default -> throw new IllegalStateException("Unexpected stage " + step);
        }
        return false;
    }

    private void prepare() {
        try {
            var world = DimensionManager.getWorld(0);
            var player = serverPlayer();
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    world.setBlock(origin.x + dx, origin.y - 1, origin.z + dz, Blocks.stone, 0, 3);
                    for (int dy = 0; dy <= 2; dy++) {
                        world.setBlockToAir(origin.x + dx, origin.y + dy, origin.z + dz);
                    }
                }
            }
            replaceSample(Blocks.dirt);
            if (withGt) addHammer(player);
            ready = true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            serverError = "Setup failed " + e;
        }
    }

    private static void addHammer(EntityPlayerMP player) throws ReflectiveOperationException {
        var key = GtCraftTools.Role.HARD_HAMMER.key();
        var item = (Item) Item.itemRegistry.getObject(key.registryId);
        var create = item.getClass().getMethod("getToolWithStats", int.class, int.class,
                Materials.class, Materials.class, long[].class);
        player.inventory.mainInventory[HAMMER] = (ItemStack) create.invoke(item, key.meta, 1,
                Materials.Steel, Materials.Steel, null);
        player.inventoryContainer.detectAndSendChanges();
    }

    private void replaceSample(Block block) {
        DimensionManager.getWorld(0).setBlock(sample.x, sample.y, sample.z, block, 0, 3);
    }

    private void placeIronOre() {
        var world = DimensionManager.getWorld(0);
        world.setBlock(sample.x - 1, sample.y, sample.z, Blocks.stone, 0, 3);
        world.setBlock(sample.x + 1, sample.y, sample.z, Blocks.stone, 0, 3);
        if (withGt && nearbyDrop() != null) serverError = "Pre-existing item in hammer test volume";
        replaceSample(Blocks.iron_ore);
    }

    private void verifyHarvest(boolean usingTinkers) {
        if (usingTinkers != testingTinkers || hammerDrop != null) return;
        var world = DimensionManager.getWorld(0);
        var owner = serverPlayer();
        var tool = owner.getHeldItem();
        boolean sneakingTool = ToolSet1710.miningUse(tool) == ToolSet1710.MiningUse.SNEAK;
        if (usingTinkers && sneakingTool) serverSneaked |= owner.isSneaking();
        if (!world.isAirBlock(sample.x, sample.y, sample.z)) return;
        var key = GtCraftTools.Role.HARD_HAMMER.key();
        if (usingTinkers ? !sneakingTool || !serverSneaked
                : tool == null || tool.getItem() != Item.itemRegistry.getObject(key.registryId) || tool.getItemDamage() != key.meta) {
            serverError = "Server did not confirm the expected hammer or sneak state";
        } else if (world.getBlock(sample.x - 1, sample.y, sample.z) != Blocks.stone
                || world.getBlock(sample.x + 1, sample.y, sample.z) != Blocks.stone
                || world.getBlock(sample.x, sample.y - 1, sample.z) != Blocks.stone) {
            serverError = "Mining damaged a neighbouring block";
        } else {
            // GT 工具可以转换掉落物，按服务端实际生成的物品记录。
            var drop = nearbyDrop();
            if (drop != null) hammerDrop = Item.itemRegistry.getNameForObject(drop.getItem())
                    + "@" + drop.getItemDamage() + " x" + drop.stackSize;
        }
    }

    private ItemStack nearbyDrop() {
        @SuppressWarnings("unchecked")
        List<EntityItem> items = DimensionManager.getWorld(0).getEntitiesWithinAABB(EntityItem.class,
                AxisAlignedBB.getBoundingBox(sample.x - 1, sample.y - 1, sample.z - 1,
                        sample.x + 2, sample.y + 3, sample.z + 2));
        for (var entity : items) {
            var stack = entity.getEntityItem();
            if (!entity.isDead && stack != null && stack.stackSize > 0) return stack;
        }
        return null;
    }

    private static EntityPlayerMP serverPlayer() {
        return (EntityPlayerMP) DimensionManager.getWorld(0).playerEntities.get(0);
    }

    private boolean fail(String reason, Minecraft mc, BiConsumer<Boolean, String> check) {
        nav.input().stopAll(mc);
        check.accept(false, reason + " stage=" + step + " feet=" + InputOverrideHandler.getPlayerFeet(mc.thePlayer));
        return true;
    }
}
