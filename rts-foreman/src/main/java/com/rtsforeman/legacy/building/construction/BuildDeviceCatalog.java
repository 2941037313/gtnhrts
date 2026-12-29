package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.world.StationType;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 设备目录：设备 ID → 物品 / 站点 / 放置规则。
 *
 * <p>S1 起设备不再靠手写清单：{@link GtDeviceDiscovery} 直接从 GT 的元机器注册表
 * （{@code GregTechAPI.METATILEENTITIES}）读「机器物品 → 配方表 machineId / 等级」，
 * 这里只保留原版 3 个基础方块（熔炉 / 工作台 / 炼药锅）作为固定项。</p>
 */
public final class BuildDeviceCatalog {
    private static final BuildDeviceCatalog INSTANCE = new BuildDeviceCatalog();

    private final Map<String, BuildDevice> byId = new LinkedHashMap<>();
    private final Map<String, BuildDevice> byItem = new LinkedHashMap<>();
    /** 运行期从 GT 元机器注册表读出来的单方块设备（懒加载，一次性）；null = 还没成功读过。 */
    private volatile List<BuildDevice> dynamicDevices;
    private volatile Map<String, BuildDevice> dynamicById = Collections.emptyMap();
    private volatile long dynamicLastAttemptMs;
    private static final long DYNAMIC_RETRY_INTERVAL_MS = 5000L;
    /** S3：运行期从 GT 元机器注册表读出来的多方块控制器（懒加载，一次性）；null = 还没成功读过。 */
    private volatile List<BuildDevice> dynamicMultiblocks;
    private volatile Map<String, BuildDevice> multiById = Collections.emptyMap();
    private volatile long multiLastAttemptMs;
    /** 单测缝隙：注入的动态设备（null = 走真实发现）。 */
    private volatile List<BuildDevice> dynamicForTest;
    private volatile List<BuildDevice> multiForTest;

    private BuildDeviceCatalog() {
        // 熔炉：minecraft:furnace（3×3 合成，可作自动合成目标），站点 vanilla:furnace ↔ VANILLA_FURNACE。
        register(new BuildDevice(
                "furnace",
                RtsI18n.zhEn("熔炉", "Furnace"),
                ItemKey.of("minecraft:furnace", 0, "Furnace"),
                "vanilla:furnace",
                StationType.VANILLA_FURNACE.name(),
                1, 1, 1,
                true,
                BuildDevice.FacingPolicy.PLAYER,
                ForgeDirection.UNKNOWN,
                true,
                RtsI18n.zhEn("3×3 合成：8 个圆石；放下即成 VANILLA_FURNACE 站点",
                        "3×3 crafting: 8 cobblestone; registers as a VANILLA_FURNACE station"),
                1));
        // S1：工作台（CRAFTING_STATION，machineId "vanilla:crafting_table"）——3×3 合成用；4 木板合成。
        register(new BuildDevice(
                "crafting_table",
                RtsI18n.zhEn("工作台", "Crafting Table"),
                ItemKey.of("minecraft:crafting_table", 0, "Crafting Table"),
                "vanilla:crafting_table",
                StationType.CRAFTING_STATION.name(),
                1, 1, 1,
                true,
                BuildDevice.FacingPolicy.NONE,
                ForgeDirection.UNKNOWN,
                true,
                RtsI18n.zhEn("4 木板合成；放下即成 CRAFTING_STATION 站点（3×3 合成 / 匠魂工作台）",
                        "4 planks; registers as a CRAFTING_STATION (3×3 crafting / Tinkers workbench)"),
                1));
        // S1：炼药锅（CAULDRON，machineId "gt.recipe.cauldron"）——GT 的锅洗/锅炼配方用；7 铁锭合成。
        register(new BuildDevice(
                "cauldron",
                RtsI18n.zhEn("炼药锅", "Cauldron"),
                ItemKey.of("minecraft:cauldron", 0, "Cauldron"),
                "gt.recipe.cauldron",
                StationType.CAULDRON.name(),
                1, 1, 1,
                true,
                BuildDevice.FacingPolicy.NONE,
                ForgeDirection.UNKNOWN,
                true,
                RtsI18n.zhEn("7 铁锭合成；放下即成 CAULDRON 站点（GT 锅洗/锅炼配方）",
                        "7 iron ingots; registers as a CAULDRON (GT cauldron recipes)"),
                1));
        // 2026-12-24 用户要求：给箱子一个可建设备条目 + 专用排式策略（3 层 × 6 个，箱间 1 格空，三层叠放）。
        // 站点类型 STORAGE：放下后扫描成箱子站点（StorageAccessConfig 的区域是 BOTH 时可用）。
        register(chestDevice());
    }

