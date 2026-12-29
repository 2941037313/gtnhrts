package com.rtsforeman.legacy.features.mining;

import com.rtsforeman.legacy.features.mining.seedcracker.SeedObservations.StructureType;
import com.rtsforeman.legacy.features.mining.seedcracker.TerrainProfile;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.biome.WorldChunkManager;
import net.minecraft.world.gen.layer.GenLayer;
import net.minecraft.world.gen.layer.IntCache;

import java.util.Locale;
import java.util.Map;

import static java.util.Map.entry;

/** 仅在客户端线程分批查询独立的群系生成器。不能把联机客户端的占位种子当作服务器种子。 */
interface RadarBiomes {
    BiomeGenBase at(int x, int z);

    static BiomeGenBase byId(int id) {
        var registry = BiomeGenBase.getBiomeGenArray();
        return id >= 0 && id < registry.length ? registry[id] : null;
    }

    static RadarBiomes create(World world, TerrainProfile profile, long seed) {
        if (profile.conflict()) return null;
        if (profile.allowsVanillaCheck()) {
            GenLayer layer = GenLayer.initializeAllBiomeGenerators(seed, world.getWorldInfo().getTerrainType())[1];
            return (x, z) -> {
                synchronized (IntCache.class) {
                    IntCache.resetIntCache();
                    return byId(layer.getInts(x, z, 1, 1)[0]);
                }
            };
        }
        if (profile.declared() == TerrainProfile.Mode.RWG2 || profile.declared() == TerrainProfile.Mode.RWG2_CONTINENTS) {
            try {
                var manager = (WorldChunkManager) Class.forName("rwg2.world.ChunkManagerRealistic")
                        .getConstructor(long.class, boolean.class)
                        .newInstance(seed, profile.declared() == TerrainProfile.Mode.RWG2_CONTINENTS);
                return manager::getBiomeGenAt;
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return null;
            }
        }
        return null;
    }

    Map<String, String> NAMES = Map.ofEntries(
            entry("desert", "沙漠"), entry("oasis", "绿洲"), entry("ocean", "海洋"),
            entry("river", "河流"), entry("snow", "雪地"), entry("ice", "冰原"), entry("frozen", "冰冻"),
            entry("taiga", "针叶林"), entry("plains", "平原"), entry("plain", "平原"),
            entry("savanna", "热带草原"), entry("jungle", "丛林"), entry("swamp", "沼泽"),
            entry("forest", "森林"), entry("birch", "白桦林"), entry("roofed", "黑森林"),
            entry("mountain", "山地"), entry("hills", "丘陵"), entry("extreme hills", "高山"),
            entry("beach", "沙滩"), entry("mushroom", "蘑菇岛"), entry("mesa", "平顶山"),
            entry("wasteland", "荒地"), entry("marsh", "湿地"), entry("rainforest", "雨林"),
            entry("tundra", "苔原"), entry("volcano", "火山"), entry("bamboo", "竹林"));

    static String aliases(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        StringBuilder tags = new StringBuilder();
        NAMES.forEach((en, zh) -> { if (lower.contains(en)) tags.append(' ').append(zh); });
        return tags.toString();
    }

    /** 这些结构共用网格，只按群系线索区分，绝不据此声明已经生成。 */
    static StructureType scattered(String biomeName, boolean snow) {
        String name = biomeName.toLowerCase(Locale.ROOT);
        if (name.contains("desert") || name.contains("oasis") || name.contains("沙漠")) return StructureType.DESERT_PYRAMID;
        if (name.contains("jungle") || name.contains("rainforest") || name.contains("tropics") || name.contains("丛林")) return StructureType.JUNGLE_TEMPLE;
        if (name.contains("swamp") || name.contains("bayou") || name.contains("bog") || name.contains("沼泽")) return StructureType.WITCH_HUT;
        if (snow || name.contains("ice") || name.contains("snow") || name.contains("cold")
                || name.contains("frost") || name.contains("taiga") || name.contains("arctic") || name.contains("雪"))
            return StructureType.GTNH_IGLOO;
        return null;
    }
}
