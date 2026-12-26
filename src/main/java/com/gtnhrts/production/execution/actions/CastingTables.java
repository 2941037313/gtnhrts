package com.gtnhrts.production.execution.actions;

import com.gtnhrts.compat.tinkers.TinkersRecipeBridge;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import net.minecraft.inventory.IInventory;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** A reusable cast belongs to its table unless we brought it in the player inventory. */
final class CastingTables {
    private CastingTables() {}

    record Available(WorldStation station, ItemKey mold) {
        WorldStation liveStation() {
            return station.withSetup(mold == null ? ProductionLine.Setup.AUTO
                    : new ProductionLine.Setup(List.of(mold), List.of(), -1));
        }
    }

    static List<Available> find(World world, WorldStation primary, IngredientSpec mold,
                                int carried, int batches, BlockPos3 feet, java.util.Set<BlockPos3> reserved) {
        var candidates = new ArrayList<Available>();
        for (var table : StationRegistry.get().getStationsOfType(primary.type)) {
            if (!sameSmeltery(primary, table) || !StorageAccessConfig.get().isPublicStationPermitted(table, feet)
                    || !StorageAccessConfig.get().canOperateDirectly(table)) continue;
            var pos = table.pos;
            var faucet = pos.up();
            if (reserved.contains(pos) || reserved.contains(faucet)) continue;
            var tile = world.getTileEntity(pos.x, pos.y, pos.z);
            String expected = primary.type == StationType.TIC_CASTING_TABLE ? "CastingTableLogic" : "CastingBasinLogic";
            if (!(tile instanceof IInventory inv) || tile.isInvalid() || !tile.getClass().getName().endsWith(expected)
                    || inv.getSizeInventory() < 2 || inv.getStackInSlot(1) != null
                    || TinkersRecipeBridge.getCastingLiquid(tile) != null
                    || TinkersRecipeBridge.getCastingDelay(tile) > 0
                    || TinkersRecipeBridge.isFaucetActive(world.getTileEntity(faucet.x, faucet.y, faucet.z))
                    || !TinkersRecipeBridge.feedsFromSmeltery(world, faucet, primary.getLinkedSmelteryPos())) continue;
            var stack = inv.getStackInSlot(0);
            var key = stack == null ? null : ItemKeyAdapter.fromStack(stack);
            if (stack != null && (key == null || mold == null || !mold.accepts(key))) continue;
            candidates.add(new Available(table, key));
        }
        candidates.sort(java.util.Comparator.comparingDouble(a -> a.station.pos.distSq(primary.pos)));
        return select(primary, candidates, mold, carried, batches);
    }

    private static boolean sameSmeltery(WorldStation primary, WorldStation table) {
        return primary.type == table.type && primary.getLinkedSmelteryPos() != null
                && primary.getLinkedSmelteryPos().equals(table.getLinkedSmelteryPos())
                && table.pos.up().equals(table.getLinkedFaucetPos());
    }

    /** Reserve the planned station first, then installed molds, then free tables with spare molds. */
    static List<Available> select(WorldStation primary, List<Available> candidates, IngredientSpec mold,
                                  int carried, int batches) {
        // Only replace a known empty, permitted primary with an installed mold.
        // A missing or protected primary must not silently change the plan.
        if (candidates.stream().noneMatch(c -> c.station.pos.equals(primary.pos)
                && (c.mold == null || mold != null && mold.accepts(c.mold)))) return List.of();
        var result = new ArrayList<Available>();
        var used = new HashSet<BlockPos3>();
        for (int pass = 0; pass < 3; pass++) {
            for (var table : candidates) {
                if (result.size() >= batches) break;
                if (!sameSmeltery(primary, table.station) || used.contains(table.station.pos)) continue;
                int priority = primary.pos.equals(table.station.pos) ? 0 : table.mold != null ? 1 : 2;
                if (pass != priority || table.mold != null && (mold == null || !mold.accepts(table.mold))) continue;
                if (table.mold == null && mold != null) {
                    if (carried <= 0) continue;
                    carried--;
                }
                result.add(table);
                used.add(table.station.pos);
            }
        }
        return result;
    }

    static int share(int total, int size, int index) {
        return total / size + (index < total % size ? 1 : 0);
    }
}
