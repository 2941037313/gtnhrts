package com.gtnhrts.features.mining.seedcracker;

import com.gtnhrts.features.mining.seedcracker.SeedObservations.OilSpringObs;
import com.gtnhrts.world.BlockPos3;
import cpw.mods.fml.common.registry.GameRegistry;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 在已有区块的高度图上找露天石油源，只在命中后核对油柱和四个方向的分流。 */
final class OilSpringSurvey {
    static final int LIMIT = 256;
    private final Map<Long, OilSpringObs> springs = new LinkedHashMap<>();
    // 浅油池可用于导航，不能作为生成器样本。只有完整喷口才会进入 springs。
    private final List<BlockPos3> pools = new ArrayList<>();
    private long poolRevision;
    private OilSpringEvidence.Rules rules = OilSpringEvidence.GTNH;
    private Block oil;

    Block block() { return oil; }
    List<BlockPos3> pools() { return List.copyOf(pools); }

    List<BlockPos3> destinations() {
        var result = new ArrayList<>(pools);
        for (var s : springs.values()) result.add(new BlockPos3(s.x(), s.y(), s.z()));
        return List.copyOf(result);
    }

    void identify() {
        oil = GameRegistry.findBlock("BuildCraft|Energy", "blockOil");
        if (oil == null || oil == Blocks.air) {
            oil = null;
            return;
        }
        rules = OilSpringEvidence.Rules.installed();
    }

    interface Columns {
        int top(int x, int z);
        boolean source(int x, int y, int z);
    }

    private static final class LoadedColumns implements Columns {
        private final Chunk[] chunks = new Chunk[9];
        private final int cx, cz;
        private final Block oil;

        LoadedColumns(World world, Chunk center, Block oil) {
            cx = center.xPosition;
            cz = center.zPosition;
            this.oil = oil;
            chunks[4] = center;
            var loaded = world.getChunkProvider();
            for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dz == 0 || !loaded.chunkExists(cx + dx, cz + dz)) continue;
                Chunk c = world.getChunkFromChunkCoords(cx + dx, cz + dz);
                if (c != null && c.isChunkLoaded && !c.isEmpty()) chunks[4 + dx + 3 * dz] = c;
            }
        }

        private Chunk at(int x, int z) {
            return chunks[4 + ((x >> 4) - cx) + 3 * ((z >> 4) - cz)];
        }

        @Override public int top(int x, int z) {
            Chunk c = at(x, z);
            return c == null ? -1 : c.getHeightValue(x & 15, z & 15) - 1;
        }

        @Override public boolean source(int x, int y, int z) {
            Chunk c = at(x, z);
            return c != null && c.getBlock(x & 15, y, z & 15) == oil
                    && c.getBlockMetadata(x & 15, y, z & 15) == 0;
        }
    }

    boolean observe(World world, Chunk chunk) {
        if (oil == null) return false;
        long before = poolRevision;
        return observe(new LoadedColumns(world, chunk, oil), chunk.xPosition, chunk.zPosition)
                || before != poolRevision;
    }

    boolean observe(Columns columns, int cx, int cz) {
        boolean changed = false;
        // 当最后一侧区块到达时也补看相邻区块一格宽的边缘，无需重新扫整片地形。
        for (int dx = -1; dx <= 16; dx++) {
            int margin = dx >= 0 && dx < 16 ? 1 : 0;
            for (int dz = -margin; dz < 16 + margin; dz++) {
                int x = (cx << 4) + dx, z = (cz << 4) + dz;
                int y = columns.top(x, z);
                if (y < 1 || y > 254 || !columns.source(x, y, z)) continue;
                var spring = y >= 42 ? detect(columns, x, y, z, rules.armDrop()) : null;
                if (spring != null) changed |= add(spring);
                // 两个相邻的露天源方块即可导航，排除单个散落的油桶和流动油。
                else if (adjacentSource(columns, x + 1, y, z) || adjacentSource(columns, x, y, z + 1)) {
                    addPool(x, y, z);
                }
            }
        }
        return changed;
    }

    private static boolean adjacentSource(Columns columns, int x, int y, int z) {
        return columns.top(x, z) == y && columns.source(x, y, z);
    }

    private static boolean nearby(BlockPos3 point, int x, int z) {
        long dx = (long) point.x - x, dz = (long) point.z - z;
        return dx * dx + dz * dz <= 12 * 12;
    }

    void addPool(int x, int y, int z) {
        if (y < 1 || y > 254 || Math.abs((long) x) > 30000000 || Math.abs((long) z) > 30000000) return;
        for (var p : pools) if (nearby(p, x, z)) return;
        var point = new BlockPos3(x, y, z);
        for (var s : springs.values()) if (nearby(point, s.x(), s.z())) return;
        if (pools.size() == LIMIT) pools.remove(0);
        pools.add(point);
        poolRevision++;
    }

    private static OilSpringObs detect(Columns c, int x, int y, int z, int drop) {
        // 小油洼、倒下的一桶油和普通流动方块不算。天然结构从地下油球连续延伸至喷口。
        if (y <= drop + 1) return null;
        for (int d = 1; d <= Math.max(10, drop + 1); d++) if (!c.source(x, y-d, z)) return null;
        int arms = 0;
        for (int side = 0; side < 4; side++) {
            int nx = x + (side == 0 ? 1 : side == 1 ? -1 : 0);
            int nz = z + (side == 2 ? 1 : side == 3 ? -1 : 0);
            if (c.top(nx, nz) < 0 || c.source(nx, y, nz) || c.source(nx, y-drop+1, nz)) return null;
            if (c.source(nx, y-drop, nz)) {
                if (!c.source(nx, y-drop-1, nz)) return null;
                arms++;
            }
        }
        if (arms != 0 && arms != 4) return null;
        return new OilSpringObs(x, y, z, arms == 4);
    }

    private long key(OilSpringObs spring) {
        int spacing = rules.spacing() == 1 ? 1 : rules.spacing() * 16;
        return ((long) Math.floorDiv(spring.x(), spacing) << 32) | (Math.floorDiv(spring.z(), spacing) & 0xffffffffL);
    }

    boolean add(OilSpringObs spring) {
        if (spring.y() < 42 || spring.y() > 254 || !rules.possible(spring.x()) || !rules.possible(spring.z())) return false;
        if (springs.size() >= LIMIT) {
            addPool(spring.x(), spring.y(), spring.z());
            return false;
        }
        // 同一个生成区块只能贡献一次，不能用一处大型油柱的多股分流凑足样本。
        if (springs.putIfAbsent(key(spring), spring) != null) return false;
        pools.removeIf(p -> nearby(p, spring.x(), spring.z()));
        return true;
    }

    boolean remove(OilSpringObs spring) { return spring != null && springs.remove(key(spring), spring); }
    List<OilSpringObs> samples() { return List.copyOf(springs.values()); }
    OilSpringEvidence prepare() {
        return springs.isEmpty() ? OilSpringEvidence.EMPTY : new OilSpringEvidence(rules, samples());
    }
}