    public static BuildDeviceCatalog get() {
        INSTANCE.ensureBuiltIns();
        return INSTANCE;
    }

    /**
     * 内置固定设备的兜底登记：热部署不会重跑构造器（byId 里就没有新加的 chest），
     * 第一次 get() 时把缺的内置项补上。正常启动走构造器已经登记过，这里直接命中 containsKey 返回。
     */
    private void ensureBuiltIns() {
        if (byId.containsKey("chest")) return;
        synchronized (this) {
            if (!byId.containsKey("chest")) register(chestDevice());
        }
    }

    /** 箱子（minecraft:chest，STORAGE 站点）：2026-12-24 用户要求加的固定设备。 */
    private static BuildDevice chestDevice() {
        return new BuildDevice(
                "chest",
                RtsI18n.zhEn("箱子", "Chest"),
                ItemKey.of("minecraft:chest", 0, "Chest"),
                "minecraft:chest",
                StationType.STORAGE.name(),
                1, 1, 1,
                true,
                BuildDevice.FacingPolicy.PLAYER,
                ForgeDirection.UNKNOWN,
                true,
                RtsI18n.zhEn("8 木板合成；放下即成为 STORAGE 箱子站点（排式布局：3 层 × 6 个，箱间留 1 格空）",
                        "8 planks; registers as a STORAGE chest station (row layout: 3 layers x 6, one empty block between chests)"),
                1);
    }

    private void register(BuildDevice device) {
        byId.put(device.id, device);
        byItem.putIfAbsent(device.itemKey.canonicalKey(), device);
    }

    /**
     * 从 GT 元机器注册表动态发现的设备（无头/GT 未加载时为空）。首次成功后缓存；
     * 失败时按 5s 节流重试，避免数据还没注册好就永远空表。
     */
    private List<BuildDevice> dynamicList() {
        List<BuildDevice> override = dynamicForTest;
        if (override != null) return override;
        List<BuildDevice> cached = dynamicDevices;
        if (cached != null) return cached;
        synchronized (this) {
            if (dynamicDevices != null) return dynamicDevices;
            long now = System.currentTimeMillis();
            if (now - dynamicLastAttemptMs < DYNAMIC_RETRY_INTERVAL_MS) return Collections.emptyList();
            dynamicLastAttemptMs = now;
            try {
                List<BuildDevice> found = GtDeviceDiscovery.discover();
                if (!found.isEmpty()) {
                    Map<String, BuildDevice> index = new LinkedHashMap<>();
                    for (BuildDevice device : found) index.putIfAbsent(device.id, device);
                    dynamicById = Collections.unmodifiableMap(index);
                    dynamicDevices = found;
                    return found;
                }
            } catch (Throwable error) {
                com.rtsforeman.legacy.GtnhRtsMod.LOG.warn("[Build] dynamic device discovery failed: {}", error.toString());
            }
            return Collections.emptyList();
        }
    }

    /** S3：多方块控制器列表（独立缓存 + 5s 节流重试，与单方块列表互不影响）。 */
    private List<BuildDevice> multiblockList() {
        List<BuildDevice> override = multiForTest;
        if (override != null) return override;
        List<BuildDevice> cached = dynamicMultiblocks;
        if (cached != null) return cached;
        synchronized (this) {
            if (dynamicMultiblocks != null) return dynamicMultiblocks;
            long now = System.currentTimeMillis();
            if (now - multiLastAttemptMs < DYNAMIC_RETRY_INTERVAL_MS) return Collections.emptyList();
            multiLastAttemptMs = now;
            try {
                List<BuildDevice> found = GtDeviceDiscovery.discoverMultiblocks();
                if (!found.isEmpty()) {
                    Map<String, BuildDevice> index = new LinkedHashMap<>();
                    for (BuildDevice device : found) index.putIfAbsent(device.id, device);
                    multiById = Collections.unmodifiableMap(index);
                    dynamicMultiblocks = found;
                    return found;
                }
            } catch (Throwable error) {
                com.rtsforeman.legacy.GtnhRtsMod.LOG.warn("[Build] dynamic multiblock discovery failed: {}", error.toString());
            }
            return Collections.emptyList();
        }
    }

