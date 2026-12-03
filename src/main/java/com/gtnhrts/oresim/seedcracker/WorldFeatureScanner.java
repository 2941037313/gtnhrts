package com.gtnhrts.oresim.seedcracker;

import com.gtnhrts.oresim.GtnhOreSimulator;
import com.gtnhrts.oresim.GtnhOreSimulator.DimensionVeinPool;
import com.gtnhrts.oresim.math.GtnhOreSimMath;
import com.gtnhrts.oresim.math.GtnhOreSimMath.OregenMode;
import com.gtnhrts.oresim.math.GtnhOreSimMath.VeinDef;
import com.gtnhrts.oresim.seedcracker.SeedObservations.BiomeObs;
import com.gtnhrts.oresim.seedcracker.SeedObservations.DungeonObs;
import com.gtnhrts.oresim.seedcracker.SeedObservations.GtnhVeinObs;
import com.gtnhrts.oresim.seedcracker.SeedObservations.StructureObs;
import com.gtnhrts.oresim.seedcracker.SeedObservations.StructureType;
import gregtech.api.interfaces.IOreMaterial;
import gregtech.common.ores.OreInfo;
import gregtech.common.ores.OreManager;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityMobSpawner;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.Chunk;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Passive, rate-limited client-side world feature scanner for GTNH 1.7.10 SeedCracker.
 *
 * <p>Scans at most 2 loaded chunks per client tick around the player to detect:
 * <ul>
 *   <li>GTNH 2.9.0 Ore Veins at ore-chunk centers (identifying vein type &amp; Y band via {@link OreManager})</li>
 *   <li>1.7.10 Vanilla Desert Pyramids, Jungle Temples, Witch Huts, and Mob Spawner Dungeons</li>
 *   <li>Spread-out 1.7.10 Biome samples for upper-16-bit seed lifting</li>
 * </ul>
 */
public final class WorldFeatureScanner {
    private static final int MAX_CHUNKS_PER_TICK = 2;
    private static final int MAX_BIOME_SAMPLES = 32;

    private final Set<Long> scannedChunks = new HashSet<>();
    private final Set<StructureObs> structures = new LinkedHashSet<>();
    private final Set<GtnhVeinObs> gtnhVeins = new LinkedHashSet<>();
    private final Set<BiomeObs> biomes = new LinkedHashSet<>();
    private final Set<DungeonObs> dungeons = new LinkedHashSet<>();

    private int lastDimId = Integer.MIN_VALUE;
    private int scanCursor = 0;

    public synchronized void clear() {
        scannedChunks.clear();
        structures.clear();
        gtnhVeins.clear();
        biomes.clear();
        dungeons.clear();
        scanCursor = 0;
    }

    public synchronized void addManualStructure(StructureObs obs) {
        if (obs != null && obs.isValidRegionOffset()) {
            structures.add(obs);
        }
    }

    public synchronized boolean removeStructure(StructureObs obs) {
        return obs != null && structures.remove(obs);
    }

    public synchronized boolean removeGtnhVein(GtnhVeinObs obs) {
        return obs != null && gtnhVeins.remove(obs);
    }

    public synchronized boolean removeBiome(BiomeObs obs) {
        return obs != null && biomes.remove(obs);
    }

    public synchronized List<StructureObs> getStructures() {
        return new ArrayList<>(structures);
    }

    public synchronized List<GtnhVeinObs> getGtnhVeins() {
        return new ArrayList<>(gtnhVeins);
    }

    public synchronized List<BiomeObs> getBiomes() {
        return new ArrayList<>(biomes);
    }

    public synchronized List<DungeonObs> getDungeons() {
        return new ArrayList<>(dungeons);
    }

    public synchronized int getScannedChunkCount() {
        return scannedChunks.size();
    }

    public synchronized double getEstimatedBits() {
        return GtnhSeedCrackerMath.estimateConstraintBits(structures.size(), gtnhVeins.size());
    }

