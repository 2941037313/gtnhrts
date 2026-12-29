package com.rtsforeman.legacy.features.crops;

import com.rtsforeman.legacy.features.crops.CropSchedule.Field;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.world.StationRegistry;
import net.minecraft.client.Minecraft;

import java.util.*;

import static com.rtsforeman.legacy.features.crops.CropsNhPlanner.normalizeId;

/** 在客户端一次采集所有已指定的农田和可访问仓储。后台寻路只读这份快照。 */
record CropSurvey(List<Field> fields, Map<String,Integer> seeds, Set<String> planted, Map<ItemKey,Integer> stock,
                  CropBreeding.StatGoal goal) {
    static CropSurvey capture(Minecraft mc, List<CropsFarmZone> selected) {
        return capture(mc,selected,null);
    }

    static CropSurvey capture(Minecraft mc, List<CropsFarmZone> selected, CropBreeding.StatGoal goal) {
        List<Field> fields = new ArrayList<>();
        Set<String> live = new LinkedHashSet<>();
        for (CropsFarmZone zone : selected) {
            boolean loaded = mc.theWorld.checkChunksExist(zone.minX,zone.y-2,zone.minZ,zone.maxX,zone.y+1,zone.maxZ);
            Field field = new Field(zone,loaded ? CropsNhAutoController.scanFarmPlotsInZone(mc.theWorld,zone) : List.of(),loaded);
            fields.add(field);
            for (var plant : field.plots())
                if (plant.usablePlant()) live.add(plant.cropId);
        }
        Map<ItemKey,Integer> items = StationRegistry.get().collectAvailableStock(mc.thePlayer);
        Map<String,Integer> portable = new LinkedHashMap<>(CropsNhRegistryBridge.countAvailableSeeds(items));
        // AE 和普通仓储的可用库存已经包含背包。补上不能还原为 ItemKey 的种子，但不重复加算。
        for (String id : CropsNhAutoController.get().collectPlayerInventoryCrops(mc))
            portable.merge(id,CropSeedBank.held(mc,id),Math::max);
        return new CropSurvey(List.copyOf(fields),Map.copyOf(portable),Set.copyOf(live),Collections.unmodifiableMap(items),goal);
    }

    boolean hasBag(String crop) {
        return CropSeedBank.hasBag(stock, crop);
    }

    Set<String> owned() {
        Set<String> owned = new LinkedHashSet<>(seeds.keySet());
        owned.addAll(planted);
        return owned;
    }

    CropRoute route(String target, CropPageState.Mode mode) {
        CropRoute normal = normalRoute(target,mode);
        if (mode != CropPageState.Mode.IMPROVE || goal == null) return normal;
        var edge = CropInheritance.from(this,goal).prefer(target,CropsNhRegistryBridge.loadDeterministicMutations(),
                CropsNhRegistryBridge.loadMutationPools(),
                id -> planted.stream().anyMatch(p -> CropsNhPlanner.cropIdMatches(p,id))
                        || CropsNhRegistryBridge.canGrowCropWithStock(id,stock), normal);
        return edge == null ? normal : new CropRoute(List.of(edge),Set.of(),true);
    }

    CropRoute normalRoute(String target, CropPageState.Mode mode) {
        if (mode == CropPageState.Mode.BULK || mode == CropPageState.Mode.LEVEL) return new CropRoute(List.of(),Set.of());
        Set<String> established = new HashSet<>();
        for (String crop : planted) established.add(normalizeId(crop));
        return CropRoute.find(target,owned(),CropsNhRegistryBridge.loadDeterministicMutations(),
                CropsNhRegistryBridge.loadMutationPools(),
                (out,pool,known,recipes) -> CropsNhRegistryBridge.chooseBestPoolParents(out,pool,known,recipes,stock),
                id -> established.contains(normalizeId(id)) || CropsNhRegistryBridge.canGrowCropWithStock(id,stock),
                id -> !CropsNhRegistryBridge.getAlternateSeedKeys(id).isEmpty());
    }

}