    /**
     * 测试缝隙：注入动态设备（单方块 + 多方块），旁路真实 GT 发现。传 null 恢复真实发现。
     * 必须在测试结束（finally/@AfterEach）里重置，避免污染共享单例。
     */
    void setDynamicForTest(List<BuildDevice> single, List<BuildDevice> multiblock) {
        synchronized (this) {
            this.dynamicForTest = single == null ? null
                    : Collections.unmodifiableList(new ArrayList<>(single));
            this.multiForTest = multiblock == null ? null
                    : Collections.unmodifiableList(new ArrayList<>(multiblock));
        }
    }

    /** 全部已登记（含禁用）条目：原版 3 个基础 + 动态单方块 + S3 动态多方块控制器。 */
    public List<BuildDevice> all() {
        List<BuildDevice> dynamic = dynamicList();
        List<BuildDevice> multiblocks = multiblockList();
        if (dynamic.isEmpty() && multiblocks.isEmpty()) {
            return Collections.unmodifiableList(new ArrayList<>(byId.values()));
        }
        List<BuildDevice> out = new ArrayList<>(byId.size() + dynamic.size() + multiblocks.size());
        out.addAll(byId.values());
        out.addAll(dynamic);
        out.addAll(multiblocks);
        return Collections.unmodifiableList(out);
    }

    /** 可供 UI 展示的启用条目。 */
    public List<BuildDevice> enabled() {
        List<BuildDevice> out = new ArrayList<>();
        for (BuildDevice device : byId.values()) {
            if (device.enabled) out.add(device);
        }
        for (BuildDevice device : dynamicList()) {
            if (device.enabled) out.add(device);
        }
        for (BuildDevice device : multiblockList()) {
            if (device.enabled) out.add(device);
        }
        return Collections.unmodifiableList(out);
    }

    public BuildDevice byId(String id) {
        if (id == null) return null;
        String key = id.trim();
        BuildDevice fixed = byId.get(key);
        if (fixed != null) return fixed;
        for (BuildDevice device : dynamicList()) {
            if (device != null && key.equals(device.id)) return device;
        }
        for (BuildDevice device : multiblockList()) {
            if (device != null && key.equals(device.id)) return device;
        }
        return null;
    }

    /** 按物品注册 ID（如 {@code minecraft:furnace}，忽略 meta 与大小写）查找。 */
    public BuildDevice byItemRegistryId(String registryId) {
        if (registryId == null || registryId.trim().isEmpty()) return null;
        String needle = registryId.trim().toLowerCase(Locale.ROOT);
        for (BuildDevice device : all()) {
            if (device.itemKey.registryId.toLowerCase(Locale.ROOT).equals(needle)) return device;
        }
        return null;
    }

    public BuildDevice byItemKey(ItemKey key) {
        if (key == null) return null;
        BuildDevice exact = byItem.get(key.canonicalKey());
        if (exact != null) return exact;
        for (BuildDevice device : all()) {
            if (key.matches(device.itemKey) || device.itemKey.matches(key)) return device;
        }
        return null;
    }

    /**
     * S1「缺机器 → 建一台」：按配方 machineId（即站点的机器/配方 ID，如 {@code vanilla:furnace}）
     * 找一台能建设的已启用设备；目录里没有登记这种机器时返回 null。
     */
    public BuildDevice forMachine(String machineId) {
        return forMachine(machineId, 0);
    }

