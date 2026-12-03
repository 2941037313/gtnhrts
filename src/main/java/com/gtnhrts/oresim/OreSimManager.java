package com.gtnhrts.oresim;

import com.gtnhrts.oresim.GtnhOreSimulator.PredictedOilField;
import com.gtnhrts.oresim.math.GtnhOreSimMath;
import com.gtnhrts.oresim.math.GtnhOreSimMath.OregenMode;
import com.gtnhrts.oresim.math.GtnhOreSimMath.PredictedOre;
import com.gtnhrts.oresim.math.GtnhOreSimMath.VeinRoll;
import com.gtnhrts.oresim.miner.BaritoneOreMiner;
import com.gtnhrts.oresim.seedcracker.GtnhSeedCracker;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.World;

import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Central client-side coordinator for GTNH OreSim, SeedCracker, and Baritone Seed-Guided Mining.
 */
public final class OreSimManager {
    public enum SeedSource {
        NONE("None", "gui.gtnhrts.oresim.source.none"),
        SINGLEPLAYER("Singleplayer Auto", "gui.gtnhrts.oresim.source.singleplayer"),
        SAVED("Saved Config", "gui.gtnhrts.oresim.source.saved"),
        MANUAL("Manual", "gui.gtnhrts.oresim.source.manual"),
        CRACKED("SeedCracker", "gui.gtnhrts.oresim.source.cracked");

        public final String label;
        private final String langKey;

        SeedSource(String label, String langKey) {
            this.label = label;
            this.langKey = langKey;
        }

        public String displayLabel() {
            return com.gtnhrts.client.RtsI18n.tr(langKey, label);
        }
    }

    private static final OreSimManager INSTANCE = new OreSimManager();
    /** Must exceed (2 * maxChunkRadius + 1)^2 = (2 * 8 + 1)^2 = 289 to prevent LRU thrash at range >= 129. */
    private static final int MAX_CACHED_CHUNKS = 512;
    private static final int CHUNKS_COMPUTED_PER_TICK = 4;

    private final MinedOreTracker tracker = new MinedOreTracker();
    private final GtnhSeedCracker seedCracker = new GtnhSeedCracker();
    private final BaritoneOreMiner miner = new BaritoneOreMiner(this);

