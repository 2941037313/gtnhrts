package com.rtsforeman.legacy.features.crops;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.CropSeedKey;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.StationRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import java.util.*;

/** 实物仍在背包和已扫描的仓储中。档案按世界保存，不能凭档案生成或使用种子。 */
public final class CropSeedBank {
    private static final Gson JSON = new Gson();
    private CropSeedBank() {}

    private static Map<String,int[]> history() {
        String data = CropsFarmZoneStore.get().getBreeding("seeds");
        if (data != null) {
            try {
                Map<String,int[]> saved = JSON.fromJson(data, new TypeToken<LinkedHashMap<String,int[]>>(){}.getType());
                if (saved != null) {
                    saved.values().removeIf(s -> s == null || s.length != 3);
                    return saved;
                }
            } catch (RuntimeException ignored) {}
        }
        return new LinkedHashMap<>();
    }

    static void observe(Minecraft mc) {
        Map<String,int[]> best = history();
        boolean changed = false;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            String id = CropsNhRegistryBridge.identifySeedCropId(st);
            if (id != null) changed |= CropBreeding.record(best, id, CropsNhRegistryBridge.readSeedStatsFromStack(st));
        }
        if (changed) CropsFarmZoneStore.get().putBreeding("seeds", JSON.toJson(best));
    }

    public static List<String> list(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return Collections.emptyList();
        observe(mc);
        Map<String,int[]> best = history();
        Map<String,Integer> unknown = new TreeMap<>();
        Map<String,Integer> held = new TreeMap<>(), stored = new TreeMap<>();
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            String id = CropsNhRegistryBridge.identifySeedCropId(st);
            if (id != null) {
                held.merge(id, st.stackSize, Integer::sum);
                if (CropsNhRegistryBridge.isUnanalyzedBag(st)) unknown.merge(id, st.stackSize, Integer::sum);
            }
        }
        boolean changed = false;
        for (Map<ItemKey,Integer> chest : StationRegistry.get().getStorageContentsSnapshot().values()) {
            for (String id : CropsNhRegistryBridge.findObtainableCropIdsFromStock(chest)) {
                stored.putIfAbsent(id, 0);
            }
            for (Map.Entry<ItemKey,Integer> e : chest.entrySet()) {
                if (e.getValue() <= 0 || !e.getKey().registryId.contains("#seed=")) continue;
                var bag = CropSeedKey.fromKey(e.getKey());
                if (bag == null) continue;
                String id = bag.getString("crop");
                stored.merge(id, e.getValue(), Integer::sum);
                if (!bag.getBoolean("scan")) unknown.merge(id, e.getValue(), Integer::sum);
                changed |= CropBreeding.record(best, id, CropsNhRegistryBridge.readSeedStats(bag));
            }
        }
        if (changed) CropsFarmZoneStore.get().putBreeding("seeds", JSON.toJson(best));
        Set<String> ids = new TreeSet<>(best.keySet());
        ids.addAll(held.keySet());
        ids.addAll(stored.keySet());
        List<String> rows = new ArrayList<>();
        for (String id : ids) {
            int[] s = best.get(id);
            rows.add(CropsNhRegistryBridge.cropName(id) + " · 背包可播种 " + held.getOrDefault(id, 0)
                    + (stored.containsKey(id) ? (stored.get(id) > 0 ? " · 仓库种子袋 " + stored.get(id) : " · 仓库有替代种") : "")
                    + (unknown.containsKey(id) ? " · 其中未鉴定 " + unknown.get(id) : "")
                    + (s == null ? "" : " · 历史 " + s[0] + "/" + s[1] + "/" + s[2]));
        }
        return rows;
    }

    /** 成品只计真实种子袋。甘蔗等替代品仍可播种，但不能抵交收种任务。 */
    static int bags(Minecraft mc, String id, CropBreeding.StatGoal goal) {
        int count = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (!CropsNhRegistryBridge.isSeedBag(st)
                    || !CropsNhPlanner.cropIdMatches(CropsNhRegistryBridge.identifySeedCropId(st), id)) continue;
            if (goal != null) {
                int[] stats = CropsNhRegistryBridge.readSeedStatsFromStack(st);
                if (!goal.accepts(stats[0], stats[1], stats[2])) continue;
            }
            count += st.stackSize;
        }
        return count;
    }

    static boolean hasBag(Map<ItemKey,Integer> stock, String id) {
        for (var e : stock.entrySet()) {
            if (e.getValue() == null || e.getValue() <= 0) continue;
            var bag = CropSeedKey.fromKey(e.getKey());
            if (bag != null && CropsNhPlanner.cropIdMatches(bag.getString("crop"), id)) return true;
        }
        return false;
    }

    /** 先比较纯属性分。只有同分时，才依次优先真袋、已鉴定和快捷栏。 */
    static int rank(int score, boolean bag, boolean scanned, boolean hotbar) {
        return score * 8 + (bag ? 4 : 0) + (bag && scanned ? 2 : 0) + (hotbar ? 1 : 0);
    }

    static int bestSlot(ItemStack[] inventory, String cropId, CropBreeding.StatGoal goal) {
        if (cropId == null || cropId.isEmpty()) return -1;
        int slot = -1, best = Integer.MIN_VALUE;
        for (int i = 0; i < inventory.length; i++) {
            ItemStack st = inventory[i];
            if (!CropsFarmBuilderAction.isSeedForCrop(st, cropId)) continue;
            int[] stats = CropsNhRegistryBridge.readSeedStatsFromStack(st);
            int score = goal == null ? CropBreeding.score(stats) : goal.score(stats);
            int value = rank(score, CropsNhRegistryBridge.isSeedBag(st), !CropsNhRegistryBridge.isUnanalyzedBag(st), i < 9);
            if (value > best) {
                slot = i;
                best = value;
            }
        }
        return slot;
    }

    static int held(Minecraft mc, String id) {
        int count = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory)
            if (CropsNhPlanner.cropIdMatches(CropsNhRegistryBridge.identifySeedCropId(st), id)) count += st.stackSize;
        return count;
    }

    static boolean hasPlant(List<CropsNhPlanner.CropPlotState> plots,String id) {
        for (CropsNhPlanner.CropPlotState p : plots)
            if (!p.weed && !p.sick && CropsNhPlanner.cropIdMatches(p.cropId,id)) return true;
        return false;
    }

    /** 仅自动清除本轮双层架上新出现的非目标子代。原有植株和亲本继续走留种检查。 */
    static boolean isUnwantedOffspring(BlockPos3 confirmedCross, CropsNhPlanner.CropPlotState plant,
                                       String target, CropsNhPlanner.ActionType action) {
        return action == CropsNhPlanner.ActionType.CLEAR_UNWANTED_CROP
                && confirmedCross != null && plant != null && confirmedCross.equals(plant.pos)
                && !plant.isEmpty() && !CropsNhPlanner.cropIdMatches(plant.cropId,target);
    }

    static boolean lastPlant(Minecraft mc, List<CropsNhPlanner.CropPlotState> plots, CropsNhPlanner.CropPlotState plant) {
        if (plant == null || plant.isEmpty() || plant.weed) return false;
        return needsBackup(plots, plant, bags(mc,plant.cropId,null));
    }

    static boolean needsBackup(List<CropsNhPlanner.CropPlotState> plots, CropsNhPlanner.CropPlotState plant, int bags) {
        if (bags > 0) return false;
        for (CropsNhPlanner.CropPlotState other : plots)
            if (!other.pos.equals(plant.pos) && !other.weed && !other.sick
                    && CropsNhPlanner.cropIdMatches(plant.cropId, other.cropId)) return false;
        return true;
    }
}
