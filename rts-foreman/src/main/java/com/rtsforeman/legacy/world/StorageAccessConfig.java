package com.rtsforeman.legacy.world;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.RtsConfig;
import com.rtsforeman.legacy.storage.RtsDatabase;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.production.lines.ProductionLine;
import com.rtsforeman.legacy.production.lines.ProductionLineStore;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import net.minecraft.client.Minecraft;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.function.Function;

/**
 * 运行时可动态调整的存储读取范围与黑名单 / 白名单 / 混合访问过滤器。
 *
 * <p>无需重启游戏即可实时控制允许 GTNH-RTS 扫描、汇总入可用库存、从中取物以及向其存入物品的箱子、抽屉、木桶与终端范围。</p>
 *
 * <ul>
 *   <li><b>{@link StorageFilterMode#BLACKLIST}（黑名单模式）</b>：读取 {@code (storageScanRadius, storageScanVerticalRadius)}
 *       范围内的所有存储容器，但排除存储黑名单与 {@link PassiveBlacklistStore} 中的容器。</li>
 *   <li><b>{@link StorageFilterMode#WHITELIST}（白名单模式）</b>：仅读取匹配存储白名单（单方块或 3D 区域）的存储容器，
 *       并可通过 {@link #isWhitelistRespectsRange()} 选择是否仍受扫描半径限制。</li>
 *   <li><b>{@link StorageFilterMode#HYBRID}（混合模式）</b>：结合白名单与黑名单，且黑名单拥有最高否决权：
 *       <ul>
 *         <li>{@code hybridIncludeInRange == false}（默认）：白名单区域/方块减去黑名单挖空部分
 *             （当白名单为空时，优雅回退为范围内的非黑名单容器）。</li>
 *         <li>{@code hybridIncludeInRange == true}：范围内的非黑名单容器，外加范围外显式加入白名单的容器
 *             （黑名单容器依然一律排除）。</li>
 *       </ul>
 *   </li>
 * </ul>
 */
public final class StorageAccessConfig {

    public enum StorageFilterMode {
        BLACKLIST,
        WHITELIST,
        HYBRID;

        public static StorageFilterMode fromString(String raw) {
            if (raw == null) return BLACKLIST;
            String s = raw.trim().toUpperCase(Locale.ROOT);
            for (StorageFilterMode m : values()) {
                if (m.name().equals(s)) return m;
            }
            return BLACKLIST;
        }
    }

    public enum AreaScope { MACHINES, STORAGE, BOTH }

    /**
     * 工作区（区域）。{@code facing} = 这个区里所有机器统一朝的方向（机器正面）；之前每张建设订单各自指定朝向，
     * 现在改成工作区的属性：有默认值（SOUTH）、可改。排式布局的机器/管线排方向都按它来。
     */
    public record WorkArea(PassiveBlacklistStore.Region region, AreaScope scope, boolean enabled,
                           net.minecraftforge.common.util.ForgeDirection facing) {
        public static final net.minecraftforge.common.util.ForgeDirection DEFAULT_FACING =
                net.minecraftforge.common.util.ForgeDirection.SOUTH;

        public WorkArea(PassiveBlacklistStore.Region region, AreaScope scope, boolean enabled) {
            this(region, scope, enabled, DEFAULT_FACING);
        }

        /** 朝向为空 / UNKNOWN 时退回到默认朝向。 */
        public net.minecraftforge.common.util.ForgeDirection facingOrDefault() {
            return facing == null || facing == net.minecraftforge.common.util.ForgeDirection.UNKNOWN
                    ? DEFAULT_FACING : facing;
        }
    }

    /** 旧存档默认沿用原先的共同名单。切成独立模式后，仓储的标记不再改变机器权限。 */
    public enum MachineMode { LINKED, BLACKLIST, WHITELIST }
    public enum MachineRule { DEFAULT, WHITELIST, BLACKLIST }

    public enum Access {
        ALLOWED, OUTSIDE_AREA, MACHINE_DENIED, STORAGE_DENIED, PROTECTED, NOT_LISTED,
        OUT_OF_RANGE, ATTACHMENT, LINE, TRANSFER_DISABLED, WIRELESS_DISABLED, UNKNOWN
    }

    private final List<WorkArea> workAreas = new ArrayList<>();
    private final Map<BlockPos3, MultiblockBinding> bindings = new HashMap<>();
    private final Map<BlockPos3, Set<BlockPos3>> portOwners = new HashMap<>();
    private MachineMode machineMode = MachineMode.LINKED;
    private final StorageMarks machineWhitelist = new StorageMarks();
    private final StorageMarks machineBlacklist = new StorageMarks();

    private static final StorageAccessConfig INSTANCE = new StorageAccessConfig();

    private final StorageMarks whitelist = new StorageMarks();
    private final StorageMarks blacklist = new StorageMarks();
    private boolean whitelistCovered;
    private final Map<BlockPos3, BlockPos3> chestPartners = new HashMap<>();
    private final Set<BlockPos3> noFetch = new LinkedHashSet<>();
    private BlockPos3 disposalTank;
    private final Set<BlockPos3> noDeposit = new LinkedHashSet<>();

    private StorageFilterMode filterMode = StorageFilterMode.fromString(RtsConfig.defaultStorageFilterMode);
    private int storageScanRadius = Math.max(4, Math.min(256, RtsConfig.storageScanRadius));
    private int storageScanVerticalRadius = Math.max(0, Math.min(128, RtsConfig.storageScanVerticalRadius));
    private boolean whitelistRespectsRange = true;
    private boolean hybridIncludeInRange = false;
    private boolean allowAe2WirelessInWhitelistMode = true;

    // ---- 排式布局的设备型号（2026-12-23 定：有默认、可改；留空 = 还没选，不自动放） ----
    /** 供能设备（电池箱 / 发电机 / 燃煤锅炉……），每排最左一台。 */
    private String rowSupplyItem = "";
    /** 线缆：每台机器背面一格（管线排）。 */
    private String rowCableItem = "";
    /** 蒸汽管（蒸汽动力的线）：与线缆二选一，按设备策略选。 */
    private String rowSteamPipeItem = "";
    /** 蒸汽管排气孔（出口）。 */
    private String rowSteamVentItem = "";
    /** 临时支撑块：机器抬到第二格时垫在下面，放完就撤（绝不留在机器下面）。 */
    private String rowSupportItem = "minecraft:cobblestone";

    /** 建设选点/站位是否用「可达最近」的路径规划（2026-12-23 用户要求可配、可随时切回旧行为做对比）：默认 true。 */
    private boolean reachPlacement = true;

    /**
     * 工作流工单的执行档位（自动建造页的三段开关）：auto（默认，用户空闲 5 秒才执行）/ on（工单优先）/ off（永不执行）。
     * 取值与 com.rtsforeman.legacy.workflow.WorkflowGate.Mode.wire 一致；存 properties + SQLite storage_kv，按世界/维度记忆。
     */
    private String workflowMode = "auto";

    private String loadedWorldKey = "";
    private int loadedDim = Integer.MIN_VALUE;
    private final File isolatedTestFile;
    private volatile int revision = 1;

    private StorageAccessConfig() {
        this.isolatedTestFile = null;
    }

    private StorageAccessConfig(File isolatedFile) {
        this.isolatedTestFile = isolatedFile;
        if (isolatedFile != null && isolatedFile.isFile()) {
            loadFromFile(isolatedFile);
        }
    }

    public static StorageAccessConfig get() {
        return INSTANCE;
    }

    /** 手工禁区、产线和仓储名单中任一项变更都要立即作废库存和规划缓存。 */
    public int getRevision() {
        return isolatedTestFile != null ? revision : revision + PassiveBlacklistStore.get().getRevision()
                + (int) ProductionLineStore.get().getRevision();
    }

    /** 为无头单元测试创建独立的基于文件的配置实例，不触碰全局单例或 Minecraft 运行时。 */
    public static StorageAccessConfig createIsolatedForTest(File file) {
        return new StorageAccessConfig(file);
    }

    public synchronized void ensureLoadedFor(String worldKey, int dim) {
        if (isolatedTestFile != null) return;
        if (worldKey == null) worldKey = "";
        if (worldKey.equals(loadedWorldKey) && dim == loadedDim) return;
        loadedWorldKey = worldKey;
        loadedDim = dim;
        resetInMemoryToDefaults();
        File f = resolveFile(worldKey, dim);
        boolean fromSqlite = loadKvToFile(worldKey, dim, f);
        boolean hadLegacy = f != null && f.isFile() && !fromSqlite;
        if (fromSqlite) {
            loadFromFile(f);
        } else if (hadLegacy) {
            loadFromFile(f);
            saveKv(f); // 旧文件首次导入 SQLite
        } else {
            // 仅新世界默认分开；已有文件（含没有 machineMode 的旧版）保留原来的联动行为。
            machineMode = MachineMode.BLACKLIST;
        }
    }