    private final Map<Long, List<PredictedOre>> chunkOreCache = new LinkedHashMap<Long, List<PredictedOre>>(256, 0.75F, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, List<PredictedOre>> eldest) {
            return size() > MAX_CACHED_CHUNKS;
        }
    };
    private final List<VeinRoll> nearbyVeins = new ArrayList<>();
    private final List<PredictedOilField> nearbyOilFields = new ArrayList<>();

    private boolean hasSeed = false;
    private long activeSeed = 0L;
    private SeedSource seedSource = SeedSource.NONE;
    private String currentWorldKey = "";
    private int currentDimId = Integer.MIN_VALUE;
    private int lastCenterCx = Integer.MIN_VALUE;
    private int lastCenterCz = Integer.MIN_VALUE;
    private int beaconRefreshCooldown = 0;

    private OreSimManager() {}

    public static OreSimManager get() {
        return INSTANCE;
    }

    public MinedOreTracker getTracker() {
        return tracker;
    }

    public GtnhSeedCracker getSeedCracker() {
        return seedCracker;
    }

    public BaritoneOreMiner getMiner() {
        return miner;
    }

    public boolean hasSeed() {
        return hasSeed;
    }

    public long getActiveSeed() {
        return activeSeed;
    }

    public SeedSource getSeedSource() {
        return seedSource;
    }

    public synchronized void setWorldSeed(long seed, SeedSource source, boolean persist) {
        this.activeSeed = seed;
        this.hasSeed = true;
        this.seedSource = source != null ? source : SeedSource.MANUAL;
        invalidateSimulationCaches();
        if (persist && !currentWorldKey.isEmpty()) {
            OreSimConfig.saveSeed(currentWorldKey, seed);
        }
    }

    public synchronized void clearSeed() {
        this.hasSeed = false;
        this.activeSeed = 0L;
        this.seedSource = SeedSource.NONE;
        invalidateSimulationCaches();
    }

    public synchronized void invalidateSimulationCaches() {
        chunkOreCache.clear();
        nearbyVeins.clear();
        nearbyOilFields.clear();
        lastCenterCx = Integer.MIN_VALUE;
        lastCenterCz = Integer.MIN_VALUE;
        beaconRefreshCooldown = 0;
    }

    /**
     * Pure client-side local singleplayer seed detection: reads {@code saves/<folder>/level.dat}
     * directly from disk (zero server-world peeks). Returns false on multiplayer servers.
     */
    public boolean tryAutoDetectSingleplayerSeed() {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null || !mc.isSingleplayer() || mc.mcDataDir == null) {
                return false;
            }
            String folderName = null;
            try {
                if (mc.getIntegratedServer() != null) {
                    folderName = mc.getIntegratedServer().getFolderName();
                }
            } catch (Throwable ignored) {}
            if ((folderName == null || folderName.isEmpty())
                    && mc.theWorld != null && mc.theWorld.getWorldInfo() != null) {
                folderName = mc.theWorld.getWorldInfo().getWorldName();
            }
            if (folderName == null || folderName.isEmpty()) {
                return false;
            }
            File levelDat = new File(new File(new File(mc.mcDataDir, "saves"), folderName), "level.dat");
            if (!levelDat.isFile()) {
                return false;
            }
            try (FileInputStream fis = new FileInputStream(levelDat)) {
                NBTTagCompound root = CompressedStreamTools.readCompressed(fis);
                if (root == null || !root.hasKey("Data", 10)) {
                    return false;
                }
                NBTTagCompound data = root.getCompoundTag("Data");
                if (!data.hasKey("RandomSeed", 4)) {
                    return false;
                }
                long seed = data.getLong("RandomSeed");
                setWorldSeed(seed, SeedSource.SINGLEPLAYER, false);
                return true;
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    public synchronized List<PredictedOre> getCachedChunkOres(int chunkX, int chunkZ) {
        List<PredictedOre> list = chunkOreCache.get(GtnhOreSimMath.packChunkPos(chunkX, chunkZ));
        return list != null ? list : Collections.emptyList();
    }

    public synchronized List<VeinRoll> getNearbyVeinsSnapshot() {
        return new ArrayList<>(nearbyVeins);
    }

    public synchronized List<PredictedOilField> getNearbyOilFieldsSnapshot() {
        return new ArrayList<>(nearbyOilFields);
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) {
            if (!currentWorldKey.isEmpty()) {
                miner.stop(false);
                seedCracker.cancel();
                currentWorldKey = "";
                currentDimId = Integer.MIN_VALUE;
                hasSeed = false;
                seedSource = SeedSource.NONE;
                invalidateSimulationCaches();
            }
            return;
        }

        World world = mc.theWorld;
        int dimId = world.provider != null ? world.provider.dimensionId : 0;
        String worldKey = resolveWorldKey(mc);

        // Detect world/server switch
        if (!worldKey.equals(currentWorldKey)) {
            currentWorldKey = worldKey;
            currentDimId = dimId;
            tracker.clearAll();
            seedCracker.reset();
            invalidateSimulationCaches();

            if (!tryAutoDetectSingleplayerSeed()) {
                Long saved = OreSimConfig.getSavedSeed(worldKey);
                if (saved != null) {
                    setWorldSeed(saved, SeedSource.SAVED, false);
                } else {
                    clearSeed();
                }
            }
        } else if (dimId != currentDimId) {
            currentDimId = dimId;
            invalidateSimulationCaches();
        } else if (!hasSeed && mc.isSingleplayer()) {
            tryAutoDetectSingleplayerSeed();
        }

        // 1. Passive SeedCracker feature scan (rate-limited to 2 chunks/tick)
        if (OreSimConfig.autoScanSeedFeatures) {
            seedCracker.getScanner().tickScan(mc);
        }

        // 2. Incrementally populate OreSim chunk cache around player when ESP or Miner needs it
        if (hasSeed && (OreSimConfig.espEnabled || miner.isActive())) {
            updateLocalSimulationCache(mc, world, dimId);
        }

        // 3. Advance Baritone seed-guided miner if active
        if (miner.isActive()) {
            miner.tick(mc);
        }
    }

    private void updateLocalSimulationCache(Minecraft mc, World world, int dimId) {
        int pcx = ((int) Math.floor(mc.thePlayer.posX)) >> 4;
        int pcz = ((int) Math.floor(mc.thePlayer.posZ)) >> 4;
        String dimName = GtnhOreSimulator.getDimensionName(world);

        // Compute up to CHUNKS_COMPUTED_PER_TICK uncached chunks inside ESP range
        int chunkRadius = Math.max(2, Math.min(8, (OreSimConfig.espRangeBlocks + 15) >> 4));
        int computed = 0;
        for (int r = 0; r <= chunkRadius && computed < CHUNKS_COMPUTED_PER_TICK; r++) {
            for (int dx = -r; dx <= r && computed < CHUNKS_COMPUTED_PER_TICK; dx++) {
                for (int dz = -r; dz <= r && computed < CHUNKS_COMPUTED_PER_TICK; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    int cx = pcx + dx;
                    int cz = pcz + dz;
                    long key = GtnhOreSimMath.packChunkPos(cx, cz);
                    boolean exists;
                    synchronized (this) {
                        exists = chunkOreCache.containsKey(key);
                    }
                    if (!exists) {
                        List<PredictedOre> ores = GtnhOreSimulator.simulateChunk(
                                activeSeed, dimId, dimName, cx, cz, world, tracker);
                        synchronized (this) {
                            chunkOreCache.put(key, ores);
                        }
                        computed++;
                    }
                }
            }
        }

        // Refresh nearby vein centers & oil fields whenever player changes chunk (or every 60 ticks)
        if (beaconRefreshCooldown > 0) beaconRefreshCooldown--;
        if (pcx != lastCenterCx || pcz != lastCenterCz || beaconRefreshCooldown == 0) {
            lastCenterCx = pcx;
            lastCenterCz = pcz;
            beaconRefreshCooldown = 60;

            List<VeinRoll> veins = new ArrayList<>();
            OregenMode mode = GtnhOreSimulator.getActiveOregenMode();
            int vRad = Math.max(6, chunkRadius + 3);
            for (int cx = pcx - vRad; cx <= pcx + vRad; cx++) {
                for (int cz = pcz - vRad; cz <= pcz + vRad; cz++) {
                    if (!GtnhOreSimMath.isOreChunk(cx, cz, mode)) continue;
                    VeinRoll roll = GtnhOreSimulator.predictVeinAtOreChunk(activeSeed, dimId, dimName, cx, cz, world);
                    if (roll != null) {
                        veins.add(roll);
                    }
                }
            }

            List<PredictedOilField> oils = OreSimConfig.showFluidFields
                    ? GtnhOreSimulator.findNearestOilFields(activeSeed, dimId,
                            mc.thePlayer.posX, mc.thePlayer.posZ, 2, "", 16)
                    : Collections.emptyList();

            synchronized (this) {
                nearbyVeins.clear();
                nearbyVeins.addAll(veins);
                nearbyOilFields.clear();
                nearbyOilFields.addAll(oils);
            }
        }
    }

    private static String resolveWorldKey(Minecraft mc) {
        if (mc.isSingleplayer()) {
            try {
                if (mc.getIntegratedServer() != null && mc.getIntegratedServer().getFolderName() != null) {
                    return "sp:" + mc.getIntegratedServer().getFolderName();
                }
                if (mc.theWorld != null && mc.theWorld.getWorldInfo() != null
                        && mc.theWorld.getWorldInfo().getWorldName() != null) {
                    return "sp:" + mc.theWorld.getWorldInfo().getWorldName();
                }
            } catch (Throwable ignored) {}
            return "sp:default";
        }
        ServerData sd = mc.func_147104_D();
        if (sd != null && sd.serverIP != null && !sd.serverIP.isEmpty()) {
            return "mp:" + sd.serverIP.toLowerCase();
        }
        return "mp:unknown";
    }
}
