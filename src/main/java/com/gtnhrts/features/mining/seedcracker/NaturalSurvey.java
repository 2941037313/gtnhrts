package com.gtnhrts.features.mining.seedcracker;

import com.gtnhrts.features.mining.GtnhOreSimulator;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.OilSpringObs;
import com.gtnhrts.features.mining.seedcracker.SmallOreSearch.Grain;
import com.gtnhrts.features.mining.seedcracker.SmallOreSearch.Layer;
import com.gtnhrts.features.mining.seedcracker.StoneEvidence.Deposit;
import com.gtnhrts.features.mining.seedcracker.StoneEvidence.Rock;
import com.gtnhrts.world.BlockPos3;
import gregtech.api.GregTechAPI;
import gregtech.common.WorldgenGTOreSmallPieces;
import gregtech.common.WorldgenStone;
import gregtech.common.ores.OreManager;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 主世界采样。只读客户端已加载的区块，注册表和方块都在游戏线程读取。 */
final class NaturalSurvey {
    static final int MAX_GRAINS = 1024;
    static final int MAX_ROCKS = 96;
    private final Map<Integer, Grain> grains = new LinkedHashMap<>();
    private final Map<Long, Rock> rocks = new LinkedHashMap<>();
    private final OilSpringSurvey oil = new OilSpringSurvey();
    private final List<Layer> layers = new ArrayList<>();
    private final List<Deposit> deposits = new ArrayList<>();
    private boolean initialized;
    private Prepared prepared;

    record Prepared(SmallOreSearch ores, StoneEvidence stone, OilSpringEvidence oil) {}

    void identify(World world) {
        if (initialized || world.provider.dimensionId != 0) return;
        initialized = true;
        oil.identify();
        prepared = null;
        try {
            String name = GtnhOreSimulator.getDimensionName(world);
            // GT 使用注册顺序共用本区块的随机序列。不要按矿种排序或套用固定的整合包默认量。
            for (var gen : GregTechAPI.sWorldgenList) {
                if (gen instanceof WorldgenGTOreSmallPieces o && o.canGenerateIn(name) && o.getMaterial() != null) {
                    if (!"None".equals(o.mBiome)) {
                        layers.clear();
                        deposits.clear();
                        return;
                    }
                    layers.add(new Layer(o.getMaterial().getId(), o.mAmount, o.mMinY, o.mMaxY));
                } else if (gen instanceof WorldgenStone s && s.mDimensionType == 0
                        && (s.mBlock == GregTechAPI.sBlockGranites || s.mBlock == GregTechAPI.sBlockStones)) {
                    deposits.add(new Deposit(material(s.mBlock, s.mBlockMeta), s.mMinY, s.mMaxY,
                            s.mSize, s.mProbability, s.mAmount));
                }
            }
        } catch (LinkageError unavailable) {
            // 兼容未加载 GT 或注册接口不同的客户端。保留原有结构扫描。
            layers.clear();
            deposits.clear();
        }
        prepared = null;
    }

    Prepared prepare() {
        if (prepared == null) {
            prepared = new Prepared(new SmallOreSearch(List.copyOf(layers), List.copyOf(grains.values())),
                    new StoneEvidence(List.copyOf(deposits), List.copyOf(rocks.values())), oil.prepare());
        }
        return prepared;
    }

    int rockCount() { return rocks.size(); }
    boolean supportsOres() { return !layers.isEmpty(); }
    List<OilSpringObs> springs() { return oil.samples(); }
    List<BlockPos3> surfaceOil() { return oil.destinations(); }
    Block oilBlock() { return oil.block(); }

    boolean removeSpring(OilSpringObs spring) {
        if (!oil.remove(spring)) return false;
        prepared = null;
        return true;
    }

    static boolean nearOrigin(int cx, int cz) {
        return cx >= -1 && cx <= 2 && cz >= -1 && cz <= 2;
    }

    private static int material(Block block, int meta) {
        return (block == GregTechAPI.sBlockGranites ? 32768 : 0) + meta;
    }

    private static long chunkKey(int x, int z) {
        return ((long) (x >> 4) << 32) | ((z >> 4) & 0xffffffffL);
    }

    boolean observeOil(World world, Chunk chunk) {
        boolean changed = oil.observe(world, chunk);
        if (changed) prepared = null;
        return changed;
    }

