package com.gtnhrts.world;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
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
 * 按玩家、存档/服务器及维度分开的库存记录。随身背包从登录后的物品栏重新读取。
 *
 * <p>保存在 {@code config/gtnhrts/storage_cache/<player>/<worldKey>_d<dim>.dat}。无论是玩家手动打开还是自动化读取过的
 * 每个箱子、抽屉或木桶都会连同观测来源、时间和大箱配对信息一起保存。</p>
 */
public final class StorageCacheStore {
    private StorageCacheStore() {}

    /** 入口只记录本次存档内的分组号。不能靠物品数量相同来认定两个终端属于同一张网。 */
    static final class Networks {
        final Map<BlockPos3, Object> grids;
        final Map<BlockPos3, Map<ItemKey, Long>> fluids;
        String wireless = "";
        private Entry pending;
        boolean waitingForTerminal() { return pending != null; }
        private Object pendingGrid;
        private Map<ItemKey, Long> pendingFluids;

        Networks(Map<BlockPos3, Object> grids, Map<BlockPos3, Map<ItemKey, Long>> fluids) {
            this.grids = grids;
            this.fluids = fluids;
        }

        boolean attach(String tag, Map<BlockPos3, Map<ItemKey, Integer>> contents, Map<BlockPos3, Integer> slots,
                       Map<BlockPos3, Long> times, Map<BlockPos3, StorageObservation> observations) {
            boolean matched = pending != null && !tag.isEmpty() && tag.equals(wireless);
            if (matched) {
                var pos = WorldStation.AE2_WIRELESS_POS;
                contents.put(pos, pending.counts);
                slots.put(pos, pending.free);
                times.put(pos, pending.timestamp);
                observations.put(pos, pending.state);
                if (pendingGrid != null) grids.put(pos, pendingGrid);
                fluids.put(pos, pendingFluids);
            }
            pending = null;
            pendingGrid = null;
            pendingFluids = null;
            wireless = tag;
            return matched;
        }
    }

    /** 只在本地合并同网的上次读数，第一次重新观测后由实时网络取代。 */
    static final class RememberedGrid {}

