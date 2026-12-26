package com.gtnhrts.features.botania;

import com.gtnhrts.building.projection.DemolitionManager;
import com.gtnhrts.compat.botania.BotaniaBridge;
import com.gtnhrts.compat.botania.BotaniaBridge.RecipeInfo;
import com.gtnhrts.compat.botania.BotaniaBridge.StationSnapshot;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.GtnhToolMatcher;
import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.execution.actions.MineBlockAction;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemBlock;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** Only an acknowledged air -> our input -> purified output transition can authorize a harvest. */
final class PureDaisyCycle {
    private enum Phase { PLACE, VERIFY, GROW, MINE, PICKUP, DONE }

    /** Losing sight of an owned block or observing a replacement permanently revokes the mining right. */
    enum Ownership {
        UNCONFIRMED, PLANTED, PURIFIED, LOST;

        Ownership observe(boolean paid, boolean sameInput, boolean output) {
            return switch (this) {
                case UNCONFIRMED -> paid && sameInput ? PLANTED : UNCONFIRMED;
                case PLANTED -> output ? PURIFIED : sameInput ? PLANTED : LOST;
                case PURIFIED -> output ? PURIFIED : LOST;
                case LOST -> LOST;
            };
        }
    }

    private static final class Placement {
        final BlockPos3 pos;
        final ItemKey item;
        Block input;
        int meta, before, emptyBuckets;
        Ownership ownership = Ownership.UNCONFIRMED;

        Placement(BlockPos3 pos, ItemKey item) {
            this.pos = pos;
            this.item = item;
        }
    }

    private final RecipeInfo recipe;
    private final List<Placement> ring = new ArrayList<>();
    private final Set<Integer> oldDrops = new HashSet<>();
    private String status = "";
    private Phase phase = Phase.PLACE;
    private MineBlockAction mine;
    private SilkHarvest silk;
    private Placement picking;
    private int next, cooldown, ticks, confirmed, beforeHarvest;
    private boolean failed;

    PureDaisyCycle(RecipeInfo recipe, List<BlockPos3> sites, List<ItemKey> items) {
        this.recipe = recipe;
        for (int i = 0; i < sites.size(); i++) ring.add(new Placement(sites.get(i), items.get(i)));
    }