    boolean observe(World world, Chunk chunk, int cx, int cz) {
        // 远离原点且岩石样本已满时，仍然采集地表油池。
        boolean changed = observeOil(world, chunk);
        boolean ores = supportsOres() && nearOrigin(cx, cz) && grains.size() < MAX_GRAINS;
        boolean stone = !deposits.isEmpty() && rocks.size() < MAX_ROCKS
                && !rocks.containsKey(chunkKey(cx << 4, cz << 4));
        if (!ores && !stone) return changed;
        // 只有原点附近的 4×4 个区块需要密查小矿，其他区块稀疏采一处地下岩石即可。
        for (int x = ores ? 0 : 2; x < 16; x += ores ? 1 : 4) {
            for (int z = ores ? 0 : 2; z < 16; z += ores ? 1 : 4) {
                int wx = (cx << 4) + x, wz = (cz << 4) + z;
                boolean searchColumn = ores && inSurvey(wx, wz);
                boolean sampleRock = stone && (x & 3) == 2 && (z & 3) == 2;
                if (!searchColumn && !sampleRock) continue;
                for (int y = searchColumn ? 1 : 4; y < (searchColumn ? 128 : 64); y += searchColumn ? 1 : 4) {
                    Block b = chunk.getBlock(x, y, z);
                    if (b == null || b == Blocks.stone || b == Blocks.air || b == Blocks.gravel || b == Blocks.dirt
                            || b == Blocks.bedrock || b == Blocks.grass || b == Blocks.water) continue;
                    if (b == GregTechAPI.sBlockGranites || b == GregTechAPI.sBlockStones) {
                        if (sampleRock && y < 64 && (y & 3) == 0
                                && addRock(wx, y, wz, material(b, chunk.getBlockMetadata(x, y, z)))) {
                            changed = true;
                            stone = sampleRock = false;
                            if (!ores) return true;
                        }
                    } else if (searchColumn) {
                        try (var info = OreManager.getOreInfo(world, wx, y, wz)) {
                            if (info != null && info.isSmall && info.material != null) {
                                int id = info.material.getId();
                                for (Layer layer : layers) {
                                    if (id == layer.material() && y >= layer.minY() && y < layer.maxY()) {
                                        changed |= addGrain(wx, y, wz, id);
                                        break;
                                    }
                                }
                            }
                        } catch (RuntimeException | LinkageError unavailable) {
                            // 第三方矿石方块的实体尚未同步或接口不兼容时，不能中断其他样本的采集。
                        }
                    }
                }
            }
        }
        return changed;
    }

    private static boolean inSurvey(int x, int z) {
        return x >= -8 && x < 40 && z >= -8 && z < 40;
    }

    boolean addGrain(int x, int y, int z, int id) {
        if (!inSurvey(x, z) || y < 1 || y >= 128 || id < 0 || grains.size() >= MAX_GRAINS) return false;
        int key = ((x + 8) << 13) | ((z + 8) << 7) | y;
        Grain sample = new Grain(x, y, z, id);
        if (sample.equals(grains.put(key, sample))) return false;
        prepared = null;
        return true;
    }

    boolean addRock(int x, int y, int z, int material) {
        if (rocks.size() >= MAX_ROCKS || y < 1 || y >= 64 || Math.abs((long) x) > 30000000
                || Math.abs((long) z) > 30000000 || (material & ~0x8008) != 0) return false;
        if (rocks.putIfAbsent(chunkKey(x, z), new Rock(x, y, z, material)) != null) return false;
        prepared = null;
        return true;
    }

    void copyTo(SeedScanStore.Data data) {
        // 使用数值数组，兼容整合包自带的不支持 record 反序列化的 Gson。
        data.grains = grains.values().stream().map(g -> new int[]{g.x(), g.y(), g.z(), g.material()}).toList();
        data.rocks = rocks.values().stream().map(r -> new int[]{r.x(), r.y(), r.z(), r.material()}).toList();
        data.oilSprings = oil.samples().stream().map(s -> new int[]{s.x(), s.y(), s.z(), s.large() ? 1 : 0}).toList();
        data.surfacePools = oil.pools().stream().map(p -> new int[]{p.x, p.y, p.z}).toList();
    }

    void restore(SeedScanStore.Data data) {
        if (data.dimension != 0) return;
        if (data.grains != null && data.grains.size() <= MAX_GRAINS) {
            for (int[] g : data.grains) if (g != null && g.length == 4) addGrain(g[0], g[1], g[2], g[3]);
        }
        if (data.rocks != null && data.rocks.size() <= MAX_ROCKS) {
            for (int[] r : data.rocks) if (r != null && r.length == 4) addRock(r[0], r[1], r[2], r[3]);
        }
        if (data.oilSprings != null && data.oilSprings.size() <= OilSpringSurvey.LIMIT) {
            for (int[] s : data.oilSprings) {
                if (s != null && s.length == 4 && (s[3] == 0 || s[3] == 1)
                        && oil.add(new OilSpringObs(s[0], s[1], s[2], s[3] == 1))) prepared = null;
            }
        }
        if (data.surfacePools != null && data.surfacePools.size() <= OilSpringSurvey.LIMIT) {
            for (int[] p : data.surfacePools) if (p != null && p.length == 3) oil.addPool(p[0], p[1], p[2]);
        }
    }
}
