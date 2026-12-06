package com.gtnhrts.world;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.recipe.ItemKey;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraftforge.common.util.Constants;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Persistent per-world / per-server pure-client disk cache for read storage containers &amp; AE2 terminals.
 *
 * <p>Stored under {@code config/gtnhrts/storage_cache/<worldKey>_d<dim>.dat}. Every chest, drawer, barrel,
 * or AE2 terminal read by the player or by automation is persisted atomically so starting new tasks or
 * relogging never forces re-opening already-read containers.</p>
 */
public final class StorageCacheStore {
    private StorageCacheStore() {}

    public static String resolveCurrentWorldKey(Minecraft mc) {
        if (mc == null) return "unknown";
        if (mc.isIntegratedServerRunning() && mc.getIntegratedServer() != null) {
            String folder = mc.getIntegratedServer().getFolderName();
            if (folder != null && !folder.isEmpty()) {
                return "sp_" + sanitize(folder);
            }
        }
        ServerData sd = mc.func_147104_D();
        if (sd != null && sd.serverIP != null && !sd.serverIP.isEmpty()) {
            return "mp_" + sanitize(sd.serverIP);
        }
        if (mc.theWorld != null && mc.theWorld.getWorldInfo() != null) {
            String wn = mc.theWorld.getWorldInfo().getWorldName();
            if (wn != null && !wn.isEmpty()) {
                return "local_" + sanitize(wn);
            }
        }
        return "local_default";
    }

    private static String sanitize(String raw) {
        return sanitizeWorldKeyComponent(raw);
    }

