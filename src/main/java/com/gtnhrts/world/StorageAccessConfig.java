package com.gtnhrts.world;

import com.gtnhrts.navigation.FlightZone;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.recipe.ItemKey;
import cpw.mods.fml.common.Loader;
import net.minecraft.client.Minecraft;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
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
    public record RemovedArea(PassiveBlacklistStore.Region region, boolean storage, boolean enabled,
                              boolean allowFetch, boolean allowDeposit) {
        RemovedArea withRegion(PassiveBlacklistStore.Region box) {
            return new RemovedArea(box, storage, enabled, allowFetch, allowDeposit);
        }
    }

    public record WorkArea(PassiveBlacklistStore.Region region, AreaScope scope, boolean enabled) {}

    /** 旧存档默认沿用原先的共同名单。切成独立模式后，仓储的标记不再改变机器权限。 */
    public enum MachineMode { LINKED, BLACKLIST, WHITELIST }
    public enum MachineRule { DEFAULT, WHITELIST, BLACKLIST }

    public enum Access {
        ALLOWED, OUTSIDE_AREA, MACHINE_DENIED, STORAGE_DENIED, PROTECTED, NOT_LISTED,
        OUT_OF_RANGE, ATTACHMENT, LINE, TRANSFER_DISABLED, WIRELESS_DISABLED, UNKNOWN
    }

    private final List<WorkArea> workAreas = new ArrayList<>();
    // 禁飞区只影响自动移动，和设备权限、仓库可见性彼此独立。后台寻路始终读取不可变列表。
    private volatile List<FlightZone> flightZones = List.of();
    private final Map<BlockPos3, MultiblockBinding> bindings = new HashMap<>();
    private final Map<BlockPos3, Set<BlockPos3>> portOwners = new HashMap<>();
    private MachineMode machineMode = MachineMode.LINKED;
    // 用户移除的坐标独立于历史名单，恢复不会自动赋予原来没有的权限。
    private final RemovedMarks removedMachines = new RemovedMarks(false);
    private final RemovedMarks removedStorage = new RemovedMarks(true);
    private WorkChunks workChunks = WorkChunks.following(WorkRange.DEFAULT);
    // 未安装领地模组时，继续遵守旧存档自定义的附近扫描半径。
    private int workRadius = legacyMachineRadius();
    private final StorageMarks machineWhitelist = new StorageMarks();
    private final StorageMarks machineBlacklist = new StorageMarks();

    private static final StorageAccessConfig INSTANCE = new StorageAccessConfig();

    private final StorageMarks whitelist = new StorageMarks();
    private final StorageMarks blacklist = new StorageMarks();
    private boolean whitelistCovered;
    // 旧档没有此键时继续按原模式推断。新开关只限制普通仓储，不重写 LINKED 机器的模式。
    private Boolean onlyListedOverride;
    private record LinkedAllowList(StorageMarks marks, boolean covered) {}
    private LinkedAllowList linkedAllowList;
    private boolean linkedMachineListDisabled;
    private final Map<BlockPos3, BlockPos3> chestPartners = new HashMap<>();
    private final Set<BlockPos3> noFetch = new LinkedHashSet<>();
    private BlockPos3 disposalTank;
    private final Set<BlockPos3> noDeposit = new LinkedHashSet<>();
    private static final String PRIORITY_PREFIX = "depositPriority.";
    private final Map<BlockPos3, Integer> depositPriorities = new HashMap<>();

    private StorageFilterMode filterMode = StorageFilterMode.BLACKLIST;
    private int storageScanRadius = Math.max(4, Math.min(256, RtsConfig.storageScanRadius));
    private int storageScanVerticalRadius = Math.max(0, Math.min(128, RtsConfig.storageScanVerticalRadius));
    private boolean whitelistRespectsRange = true;
    private boolean hybridIncludeInRange = false;
    private boolean allowAe2WirelessInWhitelistMode = true;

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

    /** 客户端完成模组发现后确定一次范围策略。没有答复和没有安装是两个不同的状态。 */
    public void initializeWorkRange() {
        initializeWorkRange(Loader.isModLoaded("serverutilities"));
    }

    synchronized void initializeWorkRange(boolean serverUtilitiesInstalled) {
        if (workChunks.usesClaims() == serverUtilitiesInstalled) return;
        workChunks = WorkChunks.forSession(workRange(), serverUtilitiesInstalled);
        revision++;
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
        if (f != null && f.isFile()) {
            loadFromFile(f);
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
        flightZones = List.of();
        removedMachines.clear();
        removedStorage.clear();
        workChunks = WorkChunks.forSession(WorkRange.DEFAULT, workChunks.usesClaims());
        workRadius = legacyMachineRadius();
        machineMode = MachineMode.LINKED;
        bindings.clear();
        portOwners.clear();
        machineWhitelist.clear();
        machineBlacklist.clear();
        chestPartners.clear();
        noFetch.clear();
        noDeposit.clear();
        depositPriorities.clear();
        disposalTank = null;
        whitelist.clear();
        blacklist.clear();
        whitelistCovered = false;
        onlyListedOverride = null;
        linkedAllowList = null;
        linkedMachineListDisabled = false;
        filterMode = StorageFilterMode.BLACKLIST;
        storageScanRadius = Math.max(4, Math.min(256, RtsConfig.storageScanRadius));
        storageScanVerticalRadius = Math.max(0, Math.min(128, RtsConfig.storageScanVerticalRadius));
        whitelistRespectsRange = true;
        hybridIncludeInRange = false;
        allowAe2WirelessInWhitelistMode = true;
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

    private boolean memoryOnly() {
        // 无客户端时可以为临时检查指定一个世界名，但没有存档目录可写入。
        return isolatedTestFile == null && (loadedWorldKey.isEmpty() || Minecraft.getMinecraft() == null);
    }

    public List<FlightZone> flightZones() { return flightZones; }

    public synchronized boolean changeFlightZone(FlightZone original, FlightZone replacement) {
        ensureLoadedCurrent();
        var before = flightZones;
        var updated = new ArrayList<>(before);
        int i = original == null ? updated.size() : updated.indexOf(original);
        if (i < 0 || (original == null && replacement == null)) return false;
        if (original != null) updated.remove(i);
        if (replacement != null) {
            if (replacement.floor() < 0 || replacement.top() > 255 || replacement.height() < 1
                    || replacement.minX() > replacement.maxX() || replacement.minZ() > replacement.maxZ()
                    || updated.stream().anyMatch(replacement::sameBox)) return false;
            updated.add(i, replacement);
        }
        flightZones = List.copyOf(updated);
        if (memoryOnly() || saveCurrent()) return true;
        flightZones = before;
        return false;
    }

    public synchronized List<WorkArea> getWorkAreas() { return List.copyOf(workAreas); }

    public synchronized boolean addWorkArea(String name, AreaScope scope, BlockPos3 first, BlockPos3 last) {
        if (scope == null || first == null || last == null) return false;
        ensureLoadedCurrent();
        String label = name == null || name.isBlank() ? RtsI18n.zhEn("工作区", "Work area") : name.trim();
        var box = new PassiveBlacklistStore.Region(label, first.x, first.y, first.z, last.x, last.y, last.z);
        if (duplicateArea(box, scope, null)) return false;
        workAreas.add(new WorkArea(box, scope, true));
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
        ensureLoadedCurrent();
        int index = workAreas.indexOf(original);
        if (index < 0 || scope == null || duplicateArea(original.region, scope, original)) return false;
        workAreas.set(index, new WorkArea(original.region, scope, enabled));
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

    synchronized boolean inDesignatedStorageArea(BlockPos3 pos) {
        for (WorkArea area : workAreas) {
            if (area.enabled && area.scope != AreaScope.MACHINES && area.region.contains(pos)) return true;
        }
        return false;
    }

    public synchronized Map<BlockPos3, MultiblockBinding> bindings() { return Map.copyOf(bindings); }
    public synchronized MultiblockBinding binding(BlockPos3 controller) { return bindings.get(controller); }

    public synchronized int otherBindingCount(BlockPos3 controller, BlockPos3 port) {
        var owners = portOwners.get(port);
        return owners == null ? 0 : owners.size() - (owners.contains(controller) ? 1 : 0);
    }

    public synchronized Set<BlockPos3> boundControllers(BlockPos3 port) {
        return Set.copyOf(portOwners.getOrDefault(port, java.util.Collections.emptySet()));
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

    /** 一次多联点选全部核对后才提交，避免后面的仓室冲突留下半套绑定。 */
    public synchronized boolean setBindings(Map<BlockPos3, MultiblockBinding> updates) {
        ensureLoadedCurrent();
        var owners = new HashMap<BlockPos3, MultiblockBinding.Port>();
        var next = new HashMap<>(bindings);
        updates.forEach((controller, binding) -> {
            if (binding == null) next.remove(controller);
            else next.put(controller, binding);
        });
        for (var entry : next.entrySet()) {
            var ports = entry.getValue().ports();
            if (ports.containsKey(entry.getKey())) return false;
            for (var port : ports.entrySet()) {
                if (updates.containsKey(entry.getKey()) && !isMachinePartPermitted(port.getKey(), entry.getKey())) return false;
                var other = owners.putIfAbsent(port.getKey(), port.getValue());
                if (other != null && !other.equals(port.getValue())) return false;
            }
        }
        for (var pos : updates.keySet()) replaceBinding(pos, null);
        updates.forEach(this::replaceBinding);
        saveCurrent();
        return true;
    }

    /** 先核对整组控制器和仓室。执行延后期间，拆机、换仓或再次修改都不能覆盖原配置。 */
    public boolean applyCheckedBindings(Map<BlockPos3, MultiblockBinding.Change> changes) {
        if (changes.isEmpty()) return true;
        var mc = isolatedTestFile == null ? Minecraft.getMinecraft() : null;
        if (isolatedTestFile == null && (mc == null || mc.theWorld == null || mc.thePlayer == null)) return false;
        var updates = new HashMap<BlockPos3, MultiblockBinding>();
        synchronized (this) {
            ensureLoadedCurrent();
            for (var entry : changes.entrySet()) {
                var pos = entry.getKey();
                var edit = entry.getValue();
                if (!java.util.Objects.equals(edit.before(), bindings.get(pos))) return false;
                var binding = edit.after();
                if (binding != null && mc != null) {
                    var live = GtMachineInspector.portChoices(mc.theWorld, pos);
                    if (live == null || live.id() != binding.controllerId()
                            || !live.ports().entrySet().containsAll(binding.ports().entrySet())) return false;
                }
                updates.put(pos, binding);
            }
            if (!setBindings(updates)) return false;
        }
        if (mc != null) {
            var feet = com.gtnhrts.navigation.control.InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            for (var pos : updates.keySet()) StationRegistry.get().refreshController(mc.theWorld, pos, feet);
            com.gtnhrts.client.lifecycle.ClientWarmupManager.get().requestStationScan(mc);
        }
        return true;
    }

    public synchronized boolean setBinding(BlockPos3 controller, MultiblockBinding binding) {
        ensureLoadedCurrent();
        if (binding != null && !binding.ports().keySet().stream().allMatch(p -> isMachinePartPermitted(p, controller))) return false;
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
        // 尚未绑定世界的旧名单编辑器只维护内存，此时没有存档文件可写。
        if (marks == whitelist && !memoryOnly()) {
            if (pos == null ? !marks.regions.contains(region) : !marks.blocks.contains(pos)) return false;
            return editStorageList(() -> {
                if (pos != null) marks.removeSingle(pos);
                else marks.regions.remove(region);
            });
        }
        if (pos != null) {
            if (!marks.removeSingle(pos)) return false;
        } else if (!marks.regions.remove(region)) {
            return false;
        }
        saveCurrent();
        return true;
    }

    public synchronized boolean hasWhitelistBlocks() {
        return !machineWhitelist.blocks.isEmpty() || !whitelist.blocks.isEmpty();
    }

    /** 仅清理已拆除的显式白名单，保留原框、黑名单和存取限制。同批只保存一次。 */
    synchronized Set<BlockPos3> reconcileWhitelist(Function<BlockPos3, StorageMarks.Presence> probe) {
        if (!hasWhitelistBlocks()) return Set.of();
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

    /** 只追加明确选中的未列名设备。既不擦除旧禁用规则，也不为将来放置的方块画框。 */
    public synchronized int allowUnlisted(List<WorldStation> stations, BlockPos3 feet) {
        ensureLoadedCurrent();
        Set<BlockPos3> machines = new LinkedHashSet<>(), boxes = new LinkedHashSet<>();
        int accepted = 0;
        for (var st : stations) {
            if (st == null || st.naturalWater || stationAccess(st, feet) != Access.NOT_LISTED) continue;
            var pos = st.pos;
            if (st.type == StationType.STORAGE) {
                var partner = chestPartners.get(pos);
                if (!inStorageRange(pos, feet) || isManuallyBlocked(pos)
                        || boxes.contains(pos) || boxes.contains(partner)) continue;
                if (!whitelist.contains(pos)) boxes.add(pos);
                if (partner != null && !whitelist.contains(partner)) boxes.add(partner);
            } else {
                if (WorldStation.isZeroWalkVirtualStorage(pos) || machineAccess(pos, feet) != Access.NOT_LISTED
                        || !machines.add(pos)) continue;
            }
            accepted++;
        }
        if (accepted == 0) return 0;
        machineWhitelist.blocks.addAll(machines);
        if (boxes.isEmpty() ? saveCurrent() : editStorageList(() -> whitelist.blocks.addAll(boxes))) return accepted;
        machineWhitelist.blocks.removeAll(machines);
        return 0;
    }

    public synchronized WorkRange workRange() {
        return workChunks.followRange();
    }

    public synchronized WorkChunks workChunks() { return workChunks; }

    /** 锁定范围只在本轮生产期间有效。保留玩家的筛选规则，自动重算和队列顺延不改变中心。 */
    public synchronized void beginProductionRange(BlockPos3 start) {
        ensureLoadedCurrent();
        updateProductionRange(workChunks.duringProduction(start));
    }

    public synchronized void endProductionRange() {
        updateProductionRange(workChunks.afterProduction());
    }

    private void updateProductionRange(WorkChunks next) {
        if (next == workChunks) return;
        workChunks = next;
        revision++;
    }

    /** 换世界、换维度或范围已更新后，旧答复不得覆盖现有快照。 */
    public synchronized boolean updateClaims(WorkChunks expected, Set<WorkChunks.Cell> cells) {
        if (expected != workChunks || !workChunks.usesClaims()) return false;
        WorkChunks next = workChunks.withClaims(cells);
        if (next == workChunks) return false;
        workChunks = next;
        revision++;
        return true;
    }

    private static int legacyMachineRadius() {
        return RtsConfig.stationScanRadius == RtsConfig.DEFAULT_SCAN_RADIUS ? 0 : RtsConfig.stationScanRadius;
    }

    public synchronized void setWorkRange(WorkRange range) {
        ensureLoadedCurrent();
        if (workChunks.usesClaims()) return;
        workChunks = workChunks.resized(range);
        workRadius = 0;
        storageScanRadius = RtsConfig.DEFAULT_SCAN_RADIUS;
        saveCurrent();
    }

    public synchronized boolean inMachineRange(BlockPos3 pos, BlockPos3 feet) {
        return workChunks.contains(feet, pos)
                && (workChunks.usesClaims() || workRadius <= 0 || isWithinStorageRange(pos, workChunks.center(feet), workRadius, 0));
    }

    /** 自动盘点只遍历本次扫描的区块。旧存档对指定远端容器的单独授权不扩张扫描范围。 */
    public synchronized boolean inStorageRange(BlockPos3 pos, BlockPos3 center) {
        if (WorldStation.isZeroWalkVirtualStorage(pos)) return true;
        BlockPos3 partner = chestPartners.get(pos);
        return workChunks.contains(center, pos) && (partner == null || workChunks.contains(center, partner));
    }

    /** 派工前核对整条路线，防止投完原料才发现收货端在范围外。已派工的回收和端口保护独立于玩家走位。 */
    synchronized boolean inLineRange(ProductionLine line, BlockPos3 center) {
        if (center == null && !workChunks.usesClaims()) return true;
        for (var input : line.inputPorts) if (!inStorageRange(input.pos, center)) return false;
        for (var output : line.outputPorts) if (!inStorageRange(output.pos, center)) return false;
        return true;
    }

    public synchronized int stationRadius() {
        return workRadius > 0 ? workRadius : RtsConfig.stationScanRadius;
    }

    public synchronized void setWorkRadius(int radius) {
        ensureLoadedCurrent();
        storageScanRadius = workRadius = Math.max(8, Math.min(256, radius));
        storageScanVerticalRadius = 0;
        saveCurrent();
    }

    public synchronized boolean isRemovedHere(BlockPos3 pos, boolean storage) {
        return removed(pos, storage) || (storage
                ? blacklist.contains(pos) || blacklist.contains(chestPartners.get(pos)) : machineBlacklist.contains(pos));
    }

    public synchronized boolean removed(BlockPos3 pos, boolean storage) {
        if (pos == null) return false;
        if (!storage) return removedMachines.blocksMachine(pos);
        var partner = chestPartners.get(pos);
        return removedStorage.blocks.contains(pos) || removedStorage.blocks.contains(partner)
                || areaDenied(pos, true) && areaDenied(pos, false);
    }

    private boolean areaDenied(BlockPos3 pos, boolean fetch) {
        var partner = chestPartners.get(pos);
        return removedStorage.denies(pos, partner, fetch) || removedMachines.denies(pos, partner, fetch);
    }

    public synchronized Set<BlockPos3> removedPositions(boolean storage) {
        return Set.copyOf((storage ? removedStorage : removedMachines).blocks);
    }

    public synchronized List<PassiveBlacklistStore.Region> removedAreas(boolean storage) {
        return (storage ? removedStorage : removedMachines).areas.stream().map(RemovedArea::region).toList();
    }

    public synchronized List<RemovedArea> removedAreaRules() {
        var result = new ArrayList<>(removedMachines.areas);
        result.addAll(removedStorage.areas);
        return List.copyOf(result);
    }

    public synchronized boolean updateRemovedArea(RemovedArea area, boolean enabled, boolean fetch, boolean deposit) {
        return replaceRemovedArea(area, new RemovedArea(area.region, area.storage, enabled, fetch, deposit));
    }

    public synchronized boolean renameRemovedArea(RemovedArea area, String name) {
        if (name == null || name.isBlank()) return false;
        var r = area.region;
        return replaceRemovedArea(area, area.withRegion(new PassiveBlacklistStore.Region(name,
                r.minX, r.minY, r.minZ, r.maxX, r.maxY, r.maxZ)));
    }

    public synchronized boolean deleteRemovedArea(RemovedArea area) {
        return replaceRemovedArea(area, null);
    }

    private boolean replaceRemovedArea(RemovedArea area, RemovedArea replacement) {
        ensureLoadedCurrent();
        var areas = (area.storage ? removedStorage : removedMachines).areas;
        int index = areas.indexOf(area);
        if (index < 0) return false;
        if (replacement == null) areas.remove(index);
        else areas.set(index, replacement);
        if (saveCurrent()) return true;
        if (replacement == null) areas.add(index, area);
        else areas.set(index, area);
        return false;
    }

    /** 一次多选只写一次文件。大箱子的两半一并记住，即使重登后尚未重新配对也不会漏掉。 */
    public synchronized void setRemoved(java.util.Collection<BlockPos3> positions, boolean storage, boolean removed) {
        ensureLoadedCurrent();
        RemovedMarks marks = storage ? removedStorage : removedMachines;
        Set<BlockPos3> unique = new LinkedHashSet<>();
        Set<BlockPos3> restoreLegacy = new LinkedHashSet<>();
        for (var pos : positions) {
            if (pos == null || WorldStation.isVirtualBackpackPos(pos)) continue;
            var other = storage ? chestPartners.get(pos) : null;
            // 一次恢复只解开一层。双箱任一半的新移除标记都不能顺带解除另一半的旧保护。
            var target = !removed && !marks.covers(pos) && !marks.covers(other) && !removed(pos, storage)
                    ? restoreLegacy : unique;
            target.add(pos);
            if (other != null) target.add(other);
        }
        for (var pos : unique) {
            if (!removed) marks.erase(pos);
            else marks.blocks.add(pos);
        }
        var legacy = storage ? blacklist : machineBlacklist;
        for (var pos : restoreLegacy) legacy.erase(pos);
        if (!unique.isEmpty() || !restoreLegacy.isEmpty()) saveCurrent();
    }

    public synchronized void setRemovedArea(PassiveBlacklistStore.Region area, boolean storage, boolean removed) {
        ensureLoadedCurrent();
        RemovedMarks marks = storage ? removedStorage : removedMachines;
        if (removed) marks.paint(area);
        else marks.erase(area);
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

    private boolean requiresList(StorageMarks marks, boolean covered) {
        return filterMode == StorageFilterMode.WHITELIST
                || filterMode == StorageFilterMode.HYBRID && !hybridIncludeInRange && (covered || !marks.isEmpty());
    }

    public synchronized boolean onlyListedStorage() {
        return onlyListedOverride != null ? onlyListedOverride : requiresList(whitelist, whitelistCovered);
    }

    public synchronized boolean linkedMachinesOnlyListed() {
        return machineMode == MachineMode.LINKED && !linkedMachineListDisabled && (linkedAllowList == null
                ? requiresList(whitelist, whitelistCovered) : requiresList(linkedAllowList.marks(), linkedAllowList.covered()));
    }

    /** 只有未曾独立设置仓储开关的旧联动策略，才可提示玩家同时恢复两类设备。 */
    public synchronized boolean sharedDeviceRestriction() {
        return onlyListedOverride == null && onlyListedStorage() && linkedMachinesOnlyListed();
    }

    /** 仅放开机器的允许名单，联动模式下的仓储黑名单仍会通过 machineVeto 生效。 */
    public synchronized boolean restoreMachineRestriction() {
        ensureLoadedCurrent();
        if (sharedDeviceRestriction()) return false;
        MachineMode old = machineMode;
        boolean previouslyDisabled = linkedMachineListDisabled;
        if (machineMode == MachineMode.WHITELIST) machineMode = MachineMode.BLACKLIST;
        else if (linkedMachinesOnlyListed()) linkedMachineListDisabled = true;
        else return false;
        if (saveCurrent()) return true;
        machineMode = old;
        linkedMachineListDisabled = previouslyDisabled;
        return false;
    }

    public synchronized boolean setOnlyListedStorage(boolean enabled) {
        ensureLoadedCurrent();
        Boolean old = onlyListedOverride;
        onlyListedOverride = enabled;
        if (saveCurrent()) return true;
        onlyListedOverride = old;
        return false;
    }

    /** 单独指定仓储时不解除任何黑名单、区域排除、方向限制或产线保护。 */
    public synchronized boolean setStorageListed(BlockPos3 pos, boolean listed) {
        if (pos == null || WorldStation.isZeroWalkVirtualStorage(pos)) return false;
        ensureLoadedCurrent();
        if (listed && isManuallyBlocked(pos)) return false;
        var parts = storageParts(List.of(pos));
        return editStorageList(() -> {
            for (var part : parts) {
                if (!listed) whitelist.erase(part);
                else if (!whitelist.contains(part)) whitelist.blocks.add(part);
            }
        });
    }

    private static void copyMarks(StorageMarks from, StorageMarks to) {
        to.clear();
        to.blocks.addAll(from.blocks);
        to.labels.putAll(from.labels);
        to.regions.addAll(from.regions);
    }

    /** 仅第一次分开编辑旧联动名单时留存原机器授权。后续仓储增删不改变旧机器的准入。 */
    private boolean editStorageList(Runnable edit) {
        var original = new StorageMarks();
        copyMarks(whitelist, original);
        var previousLink = linkedAllowList;
        var previousOverride = onlyListedOverride;
        boolean covered = whitelistCovered;
        if (linkedAllowList == null && machineMode == MachineMode.LINKED && filterMode != StorageFilterMode.BLACKLIST)
            linkedAllowList = new LinkedAllowList(original, covered);
        boolean wasLimited = onlyListedStorage();
        edit.run();
        whitelistCovered = (covered || !original.isEmpty()) && whitelist.isEmpty();
        if (onlyListedStorage() != wasLimited) onlyListedOverride = wasLimited;
        if (saveCurrent()) return true;
        copyMarks(original, whitelist);
        linkedAllowList = previousLink;
        onlyListedOverride = previousOverride;
        whitelistCovered = covered;
        return false;
    }

    public synchronized void setFilterMode(StorageFilterMode mode) {
        ensureLoadedCurrent();
        this.filterMode = mode != null ? mode : StorageFilterMode.BLACKLIST;
        onlyListedOverride = null;
        linkedAllowList = null;
        linkedMachineListDisabled = false;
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

    /** 工作区对整只容器改名单。操作双箱时，两半一起生效，不改变移除、产线或单向存取规则。 */
    public synchronized void markStorage(BlockPos3 pos, boolean allowed) {
        if (pos == null || WorldStation.isZeroWalkVirtualStorage(pos)) return;
        ensureLoadedCurrent();
        var marks = allowed ? whitelist : blacklist;
        boolean hadWhitelist = !whitelist.isEmpty();
        BlockPos3 other = chestPartners.get(pos);
        for (var part : other == null ? List.of(pos) : List.of(pos, other)) {
            opposite(marks).erase(part);
            if (!marks.contains(part)) marks.blocks.add(part);
        }
        finishPainting(hadWhitelist);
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
        return removed(pos, true) || manuallyBlockedAt(pos) || (partner != null && manuallyBlockedAt(partner));
    }

    /** 派工和访问权限使用同一份双箱关系。 */
    public synchronized BlockPos3 chestPartner(BlockPos3 pos) {
        return chestPartners.get(pos);
    }

    public synchronized boolean isAvailableForLine(BlockPos3 pos) {
        return pos != null && inStorageRange(pos, null) && withinStorageArea(pos)
                && !isManuallyBlocked(pos) && !pos.equals(disposalTank);
    }

    /** 销毁权限只属于这台机器、指定设施和明确选择的副产物。 */
    public synchronized boolean permitsWaste(ProductionLine line, BlockPos3 pos, String fluid) {
        if (line == null || !line.enabled || !line.isWastePort(pos) || !line.setup.waste().accepts(fluid)
                || !isAvailableForLine(pos) || transferBlocked(pos, false)) return false;
        var store = ProductionLineStore.get();
        if (store.getLine(line.id) != line) return false;
        for (var other : store.getAllLines())
            if (line != other && other.conflictsWithBinding(pos,chestPartners.get(pos),false)) return false;
        return true;
    }

    /** 进料口需要向箱子存入，出料口需要从箱子取出。旧版单向限制也约束专用端口。 */
    public synchronized boolean isAvailableForPort(BlockPos3 pos, boolean input) {
        return isAvailableForLine(pos) && !transferBlocked(pos, !input);
    }

    public synchronized boolean isLinePortPermitted(ProductionLine line, BlockPos3 pos) {
        return line != null && isAvailableForPort(pos, line.isInputPort(pos))
                && (!line.discoveredInput() || isStorageWritable(pos, null) && isStorageReadable(pos, null))
                && ProductionLineStore.get().ownsUsablePort(line, pos, chestPartners.get(pos))
                && (!WorldStation.AE2_WIRELESS_POS.equals(pos) || isStorageReadable(pos, null));
    }

    /** 产线锚点可在禁区内，实际交互只通过声明的端口。 */
    public synchronized boolean isLinePermitted(ProductionLine line) {
        if (line == null || !line.enabled || !inLineRange(line, null)) return false;
        if (line.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY) {
            if (line.machinePos == null || !isStationPermitted(line.machinePos, null)
                    && line.setup.peers().stream().noneMatch(p -> isStationPermitted(p, null))) return false;
            if (line.inputPorts.isEmpty() && line.outputPorts.isEmpty()) return !line.automaticMachine();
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
            if (!withinArea(anchor, AreaScope.MACHINES) || removedMachines.blocksMachine(anchor) || machineBlacklist.contains(anchor)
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

    /** 只约束公共取料和归仓。产线仍按自身端口配置工作，手工黑名单始终优先。 */
    public enum TransferMode {
        DEFAULT, FETCH_ONLY, DEPOSIT_ONLY, DISABLED;

        public boolean fetch() { return this == DEFAULT || this == FETCH_ONLY; }
        public boolean deposit() { return this == DEFAULT || this == DEPOSIT_ONLY; }
    }

    /** 仅在已获准存入的容器间排序。双箱只有一侧设置时沿用该值，两侧曾分别设置时取较高值。 */
    public synchronized int depositPriority(BlockPos3 pos) {
        if (pos == null || depositPriorities.isEmpty()) return 0;
        Integer own = depositPriorities.get(pos);
        Integer other = depositPriorities.get(chestPartners.get(pos));
        if (own == null) return other == null ? 0 : other;
        return other == null ? own : Math.max(own, other);
    }

    /** Negative when first should be filled before second. Equal priorities leave normal routing intact. */
    public synchronized int compareDepositPriority(BlockPos3 first, BlockPos3 second) {
        if (first == null) return second == null ? 0 : 1;
        if (second == null) return -1;
        return Integer.compare(depositPriority(second), depositPriority(first));
    }

    public synchronized void setDepositPriority(BlockPos3 pos, int priority) {
        if (pos != null) writeStorageOptions(List.of(pos), null, priority, true);
    }

    private boolean transferBlocked(BlockPos3 pos, boolean fetch) {
        if (WorldStation.isVirtualBackpackPos(pos)
                && com.gtnhrts.compat.BackpackStorageBridge.at(pos) != null
                && !com.gtnhrts.compat.BackpackStorageBridge.crafting(pos)) return true;
        var restrictions = fetch ? noFetch : noDeposit;
        return (!restrictions.isEmpty() && (restrictions.contains(pos) || restrictions.contains(chestPartners.get(pos))))
                || areaDenied(pos, fetch);
    }

    public synchronized TransferMode transferMode(BlockPos3 pos) {
        boolean fetchBlocked = transferBlocked(pos, true);
        boolean depositBlocked = transferBlocked(pos, false);
        if (fetchBlocked && depositBlocked) return TransferMode.DISABLED;
        if (fetchBlocked) return TransferMode.DEPOSIT_ONLY;
        return depositBlocked ? TransferMode.FETCH_ONLY : TransferMode.DEFAULT;
    }

    public synchronized void setTransferMode(BlockPos3 pos, TransferMode mode) {
        if (pos != null) writeStorageOptions(List.of(pos), mode, null, true);
    }

    /** 批量编辑按世界一次落盘，null 保留该项。回滚使用每一半箱子的实际值，避免改写旧档的不对称设置。 */
    public synchronized boolean setStorageOptions(Collection<BlockPos3> positions, TransferMode mode, Integer priority) {
        return writeStorageOptions(positions, mode, priority, false);
    }

    private boolean writeStorageOptions(Collection<BlockPos3> positions, TransferMode mode, Integer priority,
                                        boolean allowTransient) {
        return writeStorageOptions(positions, mode == null ? null : mode.fetch(),
                mode == null ? null : mode.deposit(), priority, allowTransient);
    }

    /** 混合选择每个方向单独修改。未触碰的方向保持原始记录，包括旧存档中双箱两半的差异。 */
    public synchronized boolean setStorageOptions(Collection<BlockPos3> positions, Boolean fetch, Boolean deposit,
                                                  Integer priority) {
        return writeStorageOptions(positions, fetch, deposit, priority, false);
    }

    private boolean writeStorageOptions(Collection<BlockPos3> positions, Boolean fetch, Boolean deposit,
                                        Integer priority, boolean allowTransient) {
        if (positions == null || positions.isEmpty() || fetch == null && deposit == null && priority == null) return false;
        ensureLoadedCurrent();
        var targets = storageParts(positions);
        if (targets.isEmpty()) return false;
        record Previous(BlockPos3 pos, boolean noFetch, boolean noDeposit, int priority) {}
        var before = new ArrayList<Previous>(targets.size());
        for (var part : targets) {
            before.add(new Previous(part, noFetch.contains(part), noDeposit.contains(part),
                    depositPriorities.getOrDefault(part, 0)));
            if (fetch != null) {
                if (fetch) noFetch.remove(part); else noFetch.add(part);
            }
            if (deposit != null) {
                if (deposit) noDeposit.remove(part); else noDeposit.add(part);
            }
            if (priority != null) applyDepositPriority(part, priority);
        }
        // 两个旧单项接口支持无世界的临时配置，批量编辑器只认可实际写入。
        if (saveCurrent() || allowTransient && memoryOnly()) return true;
        for (var old : before) {
            if (old.noFetch()) noFetch.add(old.pos()); else noFetch.remove(old.pos());
            if (old.noDeposit()) noDeposit.add(old.pos()); else noDeposit.remove(old.pos());
            applyDepositPriority(old.pos(), old.priority());
        }
        return false;
    }

    private Set<BlockPos3> storageParts(Collection<BlockPos3> positions) {
        var targets = new LinkedHashSet<BlockPos3>();
        for (var pos : positions) {
            if (pos == null || WorldStation.isZeroWalkVirtualStorage(pos)) return Set.of();
            targets.add(pos);
            var other = chestPartners.get(pos);
            if (other != null) targets.add(other);
        }
        return targets;
    }

    private void applyDepositPriority(BlockPos3 pos, int priority) {
        if (priority == 0) depositPriorities.remove(pos);
        else depositPriorities.put(pos, priority);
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
        return pos != null && pos.equals(disposalTank) && !transferBlocked(pos, false)
                && passesStorageFilter(pos, feet, null) && !hasRestrictedOutput(pos);
    }

    public synchronized boolean isStorageReadable(BlockPos3 pos, BlockPos3 playerFeet) {
        return isStorageReadable(pos, playerFeet, null);
    }

    public synchronized boolean isStorageReadable(BlockPos3 pos, BlockPos3 playerFeet, ItemKey item) {
        return pos != null && !pos.equals(disposalTank) && !transferBlocked(pos, true) && passesStorageFilter(pos, playerFeet, item);
    }

    private boolean passesStorageFilter(BlockPos3 pos, BlockPos3 playerFeet, ItemKey item) {
        return storageAccess(pos, playerFeet, item) == Access.ALLOWED;
    }

    private boolean withinHeight(BlockPos3 pos, BlockPos3 feet) {
        return feet == null || storageScanVerticalRadius <= 0 || Math.abs((long) pos.y - feet.y) <= storageScanVerticalRadius;
    }

    synchronized boolean previewReadable(BlockPos3 pos, BlockPos3 feet, ItemKey item, WorkChunks estimate) {
        return pos != null && !pos.equals(disposalTank) && !transferBlocked(pos, true)
                && storageAccess(pos, feet, item, estimate) == Access.ALLOWED;
    }

    private Access storageAccess(BlockPos3 pos, BlockPos3 feet, ItemKey item) {
        return storageAccess(pos, feet, item, null);
    }

    private Access storageAccess(BlockPos3 pos, BlockPos3 feet, ItemKey item, WorkChunks estimate) {
        if (pos == null) return Access.UNKNOWN;
        if (removed(pos, true)) return Access.STORAGE_DENIED;
        if (!withinStorageArea(pos)) return Access.OUTSIDE_AREA;
        var partner = chestPartners.get(pos);
        if (manuallyBlockedAt(pos) || partner != null && manuallyBlockedAt(partner))
            return blacklist.contains(pos) || blacklist.contains(partner) ? Access.STORAGE_DENIED : Access.PROTECTED;
        if (!WorldStation.isZeroWalkVirtualStorage(pos) && isolatedTestFile == null
                && ProductionLineStore.get().isBlockedFromPublicStorageFetch(pos, chestPartners.get(pos), item)) {
            return Access.LINE;
        }
        // 新开关按整箱授权。保留未切换的旧档按单点读取的兼容语义。
        boolean listed = whitelist.contains(pos) && (partner == null || !Boolean.TRUE.equals(onlyListedOverride)
                || whitelist.contains(partner));
        boolean hasWhite = !whitelist.isEmpty() || whitelistCovered;
        boolean legacyLimit = workRadius > 0 || storageScanRadius != RtsConfig.DEFAULT_SCAN_RADIUS || storageScanVerticalRadius > 0;
        boolean inRange = estimate == null ? inStorageRange(pos, feet)
                : WorldStation.isZeroWalkVirtualStorage(pos) || estimate.contains(feet, pos)
                        && (partner == null || estimate.contains(feet, partner));
        if (workChunks.usesClaims()) {
            // 旧版远程授权不能越出本队领地的水平边界，原有高度过滤继续生效。
            if (!inRange) return Access.OUT_OF_RANGE;
            inRange = WorldStation.isZeroWalkVirtualStorage(pos) || withinHeight(pos, feet);
        } else if (legacyLimit) {
            var center = workChunks.center(feet);
            inRange &= isWithinStorageRange(pos, center, storageScanRadius, storageScanVerticalRadius)
                    && (partner == null || isWithinStorageRange(partner, center, storageScanRadius, storageScanVerticalRadius));
        }
        // 只改未指定实体仓储的准入，已指定容器的距离规则、背包和无线终端仍按旧策略处理。
        if (!WorldStation.isZeroWalkVirtualStorage(pos) && !listed && onlyListedOverride != null) {
            if (onlyListedOverride) {
                // 即使补上指定标记也不可用的越界箱，不给出可直接授权的提示。
                return storagePolicyAllows(pos, inRange, filterMode, true, false, true, whitelistRespectsRange,
                        hybridIncludeInRange, allowAe2WirelessInWhitelistMode) ? Access.NOT_LISTED : Access.OUT_OF_RANGE;
            }
            return inRange ? Access.ALLOWED : Access.OUT_OF_RANGE;
        }
        if (storagePolicyAllows(pos, inRange, filterMode, listed, false, hasWhite, whitelistRespectsRange, hybridIncludeInRange,
                allowAe2WirelessInWhitelistMode)) return Access.ALLOWED;
        if (WorldStation.AE2_WIRELESS_POS.equals(pos)) return Access.WIRELESS_DISABLED;
        boolean needsMark = filterMode == StorageFilterMode.WHITELIST
                || (filterMode == StorageFilterMode.HYBRID && !hybridIncludeInRange && hasWhite);
        return needsMark && !listed ? Access.NOT_LISTED : Access.OUT_OF_RANGE;
    }

    /** 产线内部不允许归仓。对只读出料罐还须按流体逐项核对。 */
    synchronized boolean hasRestrictedOutput(BlockPos3 pos) {
        if (isolatedTestFile != null || WorldStation.isZeroWalkVirtualStorage(pos)) return false;
        ProductionLineStore lines = ProductionLineStore.get();
        return lines.isBlockedFromPublicDeposit(pos, chestPartners.get(pos));
    }

    /** 手动指定的目标仍受领地和禁存限制。锅炉、机器等非仓储目标不套用箱子扫描半径。 */
    public synchronized boolean canPutDirectly(BlockPos3 pos) {
        return pos != null && inStorageRange(pos, null) && !transferBlocked(pos, false)
                && !isManuallyBlocked(pos) && !hasRestrictedOutput(pos);
    }

    public synchronized boolean isStorageWritable(BlockPos3 pos, BlockPos3 playerFeet) {
        return pos != null && !pos.equals(disposalTank) && !transferBlocked(pos, false) && passesStorageFilter(pos, playerFeet, null) && !hasRestrictedOutput(pos);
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
        return storagePolicyAllows(pos, isWithinStorageRange(pos, playerFeet, radius, verticalRadius), mode,
                isWhitelisted, isBlacklisted, hasAnyWhitelistEntries, whitelistRespectsRange, hybridIncludeInRange,
                allowAe2WirelessInWhitelistMode);
    }

    private static boolean storagePolicyAllows(BlockPos3 pos, boolean withinRange, StorageFilterMode mode,
                                                boolean isWhitelisted, boolean isBlacklisted, boolean hasAnyWhitelistEntries,
                                                boolean whitelistRespectsRange, boolean hybridIncludeInRange,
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

    synchronized boolean previewMachine(BlockPos3 pos, BlockPos3 feet, WorkChunks estimate) {
        return machineAccess(pos, feet, estimate) == Access.ALLOWED;
    }

    private Access machineAccess(BlockPos3 pos, BlockPos3 feet) {
        return machineAccess(pos, feet, null);
    }

    private Access machineAccess(BlockPos3 pos, BlockPos3 feet, WorkChunks estimate) {
        Access veto = machineVeto(pos, null, estimate == null ? workChunks : estimate);
        if (veto != Access.ALLOWED) return veto;
        if (estimate == null && !inMachineRange(pos, feet)) return Access.OUT_OF_RANGE;
        if (machineWhitelist.contains(pos)) return Access.ALLOWED;
        if (machineMode == MachineMode.WHITELIST) return Access.NOT_LISTED;
        if (machineMode == MachineMode.BLACKLIST || linkedMachineListDisabled) return Access.ALLOWED;
        var shared = linkedAllowList == null ? whitelist : linkedAllowList.marks();
        boolean covered = linkedAllowList == null ? whitelistCovered : linkedAllowList.covered();
        boolean listed = shared.contains(pos);
        boolean within = workChunks.usesClaims() ? withinHeight(pos, feet) : isWithinStorageRange(pos, workChunks.center(feet),
                Math.max(storageScanRadius, RtsConfig.stationScanRadius), storageScanVerticalRadius);
        if (stationPolicyAllows(within, filterMode, listed, !shared.isEmpty() || covered,
                whitelistRespectsRange, hybridIncludeInRange)) return Access.ALLOWED;
        return listed ? Access.OUT_OF_RANGE : Access.NOT_LISTED;
    }

    public synchronized boolean isMachinePartPermitted(BlockPos3 pos) {
        return machineVeto(pos) == Access.ALLOWED;
    }

    public synchronized boolean isMachinePartPermitted(BlockPos3 pos, BlockPos3 controller) {
        return machineVeto(pos, controller) == Access.ALLOWED;
    }

    private Access machineVeto(BlockPos3 pos) { return machineVeto(pos, null); }

    private Access machineVeto(BlockPos3 pos, BlockPos3 controller) {
        return machineVeto(pos, controller, workChunks);
    }

    private Access machineVeto(BlockPos3 pos, BlockPos3 controller, WorkChunks area) {
        if (pos == null) return Access.UNKNOWN;
        if (!area.contains(null, pos)) return Access.OUT_OF_RANGE;
        if (!withinArea(pos, AreaScope.MACHINES)) return Access.OUTSIDE_AREA;
        if (removedMachines.blocksMachine(pos) || machineBlacklist.contains(pos)) return Access.MACHINE_DENIED;
        if (machineMode == MachineMode.LINKED && blacklist.contains(pos)) return Access.STORAGE_DENIED;
        if (isolatedTestFile == null) {
            if (PassiveBlacklistStore.get().isBlacklisted(pos)) return Access.PROTECTED;
            if (ProductionLineStore.get().blocksMachinePart(pos, controller)) return Access.LINE;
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

    public synchronized Access portAccess(WorldStation st, BlockPos3 pos) {
        Access veto = machineVeto(pos, st.pos);
        if (veto != Access.ALLOWED) return veto;
        return st.type == StationType.GT_MULTIBLOCK && ownedByOther(st.pos, pos) ? Access.ATTACHMENT : Access.ALLOWED;
    }

    public synchronized BlockPos3 restrictedPort(WorldStation st) {
        BlockPos3 maintenance = st.getMaintenanceHatchPos();
        if (maintenance != null && machineVeto(maintenance, st.pos) != Access.ALLOWED) return maintenance;
        if (st.inputBuses.isEmpty() && st.outputBuses.isEmpty() && st.inputHatches.isEmpty() && st.outputHatches.isEmpty())
            return null;
        for (var ports : List.of(st.inputBuses, st.outputBuses, st.inputHatches, st.outputHatches))
            for (BlockPos3 p : ports) if (portAccess(st, p) != Access.ALLOWED) return p;
        return null;
    }

    /** 管理页和规划器共用此判定，避免一边显示可用，另一边拒绝。 */
    public synchronized Access stationAccess(WorldStation st, BlockPos3 feet) {
        if (st == null || st.pos == null) return Access.UNKNOWN;
        // 禁止存、取的箱子仍可被发现并重新设置。取放另由 isStorageReadable/Writable 处理。
        if (st.type == StationType.STORAGE) return storageAccess(st.pos, feet, null);
        if (st.isPortableGrid()) {
            var grid = PortableGrid.at(st.pos);
            if (!grid.backpack()) return Access.ALLOWED;
            var storage = grid.storage(st.pos.x);
            Access access = storageAccess(storage, feet, null);
            if (access != Access.ALLOWED) return access;
            return isStorageReadable(storage, feet) && isStorageWritable(storage, feet)
                    ? Access.ALLOWED : Access.TRANSFER_DISABLED;
        }
        if (st.isAeCraftingStation()) {
            Access storage = storageAccess(st.pos, feet, null);
            if (storage != Access.ALLOWED) return storage;
            // 只取终端仍可使用九宫格。退回 ME 时另查写权限，产线专用输出仍不可用。
            if (!isStorageReadable(st.pos, feet) || hasRestrictedOutput(st.pos)) return Access.TRANSFER_DISABLED;
            if (st.isWirelessCraftingStation()) return Access.ALLOWED;
        }
        if (st.type == StationType.PRODUCTION_LINE) {
            for (ProductionLine line : ProductionLineStore.get().getAllLines()) {
                if (line.virtualStationMachineId().equals(st.machineId) && line.getAnchorPos().equals(st.pos)) {
                    if (!isLinePermitted(line)) return Access.LINE;
                    return inLineRange(line, feet) ? Access.ALLOWED : Access.OUT_OF_RANGE;
                }
            }
            return Access.LINE;
        }
        Access result = machineAccess(st.pos, feet);
        if (result != Access.ALLOWED) return result;
        if (st.inspectionFailed()) return Access.UNKNOWN;
        if (st.type == StationType.GT_MULTIBLOCK) {
            MultiblockBinding binding = bindings.get(st.pos);
            if (binding == null ? st.extraMachineIds.stream().anyMatch(id -> id.startsWith(MultiblockBinding.TAG))
                    : st.metaTileId != binding.controllerId() || !st.extraMachineIds.contains(MultiblockBinding.TAG + binding.encode()))
                return Access.ATTACHMENT;
        }
        if (isolatedTestFile == null) {
            ProductionLine proxy = ProductionLineStore.get().findSingleMachineProxy(st.pos);
            if (proxy != null && !isLinePermitted(proxy)) return Access.LINE;
            if (proxy != null && !inLineRange(proxy, feet)) return Access.OUT_OF_RANGE;
        }
        if (st.telemetryPos != null && !st.pos.equals(st.telemetryPos)
                && machineVeto(st.telemetryPos) != Access.ALLOWED) return Access.ATTACHMENT;
        if (st.type == StationType.TIC_CASTING_TABLE || st.type == StationType.TIC_CASTING_BASIN) {
            BlockPos3 controller = st.getLinkedSmelteryPos();
            BlockPos3 faucet = st.getLinkedFaucetPos();
            if (controller != null && machineVeto(controller) != Access.ALLOWED) return Access.ATTACHMENT;
            if (machineVeto(faucet != null ? faucet : st.pos.up()) != Access.ALLOWED) return Access.ATTACHMENT;
        }
        if (restrictedPort(st) != null) return Access.ATTACHMENT;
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
        return pos != null && !isBlacklisted && stationPolicyAllows(
                isWithinStorageRange(pos, playerFeet, stationRadius, verticalRadius), mode, isWhitelisted,
                hasAnyWhitelistEntries, whitelistRespectsRange, hybridIncludeInRange);
    }

    private static boolean stationPolicyAllows(boolean within, StorageFilterMode mode, boolean isWhitelisted,
                                                boolean hasAnyWhitelistEntries, boolean whitelistRespectsRange,
                                                boolean hybridIncludeInRange) {
        StorageFilterMode m = mode != null ? mode : StorageFilterMode.BLACKLIST;
        switch (m) {
            case WHITELIST:
                return isWhitelisted && (!whitelistRespectsRange || within);
            case HYBRID:
                if (isWhitelisted) {
                    return hybridIncludeInRange || !whitelistRespectsRange || within;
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
                + ", workChunks=" + (workChunks.usesClaims() ? "claims=" + workChunks.size() : workRange().dimensions())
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
    //  持久化读写
    // -------------------------------------------------------------------------

    private boolean saveCurrent() {
        revision++;
        return saveToFile(isolatedTestFile != null ? isolatedTestFile : resolveFile(loadedWorldKey, loadedDim));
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

    public synchronized boolean saveToFile(File file) {
        if (file == null) return false;
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();

        Properties p = new Properties();
        saveMarks(p, "removedMachines", "removedMachines", removedMachines);
        saveMarks(p, "removedStorage", "removedStorage", removedStorage);
        p.setProperty("workChunks", Integer.toString(workRange().side));
        if (workRadius > 0) p.setProperty("workRadius", Integer.toString(workRadius));
        p.setProperty("mode", filterMode.name());
        p.setProperty("machineMode", machineMode.name());
        if (onlyListedOverride != null) p.setProperty("onlyListedStorage", onlyListedOverride.toString());
        if (linkedMachineListDisabled) p.setProperty("linkedMachineListDisabled", "true");
        if (linkedAllowList != null) {
            saveMarks(p, "linkedAllow", "linkedAllowBlocks", linkedAllowList.marks());
            if (linkedAllowList.covered()) p.setProperty("linkedAllowCovered", "true");
        }
        bindings.forEach((pos, binding) -> p.setProperty("gtPorts." + MultiblockBinding.key(pos), binding.encode()));
        saveMarks(p, "machineWhitelist", "machineWhitelist", machineWhitelist);
        saveMarks(p, "machineBlacklist", "machineBlacklist", machineBlacklist);
        serializeRegions(p, "noFly", flightZones.stream().map(z -> new PassiveBlacklistStore.Region(
                z.name(), z.minX(), z.floor(), z.minZ(), z.maxX(), z.top(), z.maxZ())).toList());
        for (int i = 0; i < flightZones.size(); i++) {
            p.setProperty("noFly." + i + ".enabled", Boolean.toString(flightZones.get(i).enabled()));
        }
        serializeRegions(p, "workArea", workAreas.stream().map(WorkArea::region).toList());
        for (int i = 0; i < workAreas.size(); i++) {
            WorkArea area = workAreas.get(i);
            p.setProperty("workArea." + i + ".scope", area.scope.name());
            p.setProperty("workArea." + i + ".enabled", Boolean.toString(area.enabled));
        }
        p.setProperty("radius", Integer.toString(storageScanRadius));
        p.setProperty("verticalRadius", Integer.toString(storageScanVerticalRadius));
        p.setProperty("whitelistRespectsRange", Boolean.toString(whitelistRespectsRange));
        p.setProperty("hybridIncludeInRange", Boolean.toString(hybridIncludeInRange));
        p.setProperty("allowAe2WirelessInWhitelistMode", Boolean.toString(allowAe2WirelessInWhitelistMode));
        if (whitelistCovered) p.setProperty("whitelistCovered", "true");
        saveMarks(p, "whitelist", "whitelistBlocks", whitelist);
        saveMarks(p, "blacklist", "blacklistBlocks", blacklist);
        p.setProperty("noFetch", serializePositions(noFetch));
        if (disposalTank != null) p.setProperty("disposalTank", serializePositions(Set.of(disposalTank)));
        p.setProperty("noDeposit", serializePositions(noDeposit));
        depositPriorities.forEach((pos, value) ->
                p.setProperty(PRIORITY_PREFIX + MultiblockBinding.key(pos), Integer.toString(value)));

        try {
            WorkspaceFiles.store(file, p, "GTNH-RTS Work area");
            return true;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[StorageAccessConfig] Save failed: {}", t.toString());
            return false;
        }
    }

    public synchronized void loadFromFile(File file) {
        if (file == null || !file.isFile()) return;
        Properties p = new Properties();
        try (InputStreamReader r = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            p.load(r);
            bindings.clear();
            portOwners.clear();
            WorkRange follow = WorkRange.fromSaved(parseInt(p.getProperty("workChunks"), WorkRange.DEFAULT.side));
            // 旧版 serverUtilitiesClaims 只是玩家的模式选择，不能作为本次会话的权限依据。
            workChunks = WorkChunks.forSession(follow, workChunks.usesClaims());
            int fallbackRadius = p.containsKey("workChunks") ? 0 : legacyMachineRadius();
            workRadius = Math.max(0, Math.min(256, parseInt(p.getProperty("workRadius"), fallbackRadius)));
            loadMarks(p, "removedMachines", "removedMachines", removedMachines, "Machines");
            loadMarks(p, "removedStorage", "removedStorage", removedStorage, "Storage");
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
            var zones = new ArrayList<FlightZone>();
            int zoneCount = Math.min(p.size(), parseInt(p.getProperty("noFlyCount"), 0));
            for (int i = 0; i < zoneCount; i++) {
                String prefix = "noFly." + i;
                var box = parseRegion(p, prefix, RtsI18n.zhEn("禁飞区", "No-fly zone"));
                if (box == null || box.minY < 0 || box.maxY > 255 || box.maxY <= box.minY) continue;
                zones.add(new FlightZone(box.label, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ,
                        Boolean.parseBoolean(p.getProperty(prefix + ".enabled", "true"))));
            }
            flightZones = List.copyOf(zones);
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
                workAreas.add(new WorkArea(region, scope, Boolean.parseBoolean(p.getProperty(prefix + ".enabled", "true"))));
            }
            storageScanRadius = Math.max(4, Math.min(256,
                    parseInt(p.getProperty("radius"), RtsConfig.storageScanRadius)));
            storageScanVerticalRadius = Math.max(0, Math.min(128,
                    parseInt(p.getProperty("verticalRadius"), RtsConfig.storageScanVerticalRadius)));
            whitelistRespectsRange = Boolean.parseBoolean(p.getProperty("whitelistRespectsRange", "true"));
            hybridIncludeInRange = Boolean.parseBoolean(p.getProperty("hybridIncludeInRange", "false"));
            allowAe2WirelessInWhitelistMode = Boolean.parseBoolean(
                    p.getProperty("allowAe2WirelessInWhitelistMode", "true"));

            loadMarks(p, "whitelist", "whitelistBlocks", whitelist, RtsI18n.zhEn("白名单仓储区", "Whitelist Storage Zone"));
            loadMarks(p, "blacklist", "blacklistBlocks", blacklist, RtsI18n.zhEn("黑名单仓储区", "Blacklist Storage Zone"));
            String onlyListed = p.getProperty("onlyListedStorage", "").trim();
            onlyListedOverride = "true".equalsIgnoreCase(onlyListed) || "false".equalsIgnoreCase(onlyListed)
                    ? Boolean.valueOf(onlyListed) : null;
            linkedMachineListDisabled = Boolean.parseBoolean(p.getProperty("linkedMachineListDisabled"));
            linkedAllowList = null;
            if (p.containsKey("linkedAllowBlocks")) {
                var linked = new StorageMarks();
                loadMarks(p, "linkedAllow", "linkedAllowBlocks", linked, RtsI18n.zhEn("原机器范围", "Linked machines"));
                linkedAllowList = new LinkedAllowList(linked, Boolean.parseBoolean(p.getProperty("linkedAllowCovered")));
            }
            noFetch.clear();
            noDeposit.clear();
            parsePositions(p.getProperty("noFetch", ""), noFetch);
            parsePositions(p.getProperty("noDeposit", ""), noDeposit);
            loadDepositPriorities(p);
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

    private static void saveMarks(Properties p, String prefix, String blockKey, RemovedMarks marks) {
        p.setProperty(blockKey, serializePositions(marks.blocks));
        serializeRegions(p, prefix + "Region", marks.areas.stream().map(RemovedArea::region).toList());
        for (int i = 0; i < marks.areas.size(); i++) {
            var area = marks.areas.get(i);
            String key = prefix + "Region." + i;
            p.setProperty(key + ".enabled", Boolean.toString(area.enabled));
            p.setProperty(key + ".allowFetch", Boolean.toString(area.allowFetch));
            p.setProperty(key + ".allowDeposit", Boolean.toString(area.allowDeposit));
        }
    }

    private static void loadMarks(Properties p, String prefix, String blockKey, RemovedMarks marks, String defaultName) {
        marks.clear();
        parsePositions(p.getProperty(blockKey, ""), marks.blocks);
        int count = Math.min(p.size(), parseInt(p.getProperty(prefix + "RegionCount"), 0));
        String allowed = Boolean.toString(!marks.storage);
        for (int i = 0; i < count; i++) {
            String key = prefix + "Region." + i;
            var box = parseRegion(p, key, defaultName);
            if (box != null) marks.areas.add(new RemovedArea(box, marks.storage,
                    !"false".equalsIgnoreCase(p.getProperty(key + ".enabled")),
                    Boolean.parseBoolean(p.getProperty(key + ".allowFetch", allowed)),
                    Boolean.parseBoolean(p.getProperty(key + ".allowDeposit", allowed))));
        }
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

    private void loadDepositPriorities(Properties p) {
        depositPriorities.clear();
        // 旧档同一点同时出现时优先归仓生效。混合存档逐点以新的数字为准。
        var old = new LinkedHashSet<BlockPos3>();
        parsePositions(p.getProperty("deferredDeposit"), old);
        for (var pos : old) depositPriorities.put(pos, -1);
        old.clear();
        parsePositions(p.getProperty("preferredDeposit"), old);
        for (var pos : old) depositPriorities.put(pos, 1);
        for (String key : p.stringPropertyNames()) {
            if (!key.startsWith(PRIORITY_PREFIX)) continue;
            try {
                var pos = MultiblockBinding.position(key.substring(PRIORITY_PREFIX.length()));
                int value = Integer.parseInt(p.getProperty(key).trim());
                if (value == 0) depositPriorities.remove(pos);
                else depositPriorities.put(pos, value);
            } catch (IllegalArgumentException ignored) {
                // 单条损坏的优先级不影响其他仓储及存取权限。
            }
        }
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