    /**
     * 「缺机器 → 建一台」按 machineId + 配方要求的最低等级（minTier，0=不限）挑一台能建设的设备：
     * 先看原版固定项，再从 GT 数据里挑「等级够用且最低」的那一台。找不到返回 null。
     */
    public BuildDevice forMachine(String machineId, int minTier) {
        if (machineId == null || machineId.trim().isEmpty()) return null;
        String needle = machineId.trim();
        for (BuildDevice device : byId.values()) {
            if (!device.enabled) continue;
            if (!device.stationType.isEmpty() && device.stationType.equalsIgnoreCase(needle)) return device;
        }
        BuildDevice best = null;
        for (BuildDevice device : dynamicList()) {
            if (!device.enabled) continue;
            if (device.stationType.isEmpty() || !device.stationType.equalsIgnoreCase(needle)) continue;
            if (minTier > 0 && !device.tierFlexible && device.tier < minTier) continue;
            if (best == null || device.tier < best.tier) best = device;
        }
        if (best != null) return best;
        // S3：最后才在多方块控制器里找（同一 machineId = 同一个 getRecipeMap().unlocalizedName）。
        // tierFlexible：等级由运行期能源仓决定，不能拿 minTier 静态淘汰。
        for (BuildDevice device : multiblockList()) {
            if (device == null || !device.enabled) continue;
            if (device.stationType.isEmpty() || !device.stationType.equalsIgnoreCase(needle)) continue;
            return device;
        }
        return null;
    }

    /**
     * S3：「缺机器」时的全部可建设候选（原版固定项 → 动态单方块（满足 minTier）→ 多方块控制器，
     * 多方块不做静态 tier 过滤）。{@link #forMachine} 保持返回第一个，供直接预选。
     */
    public List<BuildDevice> forMachineCandidates(String machineId, int minTier) {
        List<BuildDevice> out = new ArrayList<>();
        if (machineId == null || machineId.trim().isEmpty()) return Collections.unmodifiableList(out);
        String needle = machineId.trim();
        for (BuildDevice device : byId.values()) {
            if (!device.enabled) continue;
            if (!device.stationType.isEmpty() && device.stationType.equalsIgnoreCase(needle)) out.add(device);
        }
        for (BuildDevice device : dynamicList()) {
            if (device == null || !device.enabled) continue;
            if (device.stationType.isEmpty() || !device.stationType.equalsIgnoreCase(needle)) continue;
            if (minTier > 0 && !device.tierFlexible && device.tier < minTier) continue;
            out.add(device);
        }
        for (BuildDevice device : multiblockList()) {
            if (device == null || !device.enabled) continue;
            if (device.stationType.isEmpty() || !device.stationType.equalsIgnoreCase(needle)) continue;
            out.add(device);
        }
        return Collections.unmodifiableList(out);
    }

    /** Static GT prototype only. Never manufacture a live station or expose fake world coordinates. */
    public static com.rtsforeman.legacy.world.WorldStation prototype(BuildDevice device) {
        if (!device.id.startsWith(GtDeviceDiscovery.ID_PREFIX)) return null;
        try {
            int meta=Integer.parseInt(device.id.substring(GtDeviceDiscovery.ID_PREFIX.length()));
            var raw=gregtech.api.GregTechAPI.METATILEENTITIES[meta];
            if (!(raw instanceof gregtech.api.metatileentity.implementations.MTEBasicMachine basic)) return null;
            List<String> tags=new ArrayList<>();
            // Like GtMachineInspector, both steam variants process at most LV recipes.
            // The steel machine's catalogue tier describes pressure, not MV power.
            boolean steam=raw instanceof gregtech.api.metatileentity.implementations.MTEBasicMachineBronze;
            if (steam) tags.add(device.tier>1?"gt:steam_hp":"gt:steam_bronze");
            if (!basic.allowSelectCircuit()) tags.add("gt:no_circuit");
            tags.add("gt:in_slots="+Math.max(1,basic.mInputSlotCount));
            tags.add("gt:out_slots="+(basic.mOutputItems==null?1:Math.max(1,basic.mOutputItems.length)));
            return new com.rtsforeman.legacy.world.WorldStation(new com.rtsforeman.legacy.world.BlockPos3(0,0,0),
                    StationType.GT_SINGLEBLOCK,device.stationType,device.displayName,steam?1:device.tier,meta,-1,
                    0,false,tags,List.of(),List.of(),List.of(),List.of());
        } catch (RuntimeException | LinkageError unavailable) { return null; }
    }
}