    /**
     * Sanitizes a save folder or server address into a safe filename stem while appending a deterministic
     * 8-hex-digit FNV-1a hash whenever non-ASCII characters (e.g. Chinese save names {@code "测试开始"} vs
     * {@code "新的世界"}) were replaced by underscores, preventing cross-world cache collisions.
     */
    public static String sanitizeWorldKeyComponent(String raw) {
        if (raw == null || raw.isEmpty()) return "default";
        StringBuilder sb = new StringBuilder(raw.length());
        boolean hadReplacedChar = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.') {
                sb.append(c);
            } else {
                sb.append('_');
                hadReplacedChar = true;
            }
        }
        if (!hadReplacedChar) {
            String res = sb.toString();
            return res.length() > 64 ? res.substring(0, 64) : res;
        }
        int hash = 0x811c9dc5;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            hash ^= (c & 0xFF);
            hash *= 0x01000193;
            hash ^= ((c >>> 8) & 0xFF);
            hash *= 0x01000193;
        }
        String suffix = String.format("_%08x", hash);
        int maxStem = Math.max(1, 64 - suffix.length());
        String stem = sb.length() > maxStem ? sb.substring(0, maxStem) : sb.toString();
        return stem + suffix;
    }

    public static File cacheFile(String worldKey, int dimension) {
        Minecraft mc = Minecraft.getMinecraft();
        File baseDir = mc != null ? new File(mc.mcDataDir, "config/gtnhrts/storage_cache")
                : new File("config/gtnhrts/storage_cache");
        if (!baseDir.exists()) {
            baseDir.mkdirs();
        }
        return new File(baseDir, sanitize(worldKey) + "_d" + dimension + ".dat");
    }

    public static void save(String worldKey, int dimension,
                            Map<BlockPos3, Map<ItemKey, Integer>> contents,
                            Map<BlockPos3, Integer> freeSlots) {
        save(worldKey, dimension, contents, freeSlots, null);
    }

    public static void save(String worldKey, int dimension,
                            Map<BlockPos3, Map<ItemKey, Integer>> contents,
                            Map<BlockPos3, Integer> freeSlots,
                            Map<BlockPos3, Long> lastUpdatedMs) {
        if (worldKey == null || worldKey.isEmpty() || worldKey.contains("gtnhrts-e2e-")) return;
        File file = cacheFile(worldKey, dimension);
        saveToFile(file, contents, freeSlots, lastUpdatedMs);
    }

    /** Atomic NBT serialization to a specific file (package-visible / testable outside Minecraft). */
    public static void saveToFile(File file,
                                  Map<BlockPos3, Map<ItemKey, Integer>> contents,
                                  Map<BlockPos3, Integer> freeSlots) {
        saveToFile(file, contents, freeSlots, null);
    }

    /** Atomic NBT serialization to a specific file with per-container timestamps and OreDict tags. */
    public static void saveToFile(File file,
                                  Map<BlockPos3, Map<ItemKey, Integer>> contents,
                                  Map<BlockPos3, Integer> freeSlots,
                                  Map<BlockPos3, Long> lastUpdatedMs) {
        if (file == null) return;
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        long nowMs = System.currentTimeMillis();
        NBTTagCompound root = new NBTTagCompound();
        root.setInteger("v", 3);
        root.setLong("savedAt", nowMs);
        NBTTagList chests = new NBTTagList();
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> e : contents.entrySet()) {
            BlockPos3 pos = e.getKey();
            if (pos == null) continue;
            NBTTagCompound cTag = new NBTTagCompound();
            cTag.setInteger("x", pos.x);
            cTag.setInteger("y", pos.y);
            cTag.setInteger("z", pos.z);
            cTag.setInteger("f", freeSlots != null ? freeSlots.getOrDefault(pos, -1) : -1);
            Long ts = lastUpdatedMs != null ? lastUpdatedMs.get(pos) : null;
            cTag.setLong("t", (ts != null && ts > 0L) ? ts : nowMs);
            NBTTagList items = new NBTTagList();
            Map<ItemKey, Integer> map = e.getValue();
            if (map != null) {
                for (Map.Entry<ItemKey, Integer> ie : map.entrySet()) {
                    if (ie.getKey() == null || ie.getValue() == null || ie.getValue() <= 0) continue;
                    NBTTagCompound iTag = new NBTTagCompound();
                    iTag.setString("id", ie.getKey().registryId);
                    iTag.setInteger("m", ie.getKey().meta);
                    iTag.setString("d", ie.getKey().displayName != null ? ie.getKey().displayName : "");
                    iTag.setInteger("c", ie.getValue());
                    if (!ie.getKey().oreTags.isEmpty()) {
                        NBTTagList oreList = new NBTTagList();
                        for (String ore : ie.getKey().oreTags) {
                            if (ore != null && !ore.isEmpty()) {
                                oreList.appendTag(new net.minecraft.nbt.NBTTagString(ore));
                            }
                        }
                        if (oreList.tagCount() > 0) {
                            iTag.setTag("o", oreList);
                        }
                    }
                    items.appendTag(iTag);
                }
            }
            cTag.setTag("i", items);
            chests.appendTag(cTag);
        }
        root.setTag("chests", chests);

        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            CompressedStreamTools.writeCompressed(root, fos);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.debug("[StorageCacheStore] Failed writing temp cache {}: {}", tmp.getName(), t.toString());
            return;
        }
        try {
            Files.move(tmp.toPath(), file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (Throwable atomicUnsupported) {
            try {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (Throwable t) {
                GtnhRtsMod.LOG.debug("[StorageCacheStore] Failed committing cache {}: {}", file.getName(), t.toString());
            }
        }
    }

    public static int load(String worldKey, int dimension,
                           Map<BlockPos3, Map<ItemKey, Integer>> contentsOut,
                           Map<BlockPos3, Integer> freeSlotsOut) {
        return load(worldKey, dimension, contentsOut, freeSlotsOut, null);
    }

    public static int load(String worldKey, int dimension,
                           Map<BlockPos3, Map<ItemKey, Integer>> contentsOut,
                           Map<BlockPos3, Integer> freeSlotsOut,
                           Map<BlockPos3, Long> lastUpdatedMsOut) {
        if (worldKey == null || worldKey.isEmpty() || worldKey.contains("gtnhrts-e2e-")) return 0;
        File file = cacheFile(worldKey, dimension);
        int loaded = loadFromFile(file, contentsOut, freeSlotsOut, lastUpdatedMsOut);
        if (loaded > 0) {
            GtnhRtsMod.LOG.info("[StorageCacheStore] Loaded {} cached storage container(s) for {} (dim {})",
                    loaded, worldKey, dimension);
        }
        return loaded;
    }

    /** Deserializes cached storage containers from a specific file (testable outside Minecraft). */
    public static int loadFromFile(File file,
                                   Map<BlockPos3, Map<ItemKey, Integer>> contentsOut,
                                   Map<BlockPos3, Integer> freeSlotsOut) {
        return loadFromFile(file, contentsOut, freeSlotsOut, null);
    }

    /** Deserializes cached storage containers, hydrating OreDictionary tags in-world and populating timestamps. */
    public static int loadFromFile(File file,
                                   Map<BlockPos3, Map<ItemKey, Integer>> contentsOut,
                                   Map<BlockPos3, Integer> freeSlotsOut,
                                   Map<BlockPos3, Long> lastUpdatedMsOut) {
        if (file == null || !file.isFile()) return 0;
        try (FileInputStream fis = new FileInputStream(file)) {
            NBTTagCompound root = CompressedStreamTools.readCompressed(fis);
            if (root == null) return 0;
            long savedAt = root.getLong("savedAt");
            if (savedAt <= 0L) savedAt = System.currentTimeMillis();
            NBTTagList chests = root.getTagList("chests", Constants.NBT.TAG_COMPOUND);
            int loaded = 0;
            for (int i = 0; i < chests.tagCount(); i++) {
                NBTTagCompound cTag = chests.getCompoundTagAt(i);
                BlockPos3 pos = new BlockPos3(cTag.getInteger("x"), cTag.getInteger("y"), cTag.getInteger("z"));
                int free = cTag.getInteger("f");
                long chestTs = cTag.hasKey("t") ? cTag.getLong("t") : savedAt;
                if (chestTs <= 0L) chestTs = savedAt;
                NBTTagList items = cTag.getTagList("i", Constants.NBT.TAG_COMPOUND);
                Map<ItemKey, Integer> map = new HashMap<>();
                for (int j = 0; j < items.tagCount(); j++) {
                    NBTTagCompound iTag = items.getCompoundTagAt(j);
                    String id = iTag.getString("id");
                    int meta = iTag.getInteger("m");
                    String disp = iTag.getString("d");
                    int count = iTag.getInteger("c");
                    if (id != null && !id.isEmpty() && count > 0) {
                        java.util.Set<String> persistedOres = java.util.Collections.emptySet();
                        if (iTag.hasKey("o", Constants.NBT.TAG_LIST)) {
                            NBTTagList oreList = iTag.getTagList("o", Constants.NBT.TAG_STRING);
                            if (oreList.tagCount() > 0) {
                                persistedOres = new java.util.LinkedHashSet<>();
                                for (int oi = 0; oi < oreList.tagCount(); oi++) {
                                    String ore = oreList.getStringTagAt(oi);
                                    if (ore != null && !ore.isEmpty()) persistedOres.add(ore);
                                }
                            }
                        }
                        ItemKey k = hydrateItemKeyWithFallback(id, meta, disp, persistedOres);
                        map.merge(k, count, (a, b) -> (int) Math.min(1_000_000_000L, (long) a + b));
                    }
                }
                contentsOut.put(pos, new LinkedHashMap<>(map));
                if (free >= 0 && freeSlotsOut != null) {
                    freeSlotsOut.put(pos, free);
                }
                if (lastUpdatedMsOut != null) {
                    lastUpdatedMsOut.put(pos, chestTs);
                }
                loaded++;
            }
            return loaded;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.debug("[StorageCacheStore] Failed loading cache {}: {}", file.getName(), t.toString());
            return 0;
        }
    }

    /**
     * Safely hydrates {@code oreTags} (and localized display name if blank) when running inside a live
     * Minecraft client, while falling back cleanly to {@code persistedOreTags} in headless JUnit tests.
     */
    public static ItemKey hydrateItemKeyWithFallback(String id, int meta, String disp,
                                                     java.util.Set<String> persistedOreTags) {
        if (id == null || id.isEmpty()) return null;
        if (id.startsWith(ItemKey.FLUID_PREFIX)) {
            return ItemKey.fluid(id.substring(ItemKey.FLUID_PREFIX.length()), disp);
        }
        if (id.startsWith(ItemKey.SMELTERY_FLUID_PREFIX)) {
            return ItemKey.smelteryFluid(id.substring(ItemKey.SMELTERY_FLUID_PREFIX.length()), disp);
        }
        java.util.Set<String> mergedOres = (persistedOreTags != null && !persistedOreTags.isEmpty())
                ? new java.util.LinkedHashSet<>(persistedOreTags)
                : null;
        String resolvedDisp = disp;
        if (!id.contains("#fluid=")) {
            try {
                net.minecraft.item.ItemStack st = com.gtnhrts.recipe.ItemKeyAdapter.toStack(ItemKey.of(id, meta, disp));
                if (st != null && st.getItem() != null) {
                    ItemKey live = com.gtnhrts.recipe.ItemKeyAdapter.fromStack(st);
                    if (live != null) {
                        if (!live.oreTags.isEmpty()) {
                            if (mergedOres == null) mergedOres = new java.util.LinkedHashSet<>();
                            mergedOres.addAll(live.oreTags);
                        }
                        if ((resolvedDisp == null || resolvedDisp.isEmpty()) && live.displayName != null) {
                            resolvedDisp = live.displayName;
                        }
                    }
                }
            } catch (Throwable ignored) {
                // Headless test environment without initialized FML GameData / OreDictionary
            }
        }
        return new ItemKey(id, meta, resolvedDisp,
                mergedOres != null ? mergedOres : java.util.Collections.emptySet());
    }
}
