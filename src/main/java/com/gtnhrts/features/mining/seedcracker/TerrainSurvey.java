package com.gtnhrts.features.mining.seedcracker;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.gtnhrts.compat.ChunkBiomeReader;
import com.gtnhrts.features.mining.math.GtnhOreSimMath;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.biome.WorldChunkManager;
import net.minecraft.world.chunk.Chunk;

/** 客户端线程采集主世界证据。后台求解只接收不可变快照。 */
final class TerrainSurvey {
    // 第一个坐标是区块中心，与原版群系验证使用的坐标一致。
    private static final int[] OFFSETS = { 8 * 16 + 8, 34, 45, 210, 221 };
    private final Set<Long> rwg = new HashSet<>();
    private final Set<Long> rwg2 = new HashSet<>();
    private TerrainProfile.Mode type = TerrainProfile.Mode.UNKNOWN;
    private TerrainProfile.Family manager = TerrainProfile.Family.UNKNOWN;

    // 世界类型和群系管理器必须取自本次连接，只恢复实际观察过的区块。
    void copyTo(SeedScanStore.Data data) {
        data.rwg = List.copyOf(rwg);
        data.rwg2 = List.copyOf(rwg2);
    }

    void restore(SeedScanStore.Data data) {
        rwg.addAll(data.rwg);
        rwg2.addAll(data.rwg2);
    }

    void clear() {
        rwg.clear();
        rwg2.clear();
        type = TerrainProfile.Mode.UNKNOWN;
        manager = TerrainProfile.Family.UNKNOWN;
    }

    void identify(World world) {
        if (world == null || world.provider == null || world.provider.dimensionId != 0) return;
        var info = world.getWorldInfo();
        var declared = info == null ? null : info.getTerrainType();
        type = TerrainProfile.Mode.from(declared == null ? null : declared.getWorldTypeName());
        WorldChunkManager active = world.getWorldChunkManager();
        manager = active == null ? TerrainProfile.Family.UNKNOWN
                : TerrainProfile.managerFamily(active.getClass().getName());
    }

    BiomeGenBase observe(Chunk chunk) {
        BiomeGenBase[] samples = ChunkBiomeReader.sample(chunk, OFFSETS);
        if (samples == null || samples[0] == null) return null;
        long key = GtnhOreSimMath.packChunkPos(chunk.xPosition, chunk.zPosition);
        for (BiomeGenBase sample : samples) {
            if (sample == null) continue;
            switch (TerrainProfile.biomeFamily(sample.getClass().getName())) {
                case RWG -> rwg.add(key);
                case RWG2 -> rwg2.add(key);
                default -> { }
            }
        }
        return samples[0];
    }

    TerrainProfile snapshot() {
        return new TerrainProfile(type, manager, rwg.size(), rwg2.size());
    }
}