    static File playerFile(String worldKey, int dimension, java.util.UUID player) {
        File file = cacheFile(worldKey, dimension);
        return new File(new File(file.getParentFile(), player.toString()), file.getName());
    }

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
     * 将存档目录名或服务器地址清洗为安全的文件名主干；每当存在非 ASCII 字符（例如中文存档名 {@code "测试开始"}
     * 与 {@code "新的世界"}）被替换为下划线时，额外追加确定性的 8 位十六进制 FNV-1a 哈希后缀，防止跨存档缓存撞车。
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
        save(worldKey, dimension, contents, freeSlots, lastUpdatedMs, null);
    }

    static boolean save(String worldKey, int dimension,
                        Map<BlockPos3, Map<ItemKey, Integer>> contents,
                        Map<BlockPos3, Integer> freeSlots,
                        Map<BlockPos3, Long> lastUpdatedMs,
                        Map<BlockPos3, StorageObservation> observations) {
        if (worldKey == null || worldKey.isEmpty() || worldKey.contains("gtnhrts-e2e-")) return true;
        return saveToFile(cacheFile(worldKey, dimension), contents, freeSlots, lastUpdatedMs, observations);
    }

    /** 向指定文件执行原子化 NBT 序列化写入（包级可见，支持在 Minecraft 之外进行单元测试）。 */
    public static void saveToFile(File file,
                                  Map<BlockPos3, Map<ItemKey, Integer>> contents,
                                  Map<BlockPos3, Integer> freeSlots) {
        saveToFile(file, contents, freeSlots, null);
    }

    /** 向指定文件执行带逐容器时间戳与 OreDict 标签的原子化 NBT 序列化写入。 */
    public static void saveToFile(File file,
                                  Map<BlockPos3, Map<ItemKey, Integer>> contents,
                                  Map<BlockPos3, Integer> freeSlots,
                                  Map<BlockPos3, Long> lastUpdatedMs) {
        saveToFile(file, contents, freeSlots, lastUpdatedMs, null);
    }

    static boolean saveToFile(File file,
                              Map<BlockPos3, Map<ItemKey, Integer>> contents,
                              Map<BlockPos3, Integer> freeSlots,
                              Map<BlockPos3, Long> lastUpdatedMs,
                              Map<BlockPos3, StorageObservation> observations) {
        return saveToFile(file, contents, freeSlots, lastUpdatedMs, observations, null);
    }

    static boolean saveToFile(File file, Map<BlockPos3, Map<ItemKey, Integer>> contents,
                              Map<BlockPos3, Integer> freeSlots, Map<BlockPos3, Long> lastUpdatedMs,
                              Map<BlockPos3, StorageObservation> observations, Networks networks) {
        return saveToFile(file, contents, freeSlots, lastUpdatedMs, observations, networks, null);
    }

    static boolean saveToFile(File file, Map<BlockPos3, Map<ItemKey, Integer>> contents,
                              Map<BlockPos3, Integer> freeSlots, Map<BlockPos3, Long> lastUpdatedMs,
                              Map<BlockPos3, StorageObservation> observations, Networks networks, MaterialLocations locations) {
        if (file == null) return false;
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        long nowMs = System.currentTimeMillis();
        NBTTagCompound root = new NBTTagCompound();
        root.setInteger("v", 6);
        if (locations != null) locations.save(root);
        var groupIds = new java.util.IdentityHashMap<Object, Integer>();
        root.setLong("savedAt", nowMs);
        NBTTagList chests = new NBTTagList();
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> e : contents.entrySet()) {
            BlockPos3 pos = e.getKey();
            if (pos == null || WorldStation.isVirtualBackpackPos(pos)) continue;
            int free = freeSlots != null ? freeSlots.getOrDefault(pos, -1) : -1;
            boolean wireless = WorldStation.AE2_WIRELESS_POS.equals(pos);
            if (wireless && (free != 9999 || networks == null || networks.wireless.isEmpty())) continue;
            NBTTagCompound cTag = new NBTTagCompound();
            Map<ItemKey, Long> nativeFluids = Map.of();
            if (free == 9999) {
                if (networks == null) continue;
                if (wireless) cTag.setString("linkTag", networks.wireless);
                Object grid = networks.grids.get(pos);
                if (grid != null) cTag.setInteger("net", groupIds.computeIfAbsent(grid, g -> groupIds.size() + 1));
                nativeFluids = networks.fluids.getOrDefault(pos, Map.of());
            }
            cTag.setInteger("x", pos.x);
            cTag.setInteger("y", pos.y);
            cTag.setInteger("z", pos.z);
            cTag.setInteger("f", free);
            Long ts = lastUpdatedMs != null ? lastUpdatedMs.get(pos) : null;
            // 未知时间必须保持未知，不能拿重新保存文件的时间冒充最后一次开箱。
            cTag.setLong("t", ts != null && ts > 0 && ts <= nowMs ? ts : 0L);
            StorageObservation state = observations == null ? null : observations.get(pos);
            if (state != null) {
                cTag.setString("source", state.source().name());
                cTag.setString("tile", state.tile());
                if (!state.complete()) cTag.setBoolean("partial", true);
                if (state.tankAmount() != null) cTag.setInteger("litres", state.tankAmount().amount());
                if (state.partner() != null) {
                    cTag.setInteger("dx", state.partner().x - pos.x);
                    cTag.setInteger("dz", state.partner().z - pos.z);
                }
            }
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
                    Long fluid = nativeFluids.get(ie.getKey());
                    if (fluid != null && fluid > 0) iTag.setLong("fluid", fluid);
                    if (ie.getKey().remainingCraftUses >= 0) iTag.setInteger("uses", ie.getKey().remainingCraftUses);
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
            return false;
        }
        try {
            Files.move(tmp.toPath(), file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (Throwable atomicUnsupported) {
            try {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (Throwable t) {
                GtnhRtsMod.LOG.debug("[StorageCacheStore] Failed committing cache {}: {}", file.getName(), t.toString());
                return false;
            }
        }
        return true;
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
        return load(worldKey, dimension, contentsOut, freeSlotsOut, lastUpdatedMsOut, null);
    }

    static int load(String worldKey, int dimension,
                    Map<BlockPos3, Map<ItemKey, Integer>> contentsOut,
                    Map<BlockPos3, Integer> freeSlotsOut,
                    Map<BlockPos3, Long> lastUpdatedMsOut,
                    Map<BlockPos3, StorageObservation> observationsOut) {
        if (worldKey == null || worldKey.isEmpty() || worldKey.contains("gtnhrts-e2e-")) return 0;
        File file = cacheFile(worldKey, dimension);
        int loaded = loadFromFile(file, contentsOut, freeSlotsOut, lastUpdatedMsOut, observationsOut);
        if (loaded > 0) {
            GtnhRtsMod.LOG.info("[StorageCacheStore] Loaded {} cached storage container(s) for {} (dim {})",
                    loaded, worldKey, dimension);
        }
        return loaded;
    }

    /** 从指定文件反序列化已缓存的存储容器内容（支持在 Minecraft 之外进行单元测试）。 */
    public static int loadFromFile(File file,
                                   Map<BlockPos3, Map<ItemKey, Integer>> contentsOut,
                                   Map<BlockPos3, Integer> freeSlotsOut) {
        return loadFromFile(file, contentsOut, freeSlotsOut, null);
    }

    /** 反序列化已缓存的存储容器内容，在游戏世界中自动回填实时 OreDict 标签并恢复时间戳。 */
    public static int loadFromFile(File file,
                                   Map<BlockPos3, Map<ItemKey, Integer>> contentsOut,
                                   Map<BlockPos3, Integer> freeSlotsOut,
                                   Map<BlockPos3, Long> lastUpdatedMsOut) {
        return loadFromFile(file, contentsOut, freeSlotsOut, lastUpdatedMsOut, null);
    }

    static int loadFromFile(File file,
                            Map<BlockPos3, Map<ItemKey, Integer>> contentsOut,
                            Map<BlockPos3, Integer> freeSlotsOut,
                            Map<BlockPos3, Long> lastUpdatedMsOut,
                            Map<BlockPos3, StorageObservation> observationsOut) {
        return loadFromFile(file, contentsOut, freeSlotsOut, lastUpdatedMsOut, observationsOut, null);
    }

    static int loadFromFile(File file, Map<BlockPos3, Map<ItemKey, Integer>> contentsOut,
                            Map<BlockPos3, Integer> freeSlotsOut, Map<BlockPos3, Long> lastUpdatedMsOut,
                            Map<BlockPos3, StorageObservation> observationsOut, Networks networks) {
        return loadFromFile(file, contentsOut, freeSlotsOut, lastUpdatedMsOut, observationsOut, networks, null);
    }

    static int loadFromFile(File file, Map<BlockPos3, Map<ItemKey, Integer>> contentsOut,
                            Map<BlockPos3, Integer> freeSlotsOut, Map<BlockPos3, Long> lastUpdatedMsOut,
                            Map<BlockPos3, StorageObservation> observationsOut, Networks networks, MaterialLocations locations) {
        if (file == null || !file.isFile()) return 0;
        try (FileInputStream fis = new FileInputStream(file)) {
            NBTTagCompound root = CompressedStreamTools.readCompressed(fis);
            if (root == null) return 0;
            long nowMs = System.currentTimeMillis();
            Map<Integer, RememberedGrid> groups = new HashMap<>();
            NBTTagList chests = root.getTagList("chests", Constants.NBT.TAG_COMPOUND);
            // 旧版开大箱会把相邻陷阱箱也存成空占位。只让疑似复制的空记录重新参与索引。
            Map<BlockPos3, Integer> legacySlots = new HashMap<>();
            if (root.getInteger("v") < 4) {
                for (int i = 0; i < chests.tagCount(); i++) {
                    NBTTagCompound tag = chests.getCompoundTagAt(i);
                    BlockPos3 pos = new BlockPos3(tag.getInteger("x"), tag.getInteger("y"), tag.getInteger("z"));
                    legacySlots.put(pos, tag.getInteger("f"));
                }
            }
            // 先完整读取和校验，避免文件损坏时只更新某一半或只留下部分索引。
            Map<BlockPos3, Entry> pending = new LinkedHashMap<>();
            for (int i = 0; i < chests.tagCount(); i++) {
                NBTTagCompound cTag = chests.getCompoundTagAt(i);
                if (!cTag.hasKey("x") || !cTag.hasKey("y") || !cTag.hasKey("z")
                        || !cTag.hasKey("i", Constants.NBT.TAG_LIST)) continue;
                BlockPos3 pos = new BlockPos3(cTag.getInteger("x"), cTag.getInteger("y"), cTag.getInteger("z"));
                int free = cTag.hasKey("f") ? cTag.getInteger("f") : -1;
                if (WorldStation.isVirtualBackpackPos(pos)) continue;
                boolean wireless = WorldStation.AE2_WIRELESS_POS.equals(pos);
                if (free == 9999 && (networks == null || root.getInteger("v") < 6)) continue;
                if (wireless && (free != 9999 || cTag.getString("linkTag").isEmpty())) continue;
                Map<ItemKey, Long> nativeFluids = free == 9999 ? new HashMap<>() : null;
                long chestTs = cTag.getLong("t");
                if (chestTs < 0 || chestTs > nowMs) chestTs = 0;
                StorageObservation.Source source = StorageObservation.Source.LEGACY;
                if (cTag.hasKey("source")) {
                    try {
                        source = StorageObservation.Source.valueOf(cTag.getString("source"));
                    } catch (IllegalArgumentException unknownSource) {
                        continue;
                    }
                }
                BlockPos3 partner = null;
                if (cTag.hasKey("dx") || cTag.hasKey("dz")) {
                    int dx = cTag.getInteger("dx"), dz = cTag.getInteger("dz");
                    if (Math.abs((long) dx) + Math.abs((long) dz) != 1) continue;
                    partner = pos.offset(dx, 0, dz);
                }
                StorageObservation state = new StorageObservation(source, cTag.getString("tile"), partner, true);
                if (StationRegistry.StorageTilePolicy.isMeDrive(state.tile())) continue;
                NBTTagList items = cTag.getTagList("i", Constants.NBT.TAG_COMPOUND);
                if (items.tagCount() == 0 && needsChestRescan(pos, free, legacySlots)) continue;
                Map<ItemKey, Integer> map = new LinkedHashMap<>();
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
                        if (iTag.hasKey("uses", Constants.NBT.TAG_INT)) k = k.withCraftUses(iTag.getInteger("uses"));
                        ItemKey.mergeStock(map, k, count);
                        if (nativeFluids != null && k != null && k.isFluid() && iTag.getLong("fluid") > 0)
                            nativeFluids.put(k, iTag.getLong("fluid"));
                    }
                }
                if (items.tagCount() != 0 && map.isEmpty()) continue;
                int litres = cTag.getInteger("litres");
                ItemKey tank = litres > 0 && map.size() == 1 ? map.keySet().iterator().next() : null;
                var exact = tank != null && tank.isFluid() ? new StorageObservation.TankAmount(tank, litres) : null;
                state = new StorageObservation(source, state.tile(), partner, true, !cTag.getBoolean("partial"), exact);
                Entry entry = new Entry(map, free, chestTs, state);
                if (free == 9999) {
                    int id = cTag.getInteger("net");
                    var group = id <= 0 ? null : groups.computeIfAbsent(id, ignored -> new RememberedGrid());
                    if (wireless) {
                        // 登录时玩家槽位可能晚于世界数据到达，只有同一个无线终端出现才挂接。
                        networks.wireless = cTag.getString("linkTag");
                        networks.pending = entry;
                        networks.pendingGrid = group;
                        networks.pendingFluids = nativeFluids;
                        continue;
                    }
                    if (group != null) networks.grids.put(pos, group);
                    networks.fluids.put(pos, nativeFluids);
                }
                pending.put(pos, entry);
            }
            int loaded = 0;
            for (var entry : pending.entrySet()) {
                BlockPos3 pos = entry.getKey();
                Entry value = entry.getValue();
                BlockPos3 partner = value.state.partner();
                if (partner != null && !value.matchesPartner(pos, pending.get(partner))) continue;
                contentsOut.put(pos, value.counts);
                if (value.free >= 0 && freeSlotsOut != null) freeSlotsOut.put(pos, value.free);
                if (lastUpdatedMsOut != null) lastUpdatedMsOut.put(pos, value.timestamp);
                if (observationsOut != null) observationsOut.put(pos, value.state);
                loaded++;
            }
            if (locations != null) locations.load(root);
            return loaded;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.debug("[StorageCacheStore] Failed loading cache {}: {}", file.getName(), t.toString());
            return 0;
        }
    }

    private record Entry(Map<ItemKey, Integer> counts, int free, long timestamp, StorageObservation state) {
        boolean matchesPartner(BlockPos3 pos, Entry other) {
            return other != null && pos.equals(other.state.partner()) && free == other.free && timestamp == other.timestamp
                    && state.source() == other.state.source() && state.tile().equals(other.state.tile())
                    && (counts.isEmpty() || other.counts.isEmpty());
        }
    }

    /**
     * 在实时 Minecraft 客户端环境中安全补全 {@code oreTags}（以及为空时的本地化显示名），
     * 而在无头 JUnit 单元测试中则干净回退到已持久化的 {@code persistedOreTags}。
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
                net.minecraft.item.ItemStack st = ItemKeyAdapter.toStack(ItemKey.of(id, meta, disp));
                if (st != null && st.getItem() != null) {
                    ItemKey live = ItemKeyAdapter.fromStack(st);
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
                // 未初始化 FML GameData / OreDictionary 的无头单元测试环境
            }
        }
        return new ItemKey(id, meta, resolvedDisp,
                mergedOres != null ? mergedOres : java.util.Collections.emptySet());
    }

    static boolean needsChestRescan(BlockPos3 pos, int free, Map<BlockPos3, Integer> legacySlots) {
        if (legacySlots.isEmpty() || free < 0 || free > 54) return false;
        // 旧版会给所有被误清空的邻箱复制相同的剩余格数。即使另一半真实为空，重开也不会丢失物品。
        return legacySlots.getOrDefault(pos.offset(1, 0, 0), -1) == free
                || legacySlots.getOrDefault(pos.offset(-1, 0, 0), -1) == free
                || legacySlots.getOrDefault(pos.offset(0, 0, 1), -1) == free
                || legacySlots.getOrDefault(pos.offset(0, 0, -1), -1) == free;
    }
}
