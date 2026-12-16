package com.gtnhrts.world;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.recipe.ItemKey;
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

    private static final StorageAccessConfig INSTANCE = new StorageAccessConfig();

    private final StorageMarks whitelist = new StorageMarks();
    private final StorageMarks blacklist = new StorageMarks();
    private boolean whitelistCovered;
    private final Map<BlockPos3, BlockPos3> chestPartners = new HashMap<>();
    private final Set<BlockPos3> noFetch = new LinkedHashSet<>();
    private final Set<BlockPos3> noDeposit = new LinkedHashSet<>();

    private StorageFilterMode filterMode = StorageFilterMode.fromString(RtsConfig.defaultStorageFilterMode);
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
        }
    }

    public synchronized void clearMemory() {
        if (isolatedTestFile != null) return;
        loadedWorldKey = "";
        loadedDim = Integer.MIN_VALUE;
        resetInMemoryToDefaults();
    }

    private void resetInMemoryToDefaults() {
        chestPartners.clear();
        noFetch.clear();
        noDeposit.clear();
        whitelist.clear();
        blacklist.clear();
        whitelistCovered = false;
        filterMode = StorageFilterMode.fromString(RtsConfig.defaultStorageFilterMode);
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
        marks.regions.add(region);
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
        return pos != null && !isManuallyBlocked(pos)
                && ProductionLineStore.get().ownsUsablePort(line, pos, chestPartners.get(pos))
                && (!WorldStation.AE2_WIRELESS_POS.equals(pos) || isStorageReadable(pos, null));
    }

    /** 产线锚点可在禁区内，实际交互只通过声明的端口。 */
    public synchronized boolean isLinePermitted(ProductionLine line) {
        if (line == null || !line.enabled) return false;
        if (line.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY
                && (line.machinePos == null || isMachineBlocked(line.machinePos))) return false;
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

    public synchronized boolean isStorageReadable(BlockPos3 pos, BlockPos3 playerFeet) {
        return isStorageReadable(pos, playerFeet, null);
    }

    public synchronized boolean isStorageReadable(BlockPos3 pos, BlockPos3 playerFeet, ItemKey item) {
        return !restricted(noFetch, pos) && passesStorageFilter(pos, playerFeet, item);
    }

    private boolean passesStorageFilter(BlockPos3 pos, BlockPos3 playerFeet, ItemKey item) {
        if (pos == null) return false;
        if (!WorldStation.isZeroWalkVirtualStorage(pos) && isolatedTestFile == null
                && ProductionLineStore.get().isBlockedFromPublicStorageFetch(pos, chestPartners.get(pos), item)) return false;
        boolean blacklisted = isManuallyBlocked(pos);
        boolean whitelisted = isInStorageWhitelist(pos);
        return evaluateStorageAccess(
                pos,
                playerFeet,
                storageScanRadius,
                storageScanVerticalRadius,
                filterMode,
                whitelisted,
                blacklisted,
                hasAnyWhitelistEntries() || whitelistCovered,
                whitelistRespectsRange,
                hybridIncludeInRange,
                allowAe2WirelessInWhitelistMode);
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
        return !restricted(noDeposit, pos) && passesStorageFilter(pos, playerFeet, null) && !hasRestrictedOutput(pos);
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

    /**
     * 综合黑/白/混合过滤模式与 {@link PassiveBlacklistStore} 的全类型工作站（熔炉、GT 机器、多方块、工作台、匠魂台、水源等）准入检查（FIX-072）：
     * <ul>
     *   <li>黑名单拥有最高否决优先级：命中存储黑名单或机器黑名单的站点一律不可见、不可用；</li>
     *   <li>当处于 {@link StorageFilterMode#WHITELIST} 模式（或非包含范围的 {@link StorageFilterMode#HYBRID} 且已配置白名单条目）时，
     *       执行闭世界白名单隔离——白名单外的野生/地牢熔炉与机器 100% 被过滤屏蔽；</li>
     *   <li>默认 {@link StorageFilterMode#BLACKLIST} 模式下保持原有机器扫描范围行为不变。</li>
     * </ul>
     */
    public synchronized boolean isStationPermitted(BlockPos3 pos, BlockPos3 playerFeet) {
        if (pos == null) return false;
        if (WorldStation.AE2_WIRELESS_POS.equals(pos) || WorldStation.isVirtualBackpackPos(pos)) {
            return isStorageReadable(pos, playerFeet);
        }
        boolean blacklisted = isMachineBlocked(pos);
        boolean whitelisted = isInStorageWhitelist(pos);
        return evaluateStationAccess(
                pos,
                playerFeet,
                Math.max(storageScanRadius, RtsConfig.stationScanRadius),
                storageScanVerticalRadius,
                filterMode,
                whitelisted,
                blacklisted,
                hasAnyWhitelistEntries() || whitelistCovered,
                whitelistRespectsRange,
                hybridIncludeInRange);
    }

    /** 代理机器仍可参与规划，但不能让旧计划绕过指定端口直接开机。 */
    public boolean canOperateDirectly(WorldStation station) {
        return isPublicStationPermitted(station, null)
                && (isolatedTestFile != null || ProductionLineStore.get().findSingleMachineProxy(station.pos) == null);
    }

    private boolean isMachineBlocked(BlockPos3 pos) {
        return isManuallyBlocked(pos)
                || (isolatedTestFile == null && ProductionLineStore.get().isBlockedFromPublicMachine(pos));
    }

    /** 扫描、缓存回退和执行均使用此判定。白名单选中控制器即可，但任一实际交互点被保护都会禁用整机。 */
    public synchronized boolean isPublicStationPermitted(WorldStation st, BlockPos3 playerFeet) {
        if (st == null || st.pos == null) return false;
        // 只存或停用的箱子也要保留在站点列表中，方便玩家再次修改权限。
        if (st.type == StationType.STORAGE) return passesStorageFilter(st.pos, playerFeet, null);
        if (st.type == StationType.PRODUCTION_LINE) {
            for (ProductionLine line : ProductionLineStore.get().getAllLines()) {
                if (line.virtualStationMachineId().equals(st.machineId) && line.getAnchorPos().equals(st.pos)) {
                    return isLinePermitted(line);
                }
            }
            return false;
        }
        if (!isStationPermitted(st.pos, playerFeet)) return false;
        if (isolatedTestFile == null) {
            ProductionLine proxy = ProductionLineStore.get().findSingleMachineProxy(st.pos);
            if (proxy != null && !isLinePermitted(proxy)) return false;
        }
        if (st.telemetryPos != null && !st.pos.equals(st.telemetryPos) && isMachineBlocked(st.telemetryPos)) return false;
        BlockPos3 maintenance = st.getMaintenanceHatchPos();
        if (maintenance != null && isMachineBlocked(maintenance)) return false;
        for (BlockPos3 pos : st.inputBuses) if (isMachineBlocked(pos)) return false;
        for (BlockPos3 pos : st.outputBuses) if (isMachineBlocked(pos)) return false;
        for (BlockPos3 pos : st.inputHatches) if (isMachineBlocked(pos)) return false;
        for (BlockPos3 pos : st.outputHatches) if (isMachineBlocked(pos)) return false;
        return true;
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
                + ", wlBlocks=" + whitelist.blocks.size()
                + ", wlRegions=" + whitelist.regions.size()
                + ", blBlocks=" + blacklist.blocks.size()
                + ", blRegions=" + blacklist.regions.size();
    }

    // -------------------------------------------------------------------------
    //  持久化读写
    // -------------------------------------------------------------------------

    private void saveCurrent() {
        revision++;
        File f = isolatedTestFile != null ? isolatedTestFile : resolveFile(loadedWorldKey, loadedDim);
        if (f != null) {
            saveToFile(f);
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
        p.setProperty("radius", Integer.toString(storageScanRadius));
        p.setProperty("verticalRadius", Integer.toString(storageScanVerticalRadius));
        p.setProperty("whitelistRespectsRange", Boolean.toString(whitelistRespectsRange));
        p.setProperty("hybridIncludeInRange", Boolean.toString(hybridIncludeInRange));
        p.setProperty("allowAe2WirelessInWhitelistMode", Boolean.toString(allowAe2WirelessInWhitelistMode));
        if (whitelistCovered) p.setProperty("whitelistCovered", "true");
        p.setProperty("whitelistBlocks", serializePositions(whitelist.blocks));
        p.setProperty("blacklistBlocks", serializePositions(blacklist.blocks));
        p.setProperty("noFetch", serializePositions(noFetch));
        p.setProperty("noDeposit", serializePositions(noDeposit));
        serializeRegions(p, "whitelistRegion", whitelist.regions);
        serializeRegions(p, "blacklistRegion", blacklist.regions);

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
            storageScanRadius = Math.max(4, Math.min(256,
                    parseInt(p.getProperty("radius"), RtsConfig.storageScanRadius)));
            storageScanVerticalRadius = Math.max(0, Math.min(128,
                    parseInt(p.getProperty("verticalRadius"), RtsConfig.storageScanVerticalRadius)));
            whitelistRespectsRange = Boolean.parseBoolean(p.getProperty("whitelistRespectsRange", "true"));
            hybridIncludeInRange = Boolean.parseBoolean(p.getProperty("hybridIncludeInRange", "false"));
            allowAe2WirelessInWhitelistMode = Boolean.parseBoolean(
                    p.getProperty("allowAe2WirelessInWhitelistMode", "true"));

            whitelist.blocks.clear();
            parsePositions(p.getProperty("whitelistBlocks", ""), whitelist.blocks);
            blacklist.blocks.clear();
            parsePositions(p.getProperty("blacklistBlocks", ""), blacklist.blocks);
            noFetch.clear();
            noDeposit.clear();
            parsePositions(p.getProperty("noFetch", ""), noFetch);
            parsePositions(p.getProperty("noDeposit", ""), noDeposit);
            whitelist.regions.clear();
            parseRegions(p, "whitelistRegion", whitelist.regions,
                    RtsI18n.zhEn("白名单仓储区", "Whitelist Storage Zone"));
            blacklist.regions.clear();
            parseRegions(p, "blacklistRegion", blacklist.regions,
                    RtsI18n.zhEn("黑名单仓储区", "Blacklist Storage Zone"));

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
        int count = parseInt(p.getProperty(prefix + "Count"), 0);
        for (int i = 0; i < count; i++) {
            String lbl = p.getProperty(prefix + "." + i + ".label", defLabel);
            String box = p.getProperty(prefix + "." + i + ".box", "").trim();
            String[] c = box.split(",");
            if (c.length == 6) {
                try {
                    out.add(new PassiveBlacklistStore.Region(lbl,
                            Integer.parseInt(c[0].trim()), Integer.parseInt(c[1].trim()), Integer.parseInt(c[2].trim()),
                            Integer.parseInt(c[3].trim()), Integer.parseInt(c[4].trim()), Integer.parseInt(c[5].trim())));
                } catch (NumberFormatException ignored) {}
            }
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