    public synchronized void clearMemory() {
        if (isolatedTestFile != null) return;
        loadedWorldKey = "";
        loadedDim = Integer.MIN_VALUE;
        resetInMemoryToDefaults();
    }

    private void resetInMemoryToDefaults() {
        workAreas.clear();
        machineMode = MachineMode.LINKED;
        bindings.clear();
        portOwners.clear();
        machineWhitelist.clear();
        machineBlacklist.clear();
        chestPartners.clear();
        noFetch.clear();
        noDeposit.clear();
        disposalTank = null;
        whitelist.clear();
        blacklist.clear();
        whitelistCovered = false;
        filterMode = StorageFilterMode.fromString(RtsConfig.defaultStorageFilterMode);
        storageScanRadius = Math.max(4, Math.min(256, RtsConfig.storageScanRadius));
        storageScanVerticalRadius = Math.max(0, Math.min(128, RtsConfig.storageScanVerticalRadius));
        whitelistRespectsRange = true;
        hybridIncludeInRange = false;
        allowAe2WirelessInWhitelistMode = true;
        workflowMode = "auto";
        revision++;
    }

    public void ensureLoadedCurrent() {
        if (isolatedTestFile != null) return;
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null && mc.theWorld != null) {
                int dim = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
                String wk = StorageCacheStore.resolveCurrentWorldKey(mc);
                ensureLoadedFor(wk, dim);
            }
        } catch (Throwable ignored) {}
    }

    // -------------------------------------------------------------------------
    //  可调范围与模式 API（面向 UI 与命令的整洁后端接口）
    // -------------------------------------------------------------------------

    public synchronized String worldId() {
        return loadedWorldKey.isEmpty() ? "" : loadedWorldKey + "#d" + loadedDim;
    }

    public synchronized List<WorkArea> getWorkAreas() { return List.copyOf(workAreas); }

    public synchronized boolean addWorkArea(String name, AreaScope scope, BlockPos3 first, BlockPos3 last) {
        return addWorkArea(name, scope, first, last, WorkArea.DEFAULT_FACING);
    }

    public synchronized boolean addWorkArea(String name, AreaScope scope, BlockPos3 first, BlockPos3 last,
                                            net.minecraftforge.common.util.ForgeDirection facing) {
        if (scope == null || first == null || last == null) return false;
        ensureLoadedCurrent();
        String label = name == null || name.isBlank() ? RtsI18n.zhEn("工作区", "Work area") : name.trim();
        var box = new PassiveBlacklistStore.Region(label, first.x, first.y, first.z, last.x, last.y, last.z);
        if (duplicateArea(box, scope, null)) return false;
        workAreas.add(new WorkArea(box, scope, true,
                facing == null ? WorkArea.DEFAULT_FACING : facing));
        saveCurrent();
        return true;
    }

    private boolean duplicateArea(PassiveBlacklistStore.Region box, AreaScope scope, WorkArea exclude) {
        for (WorkArea area : workAreas) {
            if (area == exclude || area.scope != scope) continue;
            var old = area.region;
            if (old.minX == box.minX && old.minY == box.minY && old.minZ == box.minZ
                    && old.maxX == box.maxX && old.maxY == box.maxY && old.maxZ == box.maxZ) return true;
        }
        return false;
    }

    /** 只编辑原快照中的区域。换维度、重复点击或列表顺序变化时，不能误改另一项。 */
    public synchronized boolean updateWorkArea(WorkArea original, AreaScope scope, boolean enabled) {
        return updateWorkArea(original, scope, enabled,
                original == null ? WorkArea.DEFAULT_FACING : original.facingOrDefault());
    }

    /** 连同 facing 一起改（local=false）。 */
    public synchronized boolean updateWorkArea(WorkArea original, AreaScope scope, boolean enabled,
                                               net.minecraftforge.common.util.ForgeDirection facing) {
        ensureLoadedCurrent();
        int index = workAreas.indexOf(original);
        if (index < 0 || scope == null || duplicateArea(original.region, scope, original)) return false;
        workAreas.set(index, new WorkArea(original.region, scope, enabled,
                facing == null ? WorkArea.DEFAULT_FACING : facing));
        saveCurrent();
        return true;
    }

    public synchronized boolean removeWorkArea(WorkArea original) {
        ensureLoadedCurrent();
        if (!workAreas.remove(original)) return false;
        saveCurrent();
        return true;
    }

    /** 同类启用区域取并集。没有针对该类的区域时保留原范围，虚拟背包和无线终端不占世界坐标。 */
    /** 只添加确认时已经发现的设备。新放的方块、区外的另一半箱子和受保护的产线都不自动放行。 */
    public synchronized int whitelistArea(WorkArea area, List<WorldStation> stations, boolean apply) {
        ensureLoadedCurrent();
        if (area == null || !area.enabled() || !workAreas.contains(area)) return 0;
        Set<BlockPos3> machines = new LinkedHashSet<>();
        Set<BlockPos3> containers = new LinkedHashSet<>();
        for (WorldStation st : stations) {
            BlockPos3 pos = st.pos;
            if (pos == null || WorldStation.isZeroWalkVirtualStorage(pos) || !area.region().contains(pos)) continue;
            if (st.type == StationType.STORAGE) {
                if (area.scope() == AreaScope.MACHINES || isManuallyBlocked(pos) || hasRestrictedOutput(pos)
                        || transferMode(pos) == TransferMode.DISABLED) continue;
                BlockPos3 partner = chestPartners.get(pos);
                if (partner != null && !area.region().contains(partner)) continue;
                if (isolatedTestFile == null && ProductionLineStore.get().isBlockedFromPublicStorageFetch(pos, partner, null)) continue;
                if (!whitelist.contains(pos)) containers.add(pos);
                if (partner != null && !whitelist.contains(partner)) containers.add(partner);
            } else if (area.scope() != AreaScope.STORAGE && st.type != StationType.PRODUCTION_LINE
                    && machineVeto(pos) == Access.ALLOWED && machineRule(pos) == MachineRule.DEFAULT) {
                machines.add(pos);
            }
        }
        int added = machines.size() + containers.size();
        if (apply && added > 0) {
            machineWhitelist.blocks.addAll(machines);
            whitelist.blocks.addAll(containers);
            if (!containers.isEmpty()) whitelistCovered = false;
            saveCurrent();
        }
        return added;
    }

    private boolean withinArea(BlockPos3 pos, AreaScope kind) {
        if (pos == null) return false;
        if (workAreas.isEmpty() || WorldStation.isZeroWalkVirtualStorage(pos)) return true;
        boolean limited = false;
        for (WorkArea area : workAreas) {
            if (!area.enabled || (area.scope != kind && area.scope != AreaScope.BOTH)) continue;
            limited = true;
            if (area.region.contains(pos)) return true;
        }
        return !limited;
    }

    private boolean withinStorageArea(BlockPos3 pos) {
        if (!withinArea(pos, AreaScope.STORAGE)) return false;
        BlockPos3 partner = chestPartners.get(pos);
        return partner == null || withinArea(partner, AreaScope.STORAGE);
    }

    public synchronized Map<BlockPos3, MultiblockBinding> bindings() { return Map.copyOf(bindings); }
    public synchronized MultiblockBinding binding(BlockPos3 controller) { return bindings.get(controller); }

    public synchronized int otherBindingCount(BlockPos3 controller, BlockPos3 port) {
        var owners = portOwners.get(port);
        return owners == null ? 0 : owners.size() - (owners.contains(controller) ? 1 : 0);
    }

    synchronized boolean ownedByOther(BlockPos3 controller, BlockPos3 port) {
        Set<BlockPos3> owners = portOwners.get(port);
        return owners != null && !owners.contains(controller);
    }

    private boolean replaceBinding(BlockPos3 controller, MultiblockBinding binding) {
        if (binding != null) {
            if (binding.ports().containsKey(controller)) return false;
            for (var entry : binding.ports().entrySet()) {
                for (BlockPos3 other : portOwners.getOrDefault(entry.getKey(), java.util.Collections.emptySet())) {
                    if (!other.equals(controller)
                            && !entry.getValue().equals(bindings.get(other).ports().get(entry.getKey()))) return false;
                }
            }
        }
        MultiblockBinding old = bindings.remove(controller);
        if (old != null) for (BlockPos3 p : old.ports().keySet()) {
            var owners = portOwners.get(p);
            owners.remove(controller);
            if (owners.isEmpty()) portOwners.remove(p);
        }
        if (binding != null) {
            bindings.put(controller, binding);
            for (BlockPos3 p : binding.ports().keySet()) {
                portOwners.computeIfAbsent(p, ignored -> new java.util.HashSet<>()).add(controller);
            }
        }
        return true;
    }

    public synchronized boolean setBinding(BlockPos3 controller, MultiblockBinding binding) {
        ensureLoadedCurrent();
        if (binding != null && !binding.ports().keySet().stream().allMatch(this::isMachinePartPermitted)) return false;
        if (!replaceBinding(controller, binding)) return false;
        saveCurrent();
        return true;
    }

    public synchronized MachineMode getMachineMode() { return machineMode; }

    public synchronized void setMachineMode(MachineMode mode) {
        ensureLoadedCurrent();
        if (mode == null || mode == machineMode) return;
        machineMode = mode;
        saveCurrent();
    }

    /** 只改变取用策略，不复制、删除或覆盖任一名单。 */
    public synchronized void useIndependentMachineWhitelist() {
        ensureLoadedCurrent();
        if (machineMode == MachineMode.LINKED) setMachineMode(MachineMode.WHITELIST);
    }

    public synchronized MachineRule machineRule(BlockPos3 pos) {
        if (machineBlacklist.contains(pos)) return MachineRule.BLACKLIST;
        return machineWhitelist.contains(pos) ? MachineRule.WHITELIST : MachineRule.DEFAULT;
    }

    /** 显式机器白名单可扩展发现范围，实际使用仍须通过 stationAccess。 */
    synchronized boolean scanMachineAt(BlockPos3 pos, double distanceSq, int radiusSq) {
        return distanceSq <= radiusSq || machineWhitelist.contains(pos)
                || (machineMode == MachineMode.LINKED && !whitelistRespectsRange && whitelist.contains(pos));
    }

    public synchronized boolean hasMachineWhitelist() {
        return !machineWhitelist.isEmpty();
    }

    public synchronized Set<BlockPos3> machineMarks(MachineRule rule) {
        if (rule == MachineRule.DEFAULT) return Set.of();
        return new LinkedHashSet<>(machineList(rule).blocks);
    }

    private StorageMarks machineList(MachineRule rule) {
        return switch (rule) {
            case WHITELIST -> machineWhitelist;
            case BLACKLIST -> machineBlacklist;
            case DEFAULT -> throw new IllegalArgumentException("A machine list is required");
        };
    }

    public synchronized List<PassiveBlacklistStore.Region> machineRegions(MachineRule rule) {
        return List.copyOf(machineList(rule).regions);
    }

    public synchronized void addMachineRegion(MachineRule rule, String label, BlockPos3 a, BlockPos3 b) {
        if (rule == null || rule == MachineRule.DEFAULT || a == null || b == null) return;
        ensureLoadedCurrent();
        var box = new PassiveBlacklistStore.Region(label, a.x, a.y, a.z, b.x, b.y, b.z);
        StorageMarks marks = machineList(rule);
        (marks == machineWhitelist ? machineBlacklist : machineWhitelist).erase(box);
        marks.paint(box);
        saveCurrent();
    }

    /** 列表删除只移除那条记录，避免把同位置的另一个框挖掉一格。 */
    public synchronized boolean removeMark(MarkList list, BlockPos3 pos, PassiveBlacklistStore.Region region) {
        ensureLoadedCurrent();
        StorageMarks marks = marks(list);
        if (pos != null) {
            if (!marks.removeSingle(pos)) return false;
        } else if (!marks.regions.remove(region)) {
            return false;
        }
        saveCurrent();
        return true;
    }

    /** 仅清理已拆除的显式白名单，保留原框、黑名单和存取限制。同批只保存一次。 */
    synchronized Set<BlockPos3> reconcileWhitelist(Function<BlockPos3, StorageMarks.Presence> probe) {
        if (machineWhitelist.blocks.isEmpty() && whitelist.blocks.isEmpty()) return Set.of();
        Set<BlockPos3> removed = new LinkedHashSet<>();
        machineWhitelist.collectDemolished(probe, removed);
        whitelist.collectDemolished(probe, removed);
        if (!removed.isEmpty()) {
            boolean hadWhitelist = !whitelist.isEmpty();
            for (BlockPos3 pos : removed) {
                machineWhitelist.removeSingle(pos);
                whitelist.removeSingle(pos);
                rememberChestPartner(pos, null);
            }
            // 混合模式下拆掉最后一个白名单箱子时，不能自动放开附近全部容器。
            finishPainting(hadWhitelist);
        }
        return removed;
    }

    public synchronized void clearMachineMarks(MachineRule rule) {
        ensureLoadedCurrent();
        machineList(rule).clear();
        saveCurrent();
    }

    public enum MarkList { MACHINE_ALLOW, MACHINE_DENY, STORAGE_ALLOW, STORAGE_DENY }

    private StorageMarks marks(MarkList list) {
        return switch (list) {
            case MACHINE_ALLOW -> machineWhitelist;
            case MACHINE_DENY -> machineBlacklist;
            case STORAGE_ALLOW -> whitelist;
            case STORAGE_DENY -> blacklist;
        };
    }

    public synchronized String blockLabel(MarkList list, BlockPos3 pos) {
        return marks(list).labels.getOrDefault(pos, "");
    }

    public synchronized boolean renameMark(MarkList list, BlockPos3 pos, PassiveBlacklistStore.Region region, String name) {
        ensureLoadedCurrent();
        if (!marks(list).rename(pos, region, name)) return false;
        saveCurrent();
        return true;
    }

    public synchronized void setMachineRule(BlockPos3 pos, MachineRule rule) {
        if (pos == null || WorldStation.isZeroWalkVirtualStorage(pos) || rule == null) return;
        ensureLoadedCurrent();
        if (machineRule(pos) == rule) return;
        machineBlacklist.erase(pos);
        machineWhitelist.erase(pos);
        if (rule == MachineRule.WHITELIST) machineWhitelist.blocks.add(pos);
        if (rule == MachineRule.BLACKLIST) machineBlacklist.blocks.add(pos);
        saveCurrent();
    }

    public synchronized int getStorageScanRadius() {
        return storageScanRadius;
    }

    public synchronized void setStorageScanRadius(int radius) {
        ensureLoadedCurrent();
        int clamped = Math.max(4, Math.min(256, radius));
        this.storageScanRadius = clamped;
        if (isolatedTestFile == null) {
            RtsConfig.setStorageScanRadius(clamped);
        }
        saveCurrent();
    }

    public synchronized int getStorageScanVerticalRadius() {
        return storageScanVerticalRadius;
    }

    public synchronized void setStorageScanVerticalRadius(int verticalRadius) {
        ensureLoadedCurrent();
        int clamped = Math.max(0, Math.min(128, verticalRadius));
        this.storageScanVerticalRadius = clamped;
        if (isolatedTestFile == null) {
            RtsConfig.setStorageScanVerticalRadius(clamped);
        }
        saveCurrent();
    }

    public synchronized StorageFilterMode getFilterMode() {
        return filterMode;
    }

    public synchronized void setFilterMode(StorageFilterMode mode) {
        ensureLoadedCurrent();
        this.filterMode = mode != null ? mode : StorageFilterMode.BLACKLIST;
        if (isolatedTestFile == null) {
            RtsConfig.defaultStorageFilterMode = this.filterMode.name();
            RtsConfig.save();
        }
        saveCurrent();
    }

    public synchronized StorageFilterMode cycleFilterMode() {
        StorageFilterMode[] vals = StorageFilterMode.values();
        StorageFilterMode next = vals[(filterMode.ordinal() + 1) % vals.length];
        setFilterMode(next);
        return next;
    }

    public synchronized boolean isWhitelistRespectsRange() {
        return whitelistRespectsRange;
    }

    public synchronized void setWhitelistRespectsRange(boolean respectsRange) {
        ensureLoadedCurrent();
        this.whitelistRespectsRange = respectsRange;
        saveCurrent();
    }

    public synchronized boolean isHybridIncludeInRange() {
        return hybridIncludeInRange;
    }

    public synchronized void setHybridIncludeInRange(boolean includeInRange) {
        ensureLoadedCurrent();
        this.hybridIncludeInRange = includeInRange;
        saveCurrent();
    }

    public synchronized boolean isAllowAe2WirelessInWhitelistMode() {
        return allowAe2WirelessInWhitelistMode;
    }

    public synchronized void setAllowAe2WirelessInWhitelistMode(boolean allow) {
        ensureLoadedCurrent();
        this.allowAe2WirelessInWhitelistMode = allow;
        saveCurrent();
    }

    // -------------------------------------------------------------------------
    //  白名单与黑名单条目管理
    // -------------------------------------------------------------------------

    // 单格和框选使用相同的覆盖规则。一次编辑只落盘一次，避免扫描器读到中间状态。
    private StorageMarks opposite(StorageMarks marks) {
        return marks == whitelist ? blacklist : whitelist;
    }

    private void addBlock(StorageMarks marks, BlockPos3 pos) {
        if (pos == null) return;
        ensureLoadedCurrent();
        if (marks.contains(pos)) return;
        boolean hadWhitelist = !whitelist.isEmpty();
        opposite(marks).erase(pos);
        marks.blocks.add(pos);
        finishPainting(hadWhitelist);
    }

    private void addRegion(StorageMarks marks, PassiveBlacklistStore.Region region) {
        if (region == null) return;
        ensureLoadedCurrent();
        boolean hadWhitelist = !whitelist.isEmpty();
        opposite(marks).erase(region);
        marks.paint(region);
        finishPainting(hadWhitelist);
    }

    private void finishPainting(boolean hadWhitelist) {
        // 黑名单覆盖最后一格白名单时，混合模式不能因此放行附近所有箱子。
        whitelistCovered = (hadWhitelist || whitelistCovered) && whitelist.isEmpty();
        saveCurrent();
    }

    private boolean toggleBlock(StorageMarks marks, BlockPos3 pos) {
        if (pos == null) return false;
        ensureLoadedCurrent();
        if (marks.erase(pos)) {
            saveCurrent();
            return false;
        }
        addBlock(marks, pos);
        return true;
    }

    /** 清除一格仓储标记，包括框内的方块。被动产线保护和存取方向由各自的规则管理。 */
    public synchronized boolean clearStorageBlock(BlockPos3 pos) {
        if (pos == null) return false;
        ensureLoadedCurrent();
        boolean removedWhite = whitelist.erase(pos);
        boolean removedBlack = blacklist.erase(pos);
        if (!removedWhite && !removedBlack) return false;
        saveCurrent();
        return true;
    }

    public synchronized boolean toggleWhitelistBlock(BlockPos3 pos) {
        return toggleBlock(whitelist, pos);
    }

    public synchronized void addWhitelistBlock(BlockPos3 pos) {
        addBlock(whitelist, pos);
    }

    public synchronized void removeWhitelistBlock(BlockPos3 pos) {
        if (pos == null) return;
        ensureLoadedCurrent();
        if (whitelist.erase(pos)) saveCurrent();
    }

    public synchronized void addWhitelistRegion(PassiveBlacklistStore.Region region) {
        addRegion(whitelist, region);
    }

    /** 删除包含该坐标的整个框。只清一格请用 removeWhitelistBlock。 */
    public synchronized boolean removeWhitelistRegionAt(BlockPos3 pos) {
        if (pos == null) return false;
        ensureLoadedCurrent();
        boolean removed = whitelist.regions.removeIf(r -> r.contains(pos));
        if (removed) saveCurrent();
        return removed;
    }

    public synchronized boolean removeWhitelistRegion(int index) {
        ensureLoadedCurrent();
        if (index < 0 || index >= whitelist.regions.size()) return false;
        whitelist.regions.remove(index);
        saveCurrent();
        return true;
    }

    public synchronized void clearWhitelist() {
        ensureLoadedCurrent();
        if (!whitelist.isEmpty() || whitelistCovered) {
            whitelist.clear();
            whitelistCovered = false;
            saveCurrent();
        }
    }

    public synchronized boolean toggleBlacklistBlock(BlockPos3 pos) {
        return toggleBlock(blacklist, pos);
    }

    public synchronized void addBlacklistBlock(BlockPos3 pos) {
        addBlock(blacklist, pos);
    }

    public synchronized void removeBlacklistBlock(BlockPos3 pos) {
        if (pos == null) return;
        ensureLoadedCurrent();
        if (blacklist.erase(pos)) saveCurrent();
    }

    public synchronized void addBlacklistRegion(PassiveBlacklistStore.Region region) {
        addRegion(blacklist, region);
    }

    /** 删除包含该坐标的整个框。只清一格请用 removeBlacklistBlock。 */
    public synchronized boolean removeBlacklistRegionAt(BlockPos3 pos) {
        if (pos == null) return false;
        ensureLoadedCurrent();
        boolean removed = blacklist.regions.removeIf(r -> r.contains(pos));
        if (removed) saveCurrent();
        return removed;
    }

    public synchronized boolean removeBlacklistRegion(int index) {
        ensureLoadedCurrent();
        if (index < 0 || index >= blacklist.regions.size()) return false;
        blacklist.regions.remove(index);
        saveCurrent();
        return true;
    }

    public synchronized void clearBlacklist() {
        ensureLoadedCurrent();
        if (!blacklist.isEmpty()) {
            blacklist.clear();
            saveCurrent();
        }
    }

    public synchronized Set<BlockPos3> getWhitelistPositions() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(whitelist.blocks));
    }

    public synchronized List<PassiveBlacklistStore.Region> getWhitelistRegions() {
        return Collections.unmodifiableList(new ArrayList<>(whitelist.regions));
    }

    public synchronized Set<BlockPos3> getBlacklistPositions() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(blacklist.blocks));
    }

    public synchronized List<PassiveBlacklistStore.Region> getBlacklistRegions() {
        return Collections.unmodifiableList(new ArrayList<>(blacklist.regions));
    }

    public synchronized boolean isInStorageWhitelist(BlockPos3 pos) {
        return whitelist.contains(pos);
    }

    public synchronized boolean isInStorageBlacklist(BlockPos3 pos) {
        return blacklist.contains(pos);
    }

    public synchronized boolean hasAnyWhitelistEntries() {
        return !whitelist.isEmpty();
    }

    public synchronized boolean isWhitelistCovered() {
        return whitelistCovered;
    }

    // -------------------------------------------------------------------------
    //  核心存储访问判定谓词（支持纯 Java 单元测试！）
    // -------------------------------------------------------------------------

    /** 大箱子只要任一半受保护，就不能从另一半绕过禁令。仅保存扫描得到的实际配对。 */
    synchronized void rememberChestPartner(BlockPos3 pos, BlockPos3 partner) {
        if (java.util.Objects.equals(chestPartners.get(pos), partner)) return;
        BlockPos3 old = chestPartners.remove(pos);
        if (old != null) chestPartners.remove(old);
        if (partner != null) {
            BlockPos3 previous = chestPartners.put(partner, pos);
            if (previous != null) chestPartners.remove(previous);
            chestPartners.put(pos, partner);
        }
        revision++;
    }

    private boolean manuallyBlockedAt(BlockPos3 pos) {
        return isInStorageBlacklist(pos) || (isolatedTestFile == null && !WorldStation.isZeroWalkVirtualStorage(pos)
                && PassiveBlacklistStore.get().isBlacklisted(pos));
    }

    /** 手工禁用优先级高于任何产线的端口权限。 */
    public synchronized boolean isManuallyBlocked(BlockPos3 pos) {
        BlockPos3 partner = chestPartners.get(pos);
        return manuallyBlockedAt(pos) || (partner != null && manuallyBlockedAt(partner));
    }

    /** 专属任务只可访问仍属于该产线、且没有其他禁令的端口。 */
    public synchronized boolean isLinePortPermitted(ProductionLine line, BlockPos3 pos) {
        return withinStorageArea(pos) && !isManuallyBlocked(pos)
                && ProductionLineStore.get().ownsUsablePort(line, pos, chestPartners.get(pos))
                && (!WorldStation.AE2_WIRELESS_POS.equals(pos) || isStorageReadable(pos, null));
    }

    /** 产线锚点可在禁区内，实际交互只通过声明的端口。 */
    public synchronized boolean isLinePermitted(ProductionLine line) {
        if (line == null || !line.enabled) return false;
        if (line.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY) {
            if (line.machinePos == null || !isStationPermitted(line.machinePos, null)) return false;
            if (line.inputPorts.isEmpty() && line.outputPorts.isEmpty()) return false;
            for (ProductionLine.PortBinding input : line.inputPorts) {
                if (!isLinePortPermitted(line, input.pos)) return false;
            }
            if (!line.outputPorts.isEmpty()) {
                for (ProductionLine.PortBinding output : line.outputPorts) {
                    if (isLinePortPermitted(line, output.pos)) return true;
                }
                return false;
            }
            return true;
        }
        if (line.mode == ProductionLine.Mode.BLACK_BOX) {
            BlockPos3 anchor = line.getAnchorPos();
            if (!withinArea(anchor, AreaScope.MACHINES) || machineBlacklist.contains(anchor)
                    || (machineMode == MachineMode.WHITELIST && !machineWhitelist.contains(anchor))) return false;
        }
        if (line.mode != ProductionLine.Mode.PASSIVE) {
            if (line.inputPorts.isEmpty()) return false;
            for (ProductionLine.PortBinding input : line.inputPorts) {
                if (!isLinePortPermitted(line, input.pos)) return false;
            }
        }
        for (ProductionLine.PortBinding output : line.outputPorts) {
            if (isLinePortPermitted(line, output.pos)) return true;
        }
        return false;
    }

    /** 综合距离范围、黑/白/混合过滤模式、PassiveBlacklistStore 与 ProductionLineStore 的实时准入检查。 */
    /** 只约束公共取料和归仓。产线仍按自身端口配置工作，手工黑名单始终优先。 */
    public enum TransferMode {
        DEFAULT, FETCH_ONLY, DEPOSIT_ONLY, DISABLED
    }

    private boolean restricted(Set<BlockPos3> restrictions, BlockPos3 pos) {
        return !restrictions.isEmpty() && (restrictions.contains(pos) || restrictions.contains(chestPartners.get(pos)));
    }

    public synchronized TransferMode transferMode(BlockPos3 pos) {
        boolean fetchBlocked = restricted(noFetch, pos);
        boolean depositBlocked = restricted(noDeposit, pos);
        if (fetchBlocked && depositBlocked) return TransferMode.DISABLED;
        if (fetchBlocked) return TransferMode.DEPOSIT_ONLY;
        return depositBlocked ? TransferMode.FETCH_ONLY : TransferMode.DEFAULT;
    }

    public synchronized void setTransferMode(BlockPos3 pos, TransferMode mode) {
        if (pos == null || mode == null || WorldStation.isZeroWalkVirtualStorage(pos)) return;
        ensureLoadedCurrent();
        applyTransferMode(pos, mode);
        BlockPos3 partner = chestPartners.get(pos);
        if (partner != null) applyTransferMode(partner, mode);
        saveCurrent();
    }

    private void applyTransferMode(BlockPos3 pos, TransferMode mode) {
        if (mode == TransferMode.DEPOSIT_ONLY || mode == TransferMode.DISABLED) noFetch.add(pos);
        else noFetch.remove(pos);
        if (mode == TransferMode.FETCH_ONLY || mode == TransferMode.DISABLED) noDeposit.add(pos);
        else noDeposit.remove(pos);
    }

    public synchronized BlockPos3 disposalTank() {
        return disposalTank;
    }

    public synchronized void setDisposalTank(BlockPos3 tank) {
        ensureLoadedCurrent();
        if (tank != null && WorldStation.isZeroWalkVirtualStorage(tank)) return;
        disposalTank = tank;
        saveCurrent();
    }

    public synchronized boolean canDisposeInto(BlockPos3 pos, BlockPos3 feet) {
        return pos != null && pos.equals(disposalTank) && !restricted(noDeposit, pos)
                && passesStorageFilter(pos, feet, null) && !hasRestrictedOutput(pos);
    }

    public synchronized boolean isStorageReadable(BlockPos3 pos, BlockPos3 playerFeet) {
        return isStorageReadable(pos, playerFeet, null);
    }

    public synchronized boolean isStorageReadable(BlockPos3 pos, BlockPos3 playerFeet, ItemKey item) {
        return pos != null && !pos.equals(disposalTank) && !restricted(noFetch, pos) && passesStorageFilter(pos, playerFeet, item);
    }

    private boolean passesStorageFilter(BlockPos3 pos, BlockPos3 playerFeet, ItemKey item) {
        return storageAccess(pos, playerFeet, item) == Access.ALLOWED;
    }

    private Access storageAccess(BlockPos3 pos, BlockPos3 feet, ItemKey item) {
        if (pos == null) return Access.UNKNOWN;
        if (!withinStorageArea(pos)) return Access.OUTSIDE_AREA;
        if (isManuallyBlocked(pos)) {
            return blacklist.contains(pos) || (chestPartners.containsKey(pos) && blacklist.contains(chestPartners.get(pos)))
                    ? Access.STORAGE_DENIED : Access.PROTECTED;
        }
        if (!WorldStation.isZeroWalkVirtualStorage(pos) && isolatedTestFile == null
                && ProductionLineStore.get().isBlockedFromPublicStorageFetch(pos, chestPartners.get(pos), item)) {
            return Access.LINE;
        }
        boolean listed = whitelist.contains(pos);
        boolean hasWhite = !whitelist.isEmpty() || whitelistCovered;
        if (evaluateStorageAccess(pos, feet, storageScanRadius, storageScanVerticalRadius, filterMode,
                listed, false, hasWhite, whitelistRespectsRange, hybridIncludeInRange,
                allowAe2WirelessInWhitelistMode)) return Access.ALLOWED;
        if (WorldStation.AE2_WIRELESS_POS.equals(pos)) return Access.WIRELESS_DISABLED;
        boolean needsMark = filterMode == StorageFilterMode.WHITELIST
                || (filterMode == StorageFilterMode.HYBRID && !hybridIncludeInRange && hasWhite);
        return needsMark && !listed ? Access.NOT_LISTED : Access.OUT_OF_RANGE;
    }

    /** 可读但禁止归仓的产线输出箱，统计库存时须按实际物品逐项核对。 */
    synchronized boolean hasRestrictedOutput(BlockPos3 pos) {
        if (isolatedTestFile != null || WorldStation.isZeroWalkVirtualStorage(pos)) return false;
        ProductionLineStore lines = ProductionLineStore.get();
        return lines.isBlockedFromPublicDeposit(pos) || lines.isBlockedFromPublicDeposit(chestPartners.get(pos));
    }

    /** 玩家明确指定目标时仍要遵守该位置的禁存设置。锅炉、机器等非仓储目标不套用箱子扫描范围。 */
    public synchronized boolean canPutDirectly(BlockPos3 pos) {
        return pos != null && !restricted(noDeposit, pos) && !isManuallyBlocked(pos) && !hasRestrictedOutput(pos);
    }

    public synchronized boolean isStorageWritable(BlockPos3 pos, BlockPos3 playerFeet) {
        return pos != null && !pos.equals(disposalTank) && !restricted(noDeposit, pos) && passesStorageFilter(pos, playerFeet, null) && !hasRestrictedOutput(pos);
    }

    /** 纯无头可测的存储访问规则求值器。 */
    public static boolean evaluateStorageAccess(BlockPos3 pos,
                                                BlockPos3 playerFeet,
                                                int radius,
                                                int verticalRadius,
                                                StorageFilterMode mode,
                                                boolean isWhitelisted,
                                                boolean isBlacklisted,
                                                boolean hasAnyWhitelistEntries,
                                                boolean whitelistRespectsRange,
                                                boolean hybridIncludeInRange,
                                                boolean allowAe2WirelessInWhitelistMode) {
        if (pos == null) return false;
        StorageFilterMode m = mode != null ? mode : StorageFilterMode.BLACKLIST;

        if (WorldStation.AE2_WIRELESS_POS.equals(pos)
                || WorldStation.isVirtualBackpackPos(pos)) {
            if (isBlacklisted) return false;
            if (WorldStation.AE2_WIRELESS_POS.equals(pos)
                    && m == StorageFilterMode.WHITELIST && !allowAe2WirelessInWhitelistMode) return false;
            return true;
        }

        boolean withinRange = isWithinStorageRange(pos, playerFeet, radius, verticalRadius);
        switch (m) {
            case BLACKLIST:
                return withinRange && !isBlacklisted;
            case WHITELIST:
                // [FIX-072]：黑名单永远拥有最高否决优先级（即便坐标位于白名单区域内，只要被拉黑也一律禁用）！
                return !isBlacklisted && isWhitelisted && (!whitelistRespectsRange || withinRange);
            case HYBRID:
                if (isBlacklisted) return false;
                if (isWhitelisted) {
                    return hybridIncludeInRange || !whitelistRespectsRange || withinRange;
                }
                if (hybridIncludeInRange) {
                    return withinRange;
                }
                return !hasAnyWhitelistEntries && withinRange;
            default:
                return withinRange && !isBlacklisted;
        }
    }

    /** 机器名单只看主机。工作区边界、禁用标记和专属产线保护还要逐一核对实际交互点。 */
    public synchronized boolean isStationPermitted(BlockPos3 pos, BlockPos3 playerFeet) {
        if (WorldStation.isZeroWalkVirtualStorage(pos)) return isStorageReadable(pos, playerFeet);
        return machineAccess(pos, playerFeet) == Access.ALLOWED;
    }

    private Access machineAccess(BlockPos3 pos, BlockPos3 feet) {
        Access veto = machineVeto(pos);
        if (veto != Access.ALLOWED) return veto;
        if (machineWhitelist.contains(pos)) return Access.ALLOWED;
        if (machineMode == MachineMode.WHITELIST) return Access.NOT_LISTED;
        if (machineMode == MachineMode.BLACKLIST) return Access.ALLOWED;
        boolean listed = whitelist.contains(pos);
        if (evaluateStationAccess(pos, feet, Math.max(storageScanRadius, RtsConfig.stationScanRadius),
                storageScanVerticalRadius, filterMode, listed, false, !whitelist.isEmpty() || whitelistCovered,
                whitelistRespectsRange, hybridIncludeInRange)) return Access.ALLOWED;
        return listed ? Access.OUT_OF_RANGE : Access.NOT_LISTED;
    }

    public synchronized boolean isMachinePartPermitted(BlockPos3 pos) {
        return machineVeto(pos) == Access.ALLOWED;
    }

    private Access machineVeto(BlockPos3 pos) {
        if (pos == null) return Access.UNKNOWN;
        if (!withinArea(pos, AreaScope.MACHINES)) return Access.OUTSIDE_AREA;
        if (machineBlacklist.contains(pos)) return Access.MACHINE_DENIED;
        if (machineMode == MachineMode.LINKED && blacklist.contains(pos)) return Access.STORAGE_DENIED;
        if (isolatedTestFile == null) {
            if (PassiveBlacklistStore.get().isBlacklisted(pos)) return Access.PROTECTED;
            if (ProductionLineStore.get().isBlockedFromPublicMachine(pos)) return Access.LINE;
        }
        return Access.ALLOWED;
    }

    /** 双边代理机器禁止绕过指定端口直接开机；单边外置 IO（仅进料或仅出料）允许未代理一侧直接操作机器。 */
    public boolean canOperateDirectly(WorldStation station) {
        if (!isPublicStationPermitted(station, null)) return false;
        if (isolatedTestFile != null) return true;
        ProductionLine proxy = ProductionLineStore.get().findSingleMachineProxy(station.pos);
        return proxy == null || proxy.inputPorts.isEmpty() || proxy.outputPorts.isEmpty();
    }

    public synchronized boolean isPublicStationPermitted(WorldStation st, BlockPos3 playerFeet) {
        return stationAccess(st, playerFeet) == Access.ALLOWED;
    }

    /** 管理页和规划器共用此判定，避免一边显示可用，另一边拒绝。 */
    public synchronized Access stationAccess(WorldStation st, BlockPos3 feet) {
        if (st == null || st.pos == null) return Access.UNKNOWN;
        // 禁止存、取的箱子仍可被发现并重新设置。取放另由 isStorageReadable/Writable 处理。
        if (st.type == StationType.STORAGE) return storageAccess(st.pos, feet, null);
        if (st.type == StationType.PRODUCTION_LINE) {
            for (ProductionLine line : ProductionLineStore.get().getAllLines()) {
                if (line.virtualStationMachineId().equals(st.machineId) && line.getAnchorPos().equals(st.pos)) {
                    return isLinePermitted(line) ? Access.ALLOWED : Access.LINE;
                }
            }
            return Access.LINE;
        }
        if (st.type == StationType.GT_MULTIBLOCK) {
            MultiblockBinding binding = bindings.get(st.pos);
            if (binding == null ? st.extraMachineIds.stream().anyMatch(id -> id.startsWith(MultiblockBinding.TAG))
                    : st.metaTileId != binding.controllerId() || !st.extraMachineIds.contains(MultiblockBinding.TAG + binding.encode()))
                return Access.ATTACHMENT;
            if (!portOwners.isEmpty()) {
                for (List<BlockPos3> ports : List.of(st.inputBuses, st.outputBuses, st.inputHatches, st.outputHatches))
                    for (BlockPos3 p : ports) if (ownedByOther(st.pos, p)) return Access.ATTACHMENT;
            }
        }
        Access result = machineAccess(st.pos, feet);
        if (result != Access.ALLOWED) return result;
        if (isolatedTestFile == null) {
            ProductionLine proxy = ProductionLineStore.get().findSingleMachineProxy(st.pos);
            if (proxy != null && !isLinePermitted(proxy)) return Access.LINE;
        }
        if (st.telemetryPos != null && !st.pos.equals(st.telemetryPos)
                && machineVeto(st.telemetryPos) != Access.ALLOWED) return Access.ATTACHMENT;
        if (st.type == StationType.TIC_CASTING_TABLE || st.type == StationType.TIC_CASTING_BASIN) {
            BlockPos3 controller = st.getLinkedSmelteryPos();
            BlockPos3 faucet = st.getLinkedFaucetPos();
            if (controller != null && machineVeto(controller) != Access.ALLOWED) return Access.ATTACHMENT;
            if (machineVeto(faucet != null ? faucet : st.pos.up()) != Access.ALLOWED) return Access.ATTACHMENT;
        }
        BlockPos3 maintenance = st.getMaintenanceHatchPos();
        if (maintenance != null && machineVeto(maintenance) != Access.ALLOWED) return Access.ATTACHMENT;
        for (BlockPos3 p : st.inputBuses) if (machineVeto(p) != Access.ALLOWED) return Access.ATTACHMENT;
        for (BlockPos3 p : st.outputBuses) if (machineVeto(p) != Access.ALLOWED) return Access.ATTACHMENT;
        for (BlockPos3 p : st.inputHatches) if (machineVeto(p) != Access.ALLOWED) return Access.ATTACHMENT;
        for (BlockPos3 p : st.outputHatches) if (machineVeto(p) != Access.ALLOWED) return Access.ATTACHMENT;
        return Access.ALLOWED;
    }

    /** 纯无头可测的全工位（含原版熔炉与机器）黑/白名单闭世界准入规则求值器（FIX-072）。 */
    public static boolean evaluateStationAccess(BlockPos3 pos,
                                                BlockPos3 playerFeet,
                                                int stationRadius,
                                                int verticalRadius,
                                                StorageFilterMode mode,
                                                boolean isWhitelisted,
                                                boolean isBlacklisted,
                                                boolean hasAnyWhitelistEntries,
                                                boolean whitelistRespectsRange,
                                                boolean hybridIncludeInRange) {
        if (pos == null || isBlacklisted) return false;
        StorageFilterMode m = mode != null ? mode : StorageFilterMode.BLACKLIST;
        switch (m) {
            case WHITELIST:
                return isWhitelisted && (!whitelistRespectsRange
                        || isWithinStorageRange(pos, playerFeet, stationRadius, verticalRadius));
            case HYBRID:
                if (isWhitelisted) {
                    return hybridIncludeInRange || !whitelistRespectsRange
                            || isWithinStorageRange(pos, playerFeet, stationRadius, verticalRadius);
                }
                if (hybridIncludeInRange || !hasAnyWhitelistEntries) {
                    return true;
                }
                return false;
            case BLACKLIST:
            default:
                return true;
        }
    }

    /** 检查相对于玩家脚部坐标 {@code playerFeet} 的水平/球形半径及可选垂直 Y 轴半径。 */
    public static boolean isWithinStorageRange(BlockPos3 pos, BlockPos3 playerFeet, int radius, int verticalRadius) {
        if (pos == null) return false;
        if (playerFeet == null) return true;
        int r = Math.max(1, radius);
        long dx = (long) pos.x - playerFeet.x;
        long dy = (long) pos.y - playerFeet.y;
        long dz = (long) pos.z - playerFeet.z;
        long rSq = (long) r * (long) r;
        if (verticalRadius > 0) {
            return (dx * dx + dz * dz) <= rSq && Math.abs(dy) <= verticalRadius;
        }
        return (dx * dx + dy * dy + dz * dz) <= rSq;
    }

    public synchronized String getStatusSummary() {
        return "mode=" + filterMode
                + ", radius=" + storageScanRadius
                + ", vRadius=" + storageScanVerticalRadius
                + ", wlRespectRange=" + whitelistRespectsRange
                + ", hybridInRange=" + hybridIncludeInRange
                + ", allowAe2InWl=" + allowAe2WirelessInWhitelistMode
                + ", workAreas=" + workAreas.size()
                + ", machineMode=" + machineMode
                + ", wlBlocks=" + whitelist.blocks.size()
                + ", wlRegions=" + whitelist.regions.size()
                + ", blBlocks=" + blacklist.blocks.size()
                + ", blRegions=" + blacklist.regions.size();
    }

    // -------------------------------------------------------------------------
    //  排式布局设备型号（供能设备 / 线缆 / 蒸汽管 / 排气孔 / 临时支撑块）
    // -------------------------------------------------------------------------

    public synchronized String getRowSupplyItem() { return rowSupplyItem == null ? "" : rowSupplyItem; }
    public synchronized String getRowCableItem() { return rowCableItem == null ? "" : rowCableItem; }
    public synchronized String getRowSteamPipeItem() { return rowSteamPipeItem == null ? "" : rowSteamPipeItem; }
    public synchronized String getRowSteamVentItem() { return rowSteamVentItem == null ? "" : rowSteamVentItem; }
    public synchronized String getRowSupportItem() {
        return rowSupportItem == null || rowSupportItem.trim().isEmpty() ? "minecraft:cobblestone" : rowSupportItem;
    }

    /** 建设选点/站位是否用「可达最近」路径规划（false = 旧的欧氏/规划顺序行为）。 */
    public synchronized boolean isReachPlacementEnabled() {
        return reachPlacement;
    }

    /** 切换「可达最近」路径规划并立即持久化（properties + storage_kv）。 */
    public synchronized void setReachPlacementEnabled(boolean on) {
        reachPlacement = on;
        saveCurrent();
    }

    /** 工作流工单执行档位：auto / on / off（不认识的值一律回退 auto）。 */
    public synchronized String getWorkflowMode() {
        return normalizeWorkflowMode(workflowMode);
    }

    /** 改工作流工单执行档位并立即持久化（properties + storage_kv）。 */
    public synchronized void setWorkflowMode(String mode) {
        workflowMode = normalizeWorkflowMode(mode);
        saveCurrent();
    }

    private static String normalizeWorkflowMode(String raw) {
        if (raw != null) {
            String s = raw.trim().toLowerCase(Locale.ROOT);
            if ("on".equals(s) || "off".equals(s) || "auto".equals(s)) return s;
        }
        return "auto";
    }

    /**
     * 改排式布局的设备型号并立即持久化（properties + storage_kv）。
     * 传 null 的字段保持原值；传空串 = 清掉该型号（不自动放）。
     */
    public synchronized void setRowLayoutItems(String supplyItem, String cableItem,
                                               String steamPipeItem, String steamVentItem, String supportItem) {
        if (supplyItem != null) rowSupplyItem = supplyItem.trim();
        if (cableItem != null) rowCableItem = cableItem.trim();
        if (steamPipeItem != null) rowSteamPipeItem = steamPipeItem.trim();
        if (steamVentItem != null) rowSteamVentItem = steamVentItem.trim();
        if (supportItem != null && !supportItem.trim().isEmpty()) rowSupportItem = supportItem.trim();
        saveCurrent();
    }

    // -------------------------------------------------------------------------
    //  持久化读写
    // -------------------------------------------------------------------------

    private void saveCurrent() {
        revision++;
        if (isolatedTestFile != null) {
            saveToFile(isolatedTestFile);
            return;
        }
        File f = resolveFile(loadedWorldKey, loadedDim);
        if (f != null) {
            saveToFile(f);
            saveKv(f);
        }
    }

    /** 把刚写出的 properties 文件镜像进 SQLite（storage_kv）。SQLite 是权威。 */
    private void saveKv(File f) {
        try {
            RtsDatabase db = RtsDatabase.get();
            if (db == null || f == null || !f.isFile()) return;
            Properties p = new Properties();
            try (InputStreamReader r = new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8)) {
                p.load(r);
            }
            db.tx(c -> {
                try (java.sql.PreparedStatement ps = c.prepareStatement("DELETE FROM storage_kv WHERE world_key = ? AND dim = ?")) {
                    ps.setString(1, loadedWorldKey);
                    ps.setInt(2, loadedDim);
                    ps.executeUpdate();
                }
                try (java.sql.PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO storage_kv (world_key, dim, key, value) VALUES (?,?,?,?)")) {
                    for (String k : p.stringPropertyNames()) {
                        ps.setString(1, loadedWorldKey);
                        ps.setInt(2, loadedDim);
                        ps.setString(3, k);
                        ps.setString(4, p.getProperty(k));
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                return null;
            });
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[StorageAccessConfig] SQLite mirror failed: {}", t.toString());
        }
    }

    /** 从 SQLite storage_kv 拉出该 world/dim 的配置并写到 properties 文件（供 loadFromFile 复用）。没有数据 → false。 */
    private boolean loadKvToFile(String worldKey, int dim, File f) {
        try {
            RtsDatabase db = RtsDatabase.get();
            if (db == null || f == null) return false;
            Properties p = new Properties();
            try (java.sql.PreparedStatement ps = db.connection().prepareStatement(
                    "SELECT key, value FROM storage_kv WHERE world_key = ? AND dim = ?")) {
                ps.setString(1, worldKey == null ? "" : worldKey);
                ps.setInt(2, dim);
                try (java.sql.ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) p.setProperty(rs.getString(1), rs.getString(2));
                }
            }
            if (p.isEmpty()) return false;
            File parent = f.getParentFile();
            if (parent != null && !parent.isDirectory()) parent.mkdirs();
            try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8)) {
                p.store(w, "GTNH-RTS storage config (from SQLite)");
            }
            return true;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[StorageAccessConfig] SQLite load failed: {}", t.toString());
            return false;
        }
    }

    private static File resolveFile(String worldKey, int dim) {
        if (worldKey == null || worldKey.isEmpty() || dim == Integer.MIN_VALUE) return null;
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null || mc.mcDataDir == null) return null;
            File dir = new File(new File(mc.mcDataDir, "config/gtnhrts"), "storage_filter");
            if (!dir.exists()) dir.mkdirs();
            return new File(dir, worldKey + "_d" + dim + ".properties");
        } catch (Throwable ignored) {
            return null;
        }
    }

    public synchronized void saveToFile(File file) {
        if (file == null) return;
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();

        Properties p = new Properties();
        p.setProperty("mode", filterMode.name());
        p.setProperty("machineMode", machineMode.name());
        bindings.forEach((pos, binding) -> p.setProperty("gtPorts." + MultiblockBinding.key(pos), binding.encode()));
        saveMarks(p, "machineWhitelist", "machineWhitelist", machineWhitelist);
        saveMarks(p, "machineBlacklist", "machineBlacklist", machineBlacklist);
        serializeRegions(p, "workArea", workAreas.stream().map(WorkArea::region).toList());
        for (int i = 0; i < workAreas.size(); i++) {
            WorkArea area = workAreas.get(i);
            p.setProperty("workArea." + i + ".scope", area.scope.name());
            p.setProperty("workArea." + i + ".enabled", Boolean.toString(area.enabled));
            p.setProperty("workArea." + i + ".facing", area.facingOrDefault().name());
        }
        p.setProperty("radius", Integer.toString(storageScanRadius));
        p.setProperty("verticalRadius", Integer.toString(storageScanVerticalRadius));
        p.setProperty("whitelistRespectsRange", Boolean.toString(whitelistRespectsRange));
        p.setProperty("hybridIncludeInRange", Boolean.toString(hybridIncludeInRange));
        p.setProperty("allowAe2WirelessInWhitelistMode", Boolean.toString(allowAe2WirelessInWhitelistMode));
        p.setProperty("row.supplyItem", getRowSupplyItem());
        p.setProperty("row.cableItem", getRowCableItem());
        p.setProperty("row.steamPipeItem", getRowSteamPipeItem());
        p.setProperty("row.steamVentItem", getRowSteamVentItem());
        p.setProperty("row.supportItem", getRowSupportItem());
        p.setProperty("placement.reach", Boolean.toString(reachPlacement));
        p.setProperty("workflow.mode", getWorkflowMode());
        if (whitelistCovered) p.setProperty("whitelistCovered", "true");
        saveMarks(p, "whitelist", "whitelistBlocks", whitelist);
        saveMarks(p, "blacklist", "blacklistBlocks", blacklist);
        p.setProperty("noFetch", serializePositions(noFetch));
        if (disposalTank != null) p.setProperty("disposalTank", serializePositions(Set.of(disposalTank)));
        p.setProperty("noDeposit", serializePositions(noDeposit));

        try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
            p.store(w, "GTNH-RTS Adjustable Storage Range & Whitelist/Blacklist/Hybrid Config");
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[StorageAccessConfig] Save failed: {}", t.toString());
        }
    }

    public synchronized void loadFromFile(File file) {
        if (file == null || !file.isFile()) return;
        Properties p = new Properties();
        try (InputStreamReader r = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            p.load(r);
            filterMode = StorageFilterMode.fromString(p.getProperty("mode", RtsConfig.defaultStorageFilterMode));
            try {
                machineMode = MachineMode.valueOf(p.getProperty("machineMode", "LINKED"));
            } catch (IllegalArgumentException invalid) {
                machineMode = MachineMode.LINKED;
            }
            for (String key : p.stringPropertyNames()) {
                if (!key.startsWith("gtPorts.")) continue;
                try {
                    replaceBinding(MultiblockBinding.position(key.substring(8)), MultiblockBinding.decode(p.getProperty(key)));
                } catch (IllegalArgumentException ignored) {
                    // 单条损坏的配置不能影响其它工作区规则。
                }
            }
            loadMarks(p, "machineWhitelist", "machineWhitelist", machineWhitelist, RtsI18n.zhEn("机器白名单", "Allowed machines"));
            loadMarks(p, "machineBlacklist", "machineBlacklist", machineBlacklist, RtsI18n.zhEn("机器黑名单", "Blocked machines"));
            for (var region : machineBlacklist.regions) machineWhitelist.erase(region);
            for (BlockPos3 pos : machineBlacklist.blocks) machineWhitelist.erase(pos);
            workAreas.clear();
            int count = Math.min(p.size(), parseInt(p.getProperty("workAreaCount"), 0));
            for (int i = 0; i < count; i++) {
                String prefix = "workArea." + i;
                var region = parseRegion(p, prefix, RtsI18n.zhEn("工作区", "Work area"));
                if (region == null) continue;
                AreaScope scope;
                try {
                    scope = AreaScope.valueOf(p.getProperty(prefix + ".scope", "BOTH"));
                } catch (IllegalArgumentException invalid) {
                    scope = AreaScope.BOTH;
                }
                net.minecraftforge.common.util.ForgeDirection facing = WorkArea.DEFAULT_FACING;
                try {
                    net.minecraftforge.common.util.ForgeDirection parsedFacing =
                            net.minecraftforge.common.util.ForgeDirection.valueOf(
                                    p.getProperty(prefix + ".facing", WorkArea.DEFAULT_FACING.name()).toUpperCase(Locale.ROOT));
                    if (parsedFacing != net.minecraftforge.common.util.ForgeDirection.UNKNOWN) facing = parsedFacing;
                } catch (IllegalArgumentException invalid) {
                    facing = WorkArea.DEFAULT_FACING;
                }
                workAreas.add(new WorkArea(region, scope,
                        Boolean.parseBoolean(p.getProperty(prefix + ".enabled", "true")), facing));
            }
            storageScanRadius = Math.max(4, Math.min(256,
                    parseInt(p.getProperty("radius"), RtsConfig.storageScanRadius)));
            storageScanVerticalRadius = Math.max(0, Math.min(128,
                    parseInt(p.getProperty("verticalRadius"), RtsConfig.storageScanVerticalRadius)));
            whitelistRespectsRange = Boolean.parseBoolean(p.getProperty("whitelistRespectsRange", "true"));
            hybridIncludeInRange = Boolean.parseBoolean(p.getProperty("hybridIncludeInRange", "false"));
            allowAe2WirelessInWhitelistMode = Boolean.parseBoolean(
                    p.getProperty("allowAe2WirelessInWhitelistMode", "true"));
            rowSupplyItem = p.getProperty("row.supplyItem", "").trim();
            rowCableItem = p.getProperty("row.cableItem", "").trim();
            rowSteamPipeItem = p.getProperty("row.steamPipeItem", "").trim();
            rowSteamVentItem = p.getProperty("row.steamVentItem", "").trim();
            String savedSupport = p.getProperty("row.supportItem", "").trim();
            rowSupportItem = savedSupport.isEmpty() ? "minecraft:cobblestone" : savedSupport;
            reachPlacement = Boolean.parseBoolean(p.getProperty("placement.reach", "true"));
            workflowMode = normalizeWorkflowMode(p.getProperty("workflow.mode", "auto"));

            loadMarks(p, "whitelist", "whitelistBlocks", whitelist, RtsI18n.zhEn("白名单仓储区", "Whitelist Storage Zone"));
            loadMarks(p, "blacklist", "blacklistBlocks", blacklist, RtsI18n.zhEn("黑名单仓储区", "Blacklist Storage Zone"));
            noFetch.clear();
            noDeposit.clear();
            parsePositions(p.getProperty("noFetch", ""), noFetch);
            parsePositions(p.getProperty("noDeposit", ""), noDeposit);
            Set<BlockPos3> bound = new LinkedHashSet<>();
            parsePositions(p.getProperty("disposalTank", ""), bound);
            disposalTank = bound.stream().findFirst().orElse(null);

            // 旧文件没有操作顺序，按原来的黑名单优先规则消除交集，只在下次编辑时写回。
            boolean hadWhitelist = !whitelist.isEmpty() || Boolean.parseBoolean(p.getProperty("whitelistCovered"));
            for (PassiveBlacklistStore.Region region : blacklist.regions) whitelist.erase(region);
            for (BlockPos3 pos : blacklist.blocks) whitelist.erase(pos);
            whitelistCovered = hadWhitelist && whitelist.isEmpty();
            revision++;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[StorageAccessConfig] Load failed: {}", t.toString());
        }
    }

    private static String labelKey(String prefix, BlockPos3 pos) {
        return prefix + "Label." + pos.x + "," + pos.y + "," + pos.z;
    }

    // 机器与仓储沿用各自旧版单点键，名称按坐标保存，不依赖列表顺序。
    private static void saveMarks(Properties p, String prefix, String blockKey, StorageMarks marks) {
        p.setProperty(blockKey, serializePositions(marks.blocks));
        marks.labels.forEach((pos, name) -> p.setProperty(labelKey(prefix, pos), name));
        serializeRegions(p, prefix + "Region", marks.regions);
    }

    private static void loadMarks(Properties p, String prefix, String blockKey, StorageMarks marks, String defaultName) {
        marks.clear();
        parsePositions(p.getProperty(blockKey, ""), marks.blocks);
        for (BlockPos3 pos : marks.blocks) {
            String name = p.getProperty(labelKey(prefix, pos));
            if (name != null && !name.isBlank()) marks.labels.put(pos, name);
        }
        parseRegions(p, prefix + "Region", marks.regions, defaultName);
    }

    private static String serializePositions(Set<BlockPos3> set) {
        StringBuilder sb = new StringBuilder();
        for (BlockPos3 pos : set) {
            if (sb.length() > 0) sb.append(';');
            sb.append(pos.x).append(',').append(pos.y).append(',').append(pos.z);
        }
        return sb.toString();
    }

    private static void parsePositions(String raw, Set<BlockPos3> out) {
        if (raw == null || raw.trim().isEmpty()) return;
        for (String tok : raw.trim().split(";")) {
            String[] xyz = tok.split(",");
            if (xyz.length == 3) {
                try {
                    out.add(new BlockPos3(
                            Integer.parseInt(xyz[0].trim()),
                            Integer.parseInt(xyz[1].trim()),
                            Integer.parseInt(xyz[2].trim())));
                } catch (NumberFormatException ignored) {}
            }
        }
    }

    private static void serializeRegions(Properties p, String prefix, List<PassiveBlacklistStore.Region> list) {
        p.setProperty(prefix + "Count", Integer.toString(list.size()));
        for (int i = 0; i < list.size(); i++) {
            PassiveBlacklistStore.Region r = list.get(i);
            p.setProperty(prefix + "." + i + ".label", r.label);
            p.setProperty(prefix + "." + i + ".box",
                    r.minX + "," + r.minY + "," + r.minZ + "," + r.maxX + "," + r.maxY + "," + r.maxZ);
        }
    }

    private static void parseRegions(Properties p, String prefix, List<PassiveBlacklistStore.Region> out, String defLabel) {
        int count = Math.min(p.size(), parseInt(p.getProperty(prefix + "Count"), 0));
        for (int i = 0; i < count; i++) {
            var region = parseRegion(p, prefix + "." + i, defLabel);
            if (region != null) out.add(region);
        }
    }

    private static PassiveBlacklistStore.Region parseRegion(Properties p, String prefix, String defLabel) {
        String[] c = p.getProperty(prefix + ".box", "").trim().split(",");
        if (c.length != 6) return null;
        try {
            return new PassiveBlacklistStore.Region(p.getProperty(prefix + ".label", defLabel),
                    Integer.parseInt(c[0].trim()), Integer.parseInt(c[1].trim()), Integer.parseInt(c[2].trim()),
                    Integer.parseInt(c[3].trim()), Integer.parseInt(c[4].trim()), Integer.parseInt(c[5].trim()));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static int parseInt(String raw, int fallback) {
        if (raw == null || raw.trim().isEmpty()) return fallback;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }
}