    /** Called once per client tick when SeedCracker scanning is active. */
    public void tickScan(Minecraft mc) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) return;
        World world = mc.theWorld;
        int dimId = world.provider != null ? world.provider.dimensionId : 0;
        if (dimId != lastDimId) {
            synchronized (this) {
                scannedChunks.clear();
            }
            lastDimId = dimId;
            scanCursor = 0;
        }

        int pcx = ((int) Math.floor(mc.thePlayer.posX)) >> 4;
        int pcz = ((int) Math.floor(mc.thePlayer.posZ)) >> 4;
        int radius = 5;
        int side = radius * 2 + 1;
        int total = side * side;

        int scannedThisTick = 0;
        for (int tries = 0; tries < total && scannedThisTick < MAX_CHUNKS_PER_TICK; tries++) {
            int idx = (scanCursor++) % total;
            int cx = pcx + (idx % side) - radius;
            int cz = pcz + (idx / side) - radius;
            long key = GtnhOreSimMath.packChunkPos(cx, cz);
            boolean alreadyScanned;
            synchronized (this) {
                alreadyScanned = scannedChunks.contains(key);
            }
            if (alreadyScanned) continue;
            if (!world.getChunkProvider().chunkExists(cx, cz)) continue;

            Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
            if (chunk == null || !chunk.isChunkLoaded) continue;

            synchronized (this) {
                scannedChunks.add(key);
            }
            scannedThisTick++;
            scanSingleChunk(world, dimId, chunk, cx, cz);
        }
    }

    /** Immediately scans loaded chunks within {@code radius} (used by E2E tests or manual Scan button). */
    public int scanLoadedChunksNow(World world, int centerCx, int centerCz, int radius) {
        if (world == null || world.getChunkProvider() == null) return 0;
        int dimId = world.provider != null ? world.provider.dimensionId : 0;
        int count = 0;
        for (int cx = centerCx - radius; cx <= centerCx + radius; cx++) {
            for (int cz = centerCz - radius; cz <= centerCz + radius; cz++) {
                if (!world.getChunkProvider().chunkExists(cx, cz)) continue;
                Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
                if (chunk == null || !chunk.isChunkLoaded) continue;
                synchronized (this) {
                    scannedChunks.add(GtnhOreSimMath.packChunkPos(cx, cz));
                }
                scanSingleChunk(world, dimId, chunk, cx, cz);
                count++;
            }
        }
        return count;
    }

    private void scanSingleChunk(World world, int dimId, Chunk chunk, int cx, int cz) {
        // 1. Sample 1.7.10 biome (Overworld only for vanilla GenLayer lifting)
        if (dimId == 0 && biomes.size() < MAX_BIOME_SAMPLES && ((cx & 1) == 0) && ((cz & 1) == 0)) {
            int bx = cx * 16 + 8;
            int bz = cz * 16 + 8;
            BiomeGenBase bg = world.getBiomeGenForCoords(bx, bz);
            if (bg != null) {
                synchronized (this) {
                    biomes.add(new BiomeObs(bx, bz, bg.biomeID));
                }
            }
        }

        // 2. Detect Mob Spawner dungeons via loaded chunk tile entities (O(tiles), essentially free!)
        try {
            @SuppressWarnings("unchecked")
            Map<?, TileEntity> teMap = chunk.chunkTileEntityMap;
            if (teMap != null && !teMap.isEmpty()) {
                for (TileEntity te : teMap.values()) {
                    if (te instanceof TileEntityMobSpawner) {
                        inspectDungeonFloor(world, te.xCoord, te.yCoord, te.zCoord);
                    }
                }
            }
        } catch (Throwable ignored) {}

        // 3. Detect GTNH Ore Vein if this is an ore chunk center!
        try {
            OregenMode mode = GtnhOreSimulator.getActiveOregenMode();
            if (GtnhOreSimMath.isOreChunk(cx, cz, mode)) {
                detectGtnhVeinInOreChunk(world, dimId, cx, cz);
            }
        } catch (LinkageError ignored) {
            // Optional GregTech5u not present in lightweight dev client
        }

        // 4. Detect 1.7.10 Overworld region structures (Desert Pyramid, Jungle Temple, Witch Hut)
        if (dimId == 0) {
            detectOverworldStructure(world, cx, cz);
        }
    }

    private void inspectDungeonFloor(World world, int sx, int sy, int sz) {
        if (sy < 3 || sy > 240) return;
        int cobble = 0;
        int mossy = 0;
        int fy = sy - 1;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                Block b = world.getBlock(sx + dx, fy, sz + dz);
                if (b == Blocks.cobblestone) cobble++;
                else if (b == Blocks.mossy_cobblestone) mossy++;
            }
        }
        if (mossy >= 6 && (cobble + mossy) >= 18) {
            synchronized (this) {
                dungeons.add(new DungeonObs(sx, sy, sz, cobble, mossy));
            }
        }
    }

    private void detectGtnhVeinInOreChunk(World world, int dimId, int oreseedX, int oreseedZ) {
        String dimName = GtnhOreSimulator.getDimensionName(world);
        DimensionVeinPool pool = GtnhOreSimulator.getDimensionPool(world, dimName);
        if (pool.veins.isEmpty()) return;

        int baseX = oreseedX * 16;
        int baseZ = oreseedZ * 16;
        Map<Integer, Integer> matCounts = new HashMap<>();
        int minY = 256;
        int maxY = -1;

        // Sample interior of the ore chunk (every 2 blocks in X/Z across Y=5..135)
        for (int x = baseX + 2; x < baseX + 16; x += 2) {
            for (int z = baseZ + 2; z < baseZ + 16; z += 2) {
                for (int y = 5; y <= 135; y++) {
                    Block b = world.getBlock(x, y, z);
                    if (b == null || b == Blocks.stone || b == Blocks.air || b == Blocks.dirt
                            || b == Blocks.gravel || b == Blocks.water || b == Blocks.netherrack
                            || b == Blocks.end_stone || b == Blocks.bedrock || b == Blocks.grass) {
                        continue;
                    }
                    try (OreInfo<IOreMaterial> info = OreManager.getOreInfo(world, x, y, z)) {
                        if (info != null && info.material != null && !info.isSmall) {
                            int id = info.material.getId();
                            matCounts.put(id, matCounts.getOrDefault(id, 0) + 1);
                            if (y < minY) minY = y;
                            if (y > maxY) maxY = y;
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }

        if (matCounts.isEmpty()) return;

        // Score every vein in this dimension's pool against the observed large-ore material set
        VeinDef bestVein = null;
        int bestScore = 0;
        int bestMatchedBlocks = 0;
        for (VeinDef v : pool.veins) {
            int pri = matCounts.getOrDefault(v.primaryId, 0);
            int sec = matCounts.getOrDefault(v.secondaryId, 0);
            int bet = matCounts.getOrDefault(v.betweenId, 0);
            int spo = matCounts.getOrDefault(v.sporadicId, 0);
            int distinct = (pri > 0 ? 1 : 0) + (sec > 0 ? 1 : 0) + (bet > 0 ? 1 : 0) + (spo > 0 ? 1 : 0);
            int matched = pri + sec + bet + spo;
            // Must overlap the vein's allowed Y range and have strong multi-ore or high-count signature
            if (matched < 6) continue;
            if (maxY < v.minY - 4 || minY > v.maxY + 8) continue;
            int score = matched + distinct * 12 + (pri > 0 && sec > 0 ? 20 : 0);
            if (score > bestScore) {
                bestScore = score;
                bestVein = v;
                bestMatchedBlocks = matched;
            }
        }

        if (bestVein != null && bestMatchedBlocks >= 8) {
            GtnhVeinObs obs = new GtnhVeinObs(dimId, dimName, oreseedX, oreseedZ,
                    bestVein.internalName, minY, maxY, bestMatchedBlocks);
            synchronized (this) {
                gtnhVeins.add(obs);
            }
        }
    }

    private void detectOverworldStructure(World world, int cx, int cz) {
        int bx = cx * 16;
        int bz = cz * 16;
        BiomeGenBase biome = world.getBiomeGenForCoords(bx + 8, bz + 8);
        if (biome == null) return;
        String bName = biome.biomeName != null ? biome.biomeName.toLowerCase() : "";

        // Desert Pyramid signature: hardened clay (orange meta=1 / blue meta=11) + sandstone + stone pressure plate
        if (bName.contains("desert")) {
            int orangeClay = 0;
            int sandstone = 0;
            boolean hasTrapPlate = false;
            for (int dx = 0; dx < 16; dx += 2) {
                for (int dz = 0; dz < 16; dz += 2) {
                    for (int y = 50; y <= 82; y++) {
                        Block b = world.getBlock(bx + dx, y, bz + dz);
                        if (b == Blocks.stained_hardened_clay) {
                            int meta = world.getBlockMetadata(bx + dx, y, bz + dz);
                            if (meta == 1 || meta == 11) orangeClay++;
                        } else if (b == Blocks.sandstone) {
                            sandstone++;
                        } else if (b == Blocks.stone_pressure_plate) {
                            hasTrapPlate = true;
                        }
                    }
                }
            }
            if (orangeClay >= 6 && sandstone >= 25 && (hasTrapPlate || orangeClay >= 14)) {
                StructureObs obs = new StructureObs(StructureType.DESERT_PYRAMID, cx, cz);
                if (obs.isValidRegionOffset()) {
                    synchronized (this) {
                        structures.add(obs);
                    }
                }
            }
        }

        // Witch Hut signature: Swampland + cauldron + spruce planks + crafting table above Y=62
        if (bName.contains("swamp")) {
            boolean hasCauldron = false;
            boolean hasTable = false;
            int sprucePlanks = 0;
            for (int dx = 0; dx < 16; dx++) {
                for (int dz = 0; dz < 16; dz++) {
                    for (int y = 62; y <= 76; y++) {
                        Block b = world.getBlock(bx + dx, y, bz + dz);
                        if (b == Blocks.cauldron) hasCauldron = true;
                        else if (b == Blocks.crafting_table) hasTable = true;
                        else if (b == Blocks.planks && world.getBlockMetadata(bx + dx, y, bz + dz) == 1) {
                            sprucePlanks++;
                        }
                    }
                }
            }
            if (hasCauldron && hasTable && sprucePlanks >= 12) {
                StructureObs obs = new StructureObs(StructureType.WITCH_HUT, cx, cz);
                if (obs.isValidRegionOffset()) {
                    synchronized (this) {
                        structures.add(obs);
                    }
                }
            }
        }

        // Jungle Temple signature: Jungle + mossy cobblestone + dispenser + tripwire hook / sticky piston
        if (bName.contains("jungle")) {
            int mossy = 0;
            boolean hasDispenser = false;
            boolean hasMechanism = false;
            for (int dx = 0; dx < 16; dx += 2) {
                for (int dz = 0; dz < 16; dz += 2) {
                    for (int y = 55; y <= 95; y++) {
                        Block b = world.getBlock(bx + dx, y, bz + dz);
                        if (b == Blocks.mossy_cobblestone) mossy++;
                        else if (b == Blocks.dispenser) hasDispenser = true;
                        else if (b == Blocks.tripwire_hook || b == Blocks.sticky_piston || b == Blocks.lever) {
                            hasMechanism = true;
                        }
                    }
                }
            }
            if (mossy >= 18 && (hasDispenser || hasMechanism)) {
                StructureObs obs = new StructureObs(StructureType.JUNGLE_TEMPLE, cx, cz);
                if (obs.isValidRegionOffset()) {
                    synchronized (this) {
                        structures.add(obs);
                    }
                }
            }
        }
    }
}