    static List<BlockPos3> neighbors(BlockPos3 flower) {
        var positions = new ArrayList<BlockPos3>(8);
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) {
            if (x != 0 || z != 0) positions.add(flower.offset(x, 0, z));
        }
        return positions;
    }

    static List<BlockPos3> sites(Minecraft mc, BlockPos3 flower, RecipeInfo recipe) {
        var sites = neighbors(flower);
        sites.removeIf(pos -> !free(mc, pos, recipe));
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        // Place far to near so the next support face is less likely to be hidden.
        sites.sort(Comparator.comparingDouble((BlockPos3 p) -> p.distSq(feet)).reversed());
        return sites;
    }

    private static boolean allowed(Minecraft mc, BlockPos3 pos) {
        return pos.y > 0 && pos.y < 255 && mc.theWorld.blockExists(pos.x, pos.y, pos.z)
                && StorageAccessConfig.get().isMachinePartPermitted(pos)
                && mc.theWorld.canMineBlock(mc.thePlayer, pos.x, pos.y, pos.z);
    }

    private static boolean free(Minecraft mc, BlockPos3 pos, RecipeInfo recipe) {
        World world = mc.theWorld;
        BlockPos3 support = pos.down();
        return allowed(mc, pos) && allowed(mc, support)
                && world.getBlock(pos.x, pos.y, pos.z) == Blocks.air
                && world.getTileEntity(pos.x, pos.y, pos.z) == null
                && world.getTileEntity(support.x, support.y, support.z) == null
                && World.doesBlockHaveSolidTopSurface(world, support.x, support.y, support.z)
                && (!recipe.silkTouch || world.getSavedLightValue(EnumSkyBlock.Block, pos.x, pos.y, pos.z) <= 11)
                && (!recipe.waterInput || enclosed(mc, pos));
    }

    static boolean safeBasin(boolean evaporates, boolean floor, int solidSides) {
        return !evaporates && floor && solidSides == 4;
    }

    private static boolean enclosed(Minecraft mc, BlockPos3 pos) {
        int walls = 0;
        boolean floor = false;
        for (ForgeDirection side : ForgeDirection.VALID_DIRECTIONS) {
            if (side == ForgeDirection.UP) continue;
            BlockPos3 wall = pos.offset(side.offsetX, side.offsetY, side.offsetZ);
            if (!allowed(mc, wall) || mc.theWorld.getTileEntity(wall.x, wall.y, wall.z) != null) return false;
            Block block = mc.theWorld.getBlock(wall.x, wall.y, wall.z);
            if (!block.getMaterial().blocksMovement() || !block.isNormalCube(mc.theWorld, wall.x, wall.y, wall.z))
                return false;
            if (side == ForgeDirection.DOWN) floor = true;
            else walls++;
        }
        return safeBasin(mc.theWorld.provider.isHellWorld, floor, walls);
    }

    void tick(Minecraft mc, StationSnapshot station, BotaniaMovement movement) {
        if (failed || done()) return;
        for (Placement placed : ring) {
            if (placed.ownership == Ownership.UNCONFIRMED) continue;
            if (placed == picking && (phase == Phase.PICKUP || phase == Phase.MINE && air(mc, placed.pos))) continue;
            if (!observe(mc, placed)) {
                fail(zhEn("净化方块已改变、卸载或受保护，不再挖掘 ", "Block changed, unloaded or protected. Will not mine ") + placed.pos);
                return;
            }
        }
        if (cooldown > 0) { cooldown--; return; }
        switch (phase) {
            case PLACE -> place(mc, station, movement);
            case VERIFY -> confirmPlacement(mc);
            case GROW -> waitForOutput(mc);
            case MINE -> harvest(mc, movement);
            case PICKUP -> pickup(mc, movement);
            default -> { }
        }
    }

    private static boolean air(Minecraft mc, BlockPos3 pos) {
        return mc.theWorld.blockExists(pos.x, pos.y, pos.z) && mc.theWorld.getBlock(pos.x, pos.y, pos.z) == Blocks.air;
    }

    private boolean observe(Minecraft mc, Placement placed) {
        BlockPos3 pos = placed.pos;
        if (!allowed(mc, pos) || mc.theWorld.getTileEntity(pos.x, pos.y, pos.z) != null) {
            placed.ownership = Ownership.LOST;
            return false;
        }
        Block block = mc.theWorld.getBlock(pos.x, pos.y, pos.z);
        int meta = mc.theWorld.getBlockMetadata(pos.x, pos.y, pos.z);
        boolean paid = placed.ownership != Ownership.UNCONFIRMED || BotaniaInventory.count(mc, placed.item) == placed.before - 1
                && (!recipe.waterInput || BotaniaAutoController.emptyBuckets(mc) > placed.emptyBuckets);
        boolean input = (block == placed.input || recipe.waterInput && block == Blocks.flowing_water) && meta == placed.meta;
        if (placed.ownership == Ownership.UNCONFIRMED && block != Blocks.air && !input
                || input && recipe.waterInput && !enclosed(mc, pos)) {
            placed.ownership = Ownership.LOST;
            return false;
        }
        placed.ownership = placed.ownership.observe(paid, input,
                recipe.isPurified(block, meta));
        return placed.ownership != Ownership.LOST;
    }

    private void place(Minecraft mc, StationSnapshot station, BotaniaMovement movement) {
        Placement placing = ring.get(next);
        BlockPos3 pos = placing.pos;
        status = zhEn("放置净化材料 ", "Placing ") + (next + 1) + "/" + ring.size() + " " + pos;
        if (!free(mc, pos, recipe)) {
            // The player may build while the task is walking. This position is never adopted as ours.
            ring.remove(next);
            movement.cancel();
            if (ring.isEmpty()) { phase = Phase.DONE; return; }
            if (next == ring.size()) phase = Phase.GROW;
            return;
        }
        var aim = movement.reach(mc, pos.down(), BotaniaMovement.Approach.PLACE);
        if (aim == null) return;
        int slot = BotaniaInventory.find(mc, recipe, placing.item);
        if (slot < 0) { fail(zhEn("缺少净化材料 ", "Missing block ") + placing.item.displayName); return; }
        if (!BotaniaInventory.equip(mc, slot)) {
            if (++ticks > 10) fail(zhEn("无法确认净化材料", "Cannot verify the held block"));
            cooldown = 3;
            return;
        }
        var hand = mc.thePlayer.getCurrentEquippedItem();
        if (!BotaniaInventory.usable(hand, placing.item, recipe) || !recipe.waterInput && !(hand.getItem() instanceof ItemBlock)
                || !mc.thePlayer.canPlayerEdit(pos.x, pos.y, pos.z, 1, hand)
                || !BotaniaBridge.matches(recipe, station, List.of(placing.item), mc.theWorld, pos)) {
            fail(zhEn("净化配方、材料或操作权限不符 ", "Recipe, material or edit permission mismatch at ") + pos);
            return;
        }
        if (recipe.silkTouch && SilkHarvest.findTool(mc, recipe) < 0) {
            fail(zhEn("精准采集工具不可用，未放置材料", "Silk Touch tool unavailable. Placement stopped"));
            return;
        }
        placing.input = recipe.waterInput ? Blocks.water : Block.getBlockFromItem(hand.getItem());
        placing.meta = recipe.waterInput ? 0 : hand.getItem().getMetadata(hand.getItemDamage());
        placing.before = BotaniaInventory.count(mc, placing.item);
        placing.emptyBuckets = recipe.waterInput ? BotaniaAutoController.emptyBuckets(mc) : 0;
        if (recipe.waterInput) {
            var ray = InputOverrideHandler.rayTraceFromPlayer(mc, aim.rotation, mc.playerController.getBlockReachDistance());
            if (ray == null || ray.blockX != pos.x || ray.blockY != pos.y - 1 || ray.blockZ != pos.z
                    || ray.sideHit != ForgeDirection.UP.ordinal() || !free(mc, pos, recipe)) {
                fail(zhEn("水桶目标被遮挡，未放水", "Bucket target obstructed. No water placed"));
                return;
            }
        }
        phase = Phase.VERIFY;
        ticks = 0;
        cooldown = 5;
        if (recipe.waterInput) InputOverrideHandler.sendUseItemFacing(mc, hand, aim.rotation);
        else if (!InputOverrideHandler.rightClickBlockWithSneak(mc, hand, aim, true))
            fail(zhEn("放置被拒绝，未取得方块所有权 ", "Placement was rejected at ") + pos);
    }

    private void confirmPlacement(Minecraft mc) {
        Placement placed = ring.get(next);
        if (!observe(mc, placed) || ++ticks > 100) {
            fail(zhEn("无法确认方块放置及材料扣除 ", "Unconfirmed placement or consumption at ") + placed.pos);
            return;
        }
        if (placed.ownership != Ownership.PLANTED) return;
        ticks = 0;
        phase = ++next < ring.size() ? Phase.PLACE : Phase.GROW;
    }

    private void waitForOutput(Minecraft mc) {
        status = zhEn("等待白雏菊净化，剩余 ", "Waiting for purification, remaining ") + ring.size();
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        picking = ring.stream().filter(p -> p.ownership == Ownership.PURIFIED)
                .min(Comparator.comparingDouble(p -> p.pos.distSq(feet))).orElse(null);
        if (picking != null) {
            phase = Phase.MINE;
            ticks = 0;
        } else if (++ticks > 3600) {
            fail(zhEn("等待净化超时，已保留原材料", "Purification timed out. Inputs left in place"));
        }
    }

    private void harvest(Minecraft mc, BotaniaMovement movement) {
        BlockPos3 pos = picking.pos;
        if (air(mc, pos)) {
            if (mine != null || silk != null) beginPickup(mc);
            else {
                picking.ownership = Ownership.LOST;
                fail(zhEn("净化方块已被取走 ", "Purified block already removed at ") + pos);
            }
            return;
        }
        if (picking.ownership != Ownership.PURIFIED || !allowed(mc, pos)) {
            fail(zhEn("不再拥有净化目标 ", "Lost ownership of ") + pos);
            return;
        }
        if (mine == null && silk == null) {
            if (movement.reach(mc, pos, BotaniaMovement.Approach.CLICK) == null) return;
            var original = DemolitionManager.directTarget(mc.theWorld, pos);
            if (original == null) { fail(zhEn("采集位置受保护 ", "Protected harvest position ") + pos); return; }
            if (recipe.silkTouch) {
                int slot = SilkHarvest.findTool(mc, recipe);
                if (slot < 0) { fail(zhEn("需要单格精准采集工具", "A single-block Silk Touch tool is required")); return; }
                if (!BotaniaInventory.equip(mc, slot)) {
                    if (++ticks > 10) fail(zhEn("无法确认精准采集工具", "Cannot verify the Silk Touch tool"));
                    cooldown = 3;
                    return;
                }
                silk = new SilkHarvest(original, mc.thePlayer.getCurrentEquippedItem());
            } else {
                var match = GtnhToolMatcher.selectBestToolFromInventory(mc.thePlayer, mc.theWorld, pos, true);
                if (match.slot == GtnhToolMatcher.SLOT_REJECTED_ONLY_AOE || match.slot == GtnhToolMatcher.SLOT_UNBREAKABLE
                        || match.requirement.requiresToolToDrop && (match.slot < 0 || !match.matchedExactToolAndLevel)) {
                    fail(zhEn("需要能安全收取方块的单格工具 ", "A safe single-block harvest tool is needed at ") + pos);
                    return;
                }
                mine = new MineBlockAction(original, false, true);
            }
            beforeHarvest = BotaniaInventory.outputCount(mc, recipe);
            oldDrops.clear();
            for (var drop : BotaniaMovement.drops(mc, pos, 1.5, 2.0)) oldDrops.add(drop.getEntityId());
        }
        status = zhEn("采集本轮净化方块 ", "Harvesting our purified block ") + pos;
        if (silk != null && !silk.tick(mc)) {
            fail(zhEn("无法精准采集，已保留方块 ", "Cannot safely Silk Touch the block at ") + pos);
        } else if (mine != null && mine.tick(mc) == IExecutionStep.Status.FAILED) {
            fail(mine.getFailureReason());
        } else if (air(mc, pos)) {
            beginPickup(mc);
        }
    }

    private void beginPickup(Minecraft mc) {
        cancel(mc);
        phase = Phase.PICKUP;
        ticks = 0;
        cooldown = 3;
    }

    private void pickup(Minecraft mc, BotaniaMovement movement) {
        if (!allowed(mc, picking.pos) || !air(mc, picking.pos)) {
            fail(zhEn("采集位置已发生变化，不会再次挖掘 ", "Harvest position changed. Will not mine again at ") + picking.pos);
            return;
        }
        if (BotaniaInventory.outputCount(mc, recipe) > beforeHarvest) {
            movement.cancel();
            confirmed++;
            ring.remove(picking);
            picking = null;
            ticks = 0;
            phase = ring.isEmpty() ? Phase.DONE : Phase.GROW;
            return;
        }
        status = zhEn("等待净化产物入包 ", "Picking up purified block ") + picking.pos;
        if (++ticks > 400) { fail(zhEn("尚未收取净化产物 ", "Purified output not collected at ") + picking.pos); return; }
        for (var drop : BotaniaMovement.drops(mc, picking.pos, 1.5, 2.0)) {
            if (!oldDrops.contains(drop.getEntityId()) && recipe.isOutput(drop.getEntityItem())) {
                movement.collect(mc, drop);
                break;
            }
        }
    }

    void cancel(Minecraft mc) {
        if (mine != null) mine.cancel(mc);
        if (silk != null) silk.cancel(mc);
        mine = null;
        silk = null;
    }

    private void fail(String reason) { failed = true; status = reason; }
    void resume() { failed = false; ticks = 0; }
    boolean failed() { return failed; }
    boolean done() { return phase == Phase.DONE; }
    String status() { return status; }
    int takeConfirmed() { int count = confirmed; confirmed = 0; return count; }
}
