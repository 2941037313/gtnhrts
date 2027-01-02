package com.gtnhrts.production.lines;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.MultiblockBinding;
import com.gtnhrts.world.PassiveBlacklistStore;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageCacheStore;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * 存放所有 {@link ProductionLine} 产线定义（单机显式 I/O 代理、多端口黑盒产线、纯输出被动产线）
 * 以及已学习的 EMA 周期时长的纯客户端持久化仓库。
 *
 * <p>按存档/服务器 + 维度隔离，在 {@code config/gtnhrts/production_lines/} 下以原子写入方式持久化。</p>
 */
public final class ProductionLineStore {
    private static final ProductionLineStore INSTANCE = new ProductionLineStore();

    private final Map<String, ProductionLine> linesById = new LinkedHashMap<>();
    // 与可调度列表分开，避免旧任务、机器代理和公共端口查询误用已移除产线。
    private final Map<String, ProductionLine> removedById = new LinkedHashMap<>();
    private record Pending(ProductionLine before, ProductionLine after, Map<BlockPos3, MultiblockBinding.Change> corrections) {}
    private final Map<String, Pending> pending = new LinkedHashMap<>();

    /** 只存当前世界本次会话的编辑。运行中的订单继续使用原端口和原库存基线。 */
    public synchronized void defer(ProductionLine line) {
        defer(line, Map.of());
    }

    public synchronized void defer(ProductionLine line, Map<BlockPos3, MultiblockBinding.Change> corrections) {
        if (removedById.containsKey(line.id)) return;
        pending.put(line.id, new Pending(linesById.get(line.id), line, Map.copyOf(corrections)));
    }
    public synchronized int pendingCount() { return pending.size(); }
    public synchronized boolean pending(String id) { return pending.containsKey(id); }

    public synchronized List<ProductionLine> forEditing() {
        var all = new LinkedHashMap<>(linesById);
        pending.forEach((id, change) -> all.put(id, change.after));
        return List.copyOf(all.values());
    }

    /** 点选副机同样打开原产线。暂停或等待生效的配置只参与编辑查找，不改变调度。 */
    public synchronized ProductionLine machineLineForEditing(BlockPos3 pos) {
        if (pos == null) return null;
        var active = machineLine(pos);
        if (active != null) return active;
        for (var line : forEditing())
            if (line.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY && line.ownsMachine(pos)) return line;
        return null;
    }

    /** 旧配置已被其它入口替换时，不得把待生效的更改盖回去。 */
    public int applyDeferred() {
        // 在客户端主线程执行。先复制快照，再查工作区权限，避免与规划线程的配置读取反向加锁。
        List<Pending> edits;
        synchronized (this) {
            edits = List.copyOf(pending.values());
            pending.clear();
        }
        int updated = 0;
        int written = 0;
        for (var change : edits) {
            var line = change.after;
            if (getLine(line.id) != change.before) continue;
            if (!change.corrections.isEmpty() && !StorageAccessConfig.get().applyCheckedBindings(change.corrections)) continue;
            updated++;
            if (!change.corrections.isEmpty() && line.automaticMachine()) continue;
            synchronized (this) {
                linesById.put(line.id, line);
                VirtualMachineShadowManager.get().invalidateForLineUpdate(line);
                written++;
            }
        }
        if (written > 0) synchronized (this) {
            saveCurrent();
            onLinesMutated();
        }
        return updated;
    }

    /** 按配方学习到的实测周期时长（单位：tick，键格式为 lineId + ":" + recipeId）。 */
    private final Map<String, Double> learnedCycleTicks = new LinkedHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong revision = new java.util.concurrent.atomic.AtomicLong(1L);
    private String loadedWorldKey = "";
    private int loadedDim = Integer.MIN_VALUE;

    private ProductionLineStore() {}

    public static ProductionLineStore get() {
        return INSTANCE;
    }

    /** 单调递增修订版本号，每当新增、更新、删除或重载产线时递增。 */
    public long getRevision() {
        return revision.get();
    }

    private void onLinesMutated() {
        revision.incrementAndGet();
        try {
            InGameRecipeSource.get().invalidateLineCache();
        } catch (Throwable ignored) {}
    }

    public synchronized void clearAllInMemory() {
        boolean hadAny = !linesById.isEmpty();
        pending.clear();
        linesById.clear();
        removedById.clear();
        learnedCycleTicks.clear();
        loadedWorldKey = "";
        loadedDim = Integer.MIN_VALUE;
        VirtualMachineShadowManager.get().clearAll();
        if (hadAny) {
            onLinesMutated();
        } else {
            revision.incrementAndGet();
        }
    }

    public synchronized void ensureLoadedFor(String worldKey, int dim) {
        if (worldKey == null) worldKey = "";
        if (worldKey.equals(loadedWorldKey) && dim == loadedDim) return;
        loadedWorldKey = worldKey;
        loadedDim = dim;
        pending.clear();
        linesById.clear();
        removedById.clear();
        learnedCycleTicks.clear();
        VirtualMachineShadowManager.get().clearAll();
        File f = resolveFile(worldKey, dim);
        if (f != null && f.isFile()) {
            loadFromFile(f, linesById, learnedCycleTicks, removedById);
        }
        onLinesMutated();
    }

    public synchronized void ensureLoadedCurrent() {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null && mc.theWorld != null) {
                int dim = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
                String wk = StorageCacheStore.resolveCurrentWorldKey(mc);
                ensureLoadedFor(wk, dim);
            }
        } catch (Throwable ignored) {}
    }

    public synchronized void putLine(ProductionLine line) {
        if (line == null || line.id.isEmpty() || removedById.containsKey(line.id)) return;
        pending.remove(line.id);
        linesById.put(line.id, line);
        VirtualMachineShadowManager.get().invalidateForLineUpdate(line);
        saveCurrent();
        onLinesMutated();
    }

    public synchronized List<ProductionLine> getRemovedLines() {
        return List.copyOf(removedById.values());
    }

    public synchronized ProductionLine getRemovedLine(String id) {
        return removedById.get(id);
    }

    /** 调用方在锁外校验位置和权限。再次核对版本、对象和暂存编辑，整批写成功后才替换内存。 */
    public synchronized boolean setLinesRemoved(Collection<ProductionLine> selected, boolean remove, long expectedRevision) {
        if (selected == null || selected.isEmpty() || revision.get() != expectedRevision) return false;
        var active = new LinkedHashMap<>(linesById);
        var archived = new LinkedHashMap<>(removedById);
        var from = remove ? active : archived;
        var to = remove ? archived : active;
        for (var line : selected) {
            if (line == null || pending.containsKey(line.id) || from.get(line.id) != line || to.containsKey(line.id))
                return false;
            from.remove(line.id);
            to.put(line.id, line);
        }
        if (!loadedWorldKey.isEmpty() && !saveToFile(resolveFile(loadedWorldKey, loadedDim),
                active, learnedCycleTicks, archived)) return false;
        linesById.clear();
        linesById.putAll(active);
        removedById.clear();
        removedById.putAll(archived);
        for (var line : selected) VirtualMachineShadowManager.get().removeByLineId(line.id);
        onLinesMutated();
        return true;
    }

    /** 永久删除仅用于明确的清理操作，工作区列表使用 setLinesRemoved。 */
    public synchronized boolean removeLine(String id) {
        if (id == null) return false;
        pending.remove(id);
        boolean removed = linesById.remove(id) != null;
        if (removed) {
            VirtualMachineShadowManager.get().removeByLineId(id);
            saveCurrent();
            onLinesMutated();
        }
        return removed;
    }

    public synchronized ProductionLine getLine(String id) {
        return id == null ? null : linesById.get(id);
    }

    public synchronized List<ProductionLine> getAllLines() {
        return new ArrayList<>(linesById.values());
    }

    public synchronized List<ProductionLine> getLinesByMode(ProductionLine.Mode mode) {
        List<ProductionLine> out = new ArrayList<>();
        for (ProductionLine l : linesById.values()) {
            if (l.enabled && l.mode == mode) out.add(l);
        }
        return out;
    }

    public synchronized int size() {
        return linesById.size();
    }

    public synchronized String nextUniqueId(String prefix) {
        String p = (prefix == null || prefix.trim().isEmpty()) ? "line" : prefix.trim();
        for (int i = 1; i < 10000; i++) {
            String cand = p + "_" + i;
            if (!linesById.containsKey(cand) && !removedById.containsKey(cand) && !pending.containsKey(cand)) return cand;
        }
        return p + "_" + System.currentTimeMillis();
    }

    /** 查找绑定到 {@code machinePos} 且已启用的 {@link ProductionLine.Mode#SINGLE_MACHINE_PROXY}；若不存在则返回 null。 */
    public synchronized ProductionLine findSingleMachineProxy(BlockPos3 machinePos) {
        ProductionLine line = machineLine(machinePos);
        return line != null && (!line.inputPorts.isEmpty() || !line.outputPorts.isEmpty()) ? line : null;
    }

    /** 仅声明管道和常驻物品的机器仍走直接交互流程。 */
    public synchronized ProductionLine machineLine(BlockPos3 machinePos) {
        if (machinePos == null) return null;
        for (ProductionLine l : linesById.values()) {
            if (l.enabled && l.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY && l.ownsMachine(machinePos)) {
                return l;
            }
        }
        return null;
    }

    /** 查找将 {@code portPos} 作为 OUTPUT_PORT 持有的产线（用于实时缓存同步与数字孪生校准）。 */
    public synchronized List<ProductionLine> findLinesWithOutputPort(BlockPos3 portPos) {
        if (portPos == null) return Collections.emptyList();
        List<ProductionLine> out = new ArrayList<>();
        for (ProductionLine l : linesById.values()) {
            if (l.enabled && l.isOutputPort(portPos)) out.add(l);
        }
        return out;
    }

    // ======================== 严格区域锁定与端口隔离守卫 ========================

    /** 若 {@code pos} 是被锁定在任意 BLACK_BOX / PASSIVE / PROXY 保护区域内的机器，则返回 true。 */
    public synchronized boolean isBlockedFromPublicMachine(BlockPos3 pos) {
        return blocksMachinePart(pos, null);
    }

    /** 产线主控可用自己区域内已验证的 GT 仓室，不把同区其他机器或专用物品端口开放出去。 */
    public synchronized boolean blocksMachinePart(BlockPos3 pos, BlockPos3 controller) {
        if (pos == null) return false;
        for (ProductionLine l : linesById.values()) {
            if (controller != null && l.enabled && l.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY
                    && l.ownsMachine(controller) && !l.isInputPort(pos) && !l.isOutputPort(pos)
                    && !l.isWastePort(pos) && !l.isBufferChest(pos))
                continue;
            if (l.blocksPublicMachineAt(pos)) return true;
        }
        return false;
    }

    /** 若某个 {@link WorldStation}（或多方块结构的任意仓室/总线）被禁止公共机器借用，则返回 true。 */
    public synchronized boolean isStationBlockedFromPublicMachine(WorldStation st) {
        if (st == null) return false;
        if (isBlockedFromPublicMachine(st.pos) || isBlockedFromPublicMachine(st.telemetryPos)) return true;
        for (BlockPos3 p : st.inputBuses) if (isBlockedFromPublicMachine(p)) return true;
        for (BlockPos3 p : st.outputBuses) if (isBlockedFromPublicMachine(p)) return true;
        for (BlockPos3 p : st.inputHatches) if (isBlockedFromPublicMachine(p)) return true;
        for (BlockPos3 p : st.outputHatches) if (isBlockedFromPublicMachine(p)) return true;
        return false;
    }

    public synchronized boolean isBufferChest(BlockPos3 pos, BlockPos3 partner) {
        for (var line : linesById.values())
            if (line.isBufferChest(pos) || line.isBufferChest(partner)) return true;
        return false;
    }

    public synchronized boolean isBlockedFromPublicStorageFetch(BlockPos3 pos) {
        return isBlockedFromPublicStorageFetch(pos, null, null);
    }

    public synchronized boolean isBlockedFromPublicStorageFetch(BlockPos3 pos, BlockPos3 partner, ItemKey item) {
        if (pos == null) return false;
        for (ProductionLine l : linesById.values()) {
            if (l.blocksStorage(pos, partner, item, false)) return true;
        }
        return false;
    }

    /** 不允许过期的产线任务继续操作已移除、改绑或被其他产线保护的实体端口。 */
    public synchronized boolean ownsUsablePort(ProductionLine line, BlockPos3 pos, BlockPos3 partner) {
        if (line == null || !line.enabled || (!line.isInputPort(pos) && !line.isOutputPort(pos))) return false;
        if (line.discoveredInput()) {
            if (findSingleMachineProxy(line.machinePos) != null) return false;
        } else if (linesById.get(line.id) != line) return false;
        if (WorldStation.AE2_WIRELESS_POS.equals(pos)) return true;
        // 保存后拼成大箱时，同一条线也不能把两半当两个端口或既投又取。
        if (line.isBufferChest(pos) || line.isBufferChest(partner) || line.isInputPort(pos) && line.isOutputPort(pos)
                || partner != null && (line.isInputPort(partner) || line.isOutputPort(partner))) return false;
        boolean proxyOutput = line.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY && line.outputPorts.stream()
                .anyMatch(port -> port.pos.equals(pos) && !port.tank);
        for (ProductionLine other : linesById.values()) {
            if (other != line && other.conflictsWithBinding(pos, partner, proxyOutput)) return false;
        }
        return true;
    }

    public synchronized boolean isBlockedFromPublicDeposit(BlockPos3 pos) {
        return isBlockedFromPublicDeposit(pos, null);
    }

    public synchronized boolean isBlockedFromPublicDeposit(BlockPos3 pos, BlockPos3 partner) {
        if (pos == null) return false;
        for (ProductionLine l : linesById.values()) {
            if (l.blocksStorage(pos, partner, null, true)) return true;
        }
        return false;
    }

    /** 若 {@code pos} 位于任意已保存产线的保护区域内部，则返回 true（用于农作物收割与自动寻路安全避让）。 */
    public synchronized boolean isInsideAnyProtectedRegion(BlockPos3 pos) {
        if (pos == null) return false;
        for (ProductionLine l : linesById.values()) {
            if (l.isInsideProtectedRegion(pos)) return true;
        }
        return false;
    }

    // ======================== 自适应周期时长 EMA 学习 ========================

    public synchronized double getLearnedCycleTicks(String lineId, String recipeId, double defaultTicks) {
        String key = (lineId == null ? "" : lineId) + ":" + (recipeId == null ? "" : recipeId);
        Double val = learnedCycleTicks.get(key);
        return (val != null && val >= 10.0) ? val : defaultTicks;
    }

    public synchronized void recordObservedCycleTicks(String lineId, String recipeId, double observedTicks) {
        if (lineId == null || lineId.isEmpty() || observedTicks < 5.0 || observedTicks > 120000.0) return;
        String key = lineId + ":" + (recipeId == null ? "" : recipeId);
        Double prev = learnedCycleTicks.get(key);
        double next = (prev == null) ? observedTicks : (prev * 0.70 + observedTicks * 0.30);
        learnedCycleTicks.put(key, next);
        saveCurrent();
    }

    // ======================== 原子化持久化读写 ========================

    private void saveCurrent() {
        if (loadedWorldKey == null || loadedWorldKey.isEmpty() || loadedDim == Integer.MIN_VALUE) return;
        File f = resolveFile(loadedWorldKey, loadedDim);
        if (f != null) {
            saveToFile(f, linesById, learnedCycleTicks, removedById);
        }
    }

    private static File resolveFile(String worldKey, int dim) {
        if (worldKey == null || worldKey.isEmpty()) return null;
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null || mc.mcDataDir == null) return null;
            File dir = new File(new File(mc.mcDataDir, "config/gtnhrts"), "production_lines");
            if (!dir.exists()) dir.mkdirs();
            return new File(dir, worldKey + "_d" + dim + ".properties");
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void saveToFile(File file, Map<String, ProductionLine> lines, Map<String, Double> learnedCycles) {
        saveToFile(file, lines, learnedCycles, Map.of());
    }

    static boolean saveToFile(File file, Map<String, ProductionLine> lines, Map<String, Double> learnedCycles,
                              Map<String, ProductionLine> removed) {
        if (file == null) return false;
        Properties p = new Properties();
        writeLines(p, "line", lines);
        writeLines(p, "removed", removed);
        if (learnedCycles != null && !learnedCycles.isEmpty()) {
            int idx = 0;
            for (Map.Entry<String, Double> e : learnedCycles.entrySet()) {
                p.setProperty("cycle." + idx + ".key", e.getKey());
                p.setProperty("cycle." + idx + ".ticks", String.format(java.util.Locale.ROOT, "%.2f", e.getValue()));
                idx++;
            }
            p.setProperty("cycleCount", Integer.toString(idx));
        }

        try {
            com.gtnhrts.world.WorkspaceFiles.store(file, p, "GTNH-RTS Production Lines");
            return true;
        } catch (java.io.IOException | RuntimeException t) {
            GtnhRtsMod.LOG.warn("[ProductionLines] Save failed: {}", t.toString());
            return false;
        }
    }

    private static void writeLines(Properties p, String prefix, Map<String, ProductionLine> lines) {
        List<ProductionLine> list = new ArrayList<>(lines.values());
        p.setProperty(prefix + "Count", Integer.toString(list.size()));
        for (int i = 0; i < list.size(); i++) {
            ProductionLine l = list.get(i);
            String pre = prefix + "." + i + ".";
            p.setProperty(pre + "id", l.id);
            p.setProperty(pre + "name", l.name);
            p.setProperty(pre + "mode", l.mode.name());
            p.setProperty(pre + "enabled", Boolean.toString(l.enabled));
            p.setProperty(pre + "peers", String.join(";", l.setup.peers().stream().map(ProductionLineStore::encodePos).toList()));
            if (!l.bufferChests.isEmpty())
                p.setProperty(pre + "buffers", String.join(";", l.bufferChests.stream().map(ProductionLineStore::encodePos).toList()));
            p.setProperty(pre + "supplies", encodeItemKeys(l.setup.supplies()));
            p.setProperty(pre + "outputs", encodeItemKeys(l.setup.outputs()));
            p.setProperty(pre + "circuit", Integer.toString(l.setup.circuit()));
            if (l.setup.waste() != null) {
                p.setProperty(pre + "waste", encodePos(l.setup.waste().destination()));
                p.setProperty(pre + "trash", Boolean.toString(l.setup.waste().trash()));
                p.setProperty(pre + "wasteFluids", encodeItemKeys(l.setup.waste().fluids()));
            }
            if (l.machinePos != null) {
                p.setProperty(pre + "machinePos", encodePos(l.machinePos));
            }
            if (l.region != null) {
                p.setProperty(pre + "regionLabel", l.region.label);
                p.setProperty(pre + "regionBox", l.region.minX + "," + l.region.minY + "," + l.region.minZ
                        + "," + l.region.maxX + "," + l.region.maxY + "," + l.region.maxZ);
            }
            p.setProperty(pre + "inPortCount", Integer.toString(l.inputPorts.size()));
            for (int j = 0; j < l.inputPorts.size(); j++) {
                writePort(p, pre + "inPort." + j + ".", l.inputPorts.get(j));
            }
            p.setProperty(pre + "outPortCount", Integer.toString(l.outputPorts.size()));
            for (int j = 0; j < l.outputPorts.size(); j++) {
                writePort(p, pre + "outPort." + j + ".", l.outputPorts.get(j));
            }
            p.setProperty(pre + "recipeCount", Integer.toString(l.blackBoxRecipes.size()));
            for (int j = 0; j < l.blackBoxRecipes.size(); j++) {
                ProductionLine.LineRecipe r = l.blackBoxRecipes.get(j);
                p.setProperty(pre + "recipe." + j + ".id", r.recipeId);
                p.setProperty(pre + "recipe." + j + ".inputs", encodeItemAmounts(r.inputs));
                p.setProperty(pre + "recipe." + j + ".outputs", encodeItemAmounts(r.outputs));
            }
            p.setProperty(pre + "passiveOutputs", encodeItemKeys(l.passiveOutputs));
        }
    }

    public static void loadFromFile(File file, Map<String, ProductionLine> outLines, Map<String, Double> outCycles) {
        loadFromFile(file, outLines, outCycles, new LinkedHashMap<>());
    }

    static void loadFromFile(File file, Map<String, ProductionLine> outLines, Map<String, Double> outCycles,
                             Map<String, ProductionLine> removed) {
        if (file == null || !file.isFile()) return;
        Properties p = new Properties();
        try (InputStreamReader r = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            p.load(r);
            readLines(p, "line", outLines);
            readLines(p, "removed", removed);
            removed.keySet().removeAll(outLines.keySet());
            if (outCycles != null) {
                int cc = Integer.parseInt(p.getProperty("cycleCount", "0").trim());
                for (int i = 0; i < cc; i++) {
                    String k = p.getProperty("cycle." + i + ".key", "").trim();
                    String v = p.getProperty("cycle." + i + ".ticks", "").trim();
                    if (!k.isEmpty() && !v.isEmpty()) {
                        try {
                            outCycles.put(k, Double.parseDouble(v));
                        } catch (NumberFormatException ignored) {}
                    }
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[ProductionLines] Load failed: {}", t.toString());
        }
    }

    private static void readLines(Properties p, String prefix, Map<String, ProductionLine> outLines) {
        int lc = Integer.parseInt(p.getProperty(prefix + "Count", "0").trim());
        for (int i = 0; i < lc; i++) {
            String pre = prefix + "." + i + ".";
            String id = p.getProperty(pre + "id", "").trim();
            if (id.isEmpty()) continue;
            String name = p.getProperty(pre + "name", id).trim();
            ProductionLine.Mode mode;
            try {
                mode = ProductionLine.Mode.valueOf(p.getProperty(pre + "mode", "BLACK_BOX").trim());
            } catch (IllegalArgumentException e) {
                continue;
            }
            boolean enabled = Boolean.parseBoolean(p.getProperty(pre + "enabled", "true").trim());
            BlockPos3 machinePos = decodePos(p.getProperty(pre + "machinePos", ""));
            PassiveBlacklistStore.Region region = null;
            String rBox = p.getProperty(pre + "regionBox", "").trim();
            if (!rBox.isEmpty()) {
                String[] c = rBox.split(",");
                if (c.length == 6) {
                    region = new PassiveBlacklistStore.Region(
                            p.getProperty(pre + "regionLabel", name),
                            Integer.parseInt(c[0].trim()), Integer.parseInt(c[1].trim()), Integer.parseInt(c[2].trim()),
                            Integer.parseInt(c[3].trim()), Integer.parseInt(c[4].trim()), Integer.parseInt(c[5].trim()));
                }
            }
            int inCnt = Integer.parseInt(p.getProperty(pre + "inPortCount", "0").trim());
            List<ProductionLine.PortBinding> inPorts = new ArrayList<>();
            for (int j = 0; j < inCnt; j++) {
                ProductionLine.PortBinding pb = readPort(p, pre + "inPort." + j + ".", ProductionLine.PortRole.INPUT_PORT);
                if (pb != null) inPorts.add(pb);
            }
            int outCnt = Integer.parseInt(p.getProperty(pre + "outPortCount", "0").trim());
            List<ProductionLine.PortBinding> outPorts = new ArrayList<>();
            for (int j = 0; j < outCnt; j++) {
                ProductionLine.PortBinding pb = readPort(p, pre + "outPort." + j + ".", ProductionLine.PortRole.OUTPUT_PORT);
                if (pb != null) outPorts.add(pb);
            }
            int recCnt = Integer.parseInt(p.getProperty(pre + "recipeCount", "0").trim());
            List<ProductionLine.LineRecipe> recipes = new ArrayList<>();
            for (int j = 0; j < recCnt; j++) {
                String rid = p.getProperty(pre + "recipe." + j + ".id", "r" + j);
                List<RecipeStep.ItemAmount> ins = decodeItemAmounts(p.getProperty(pre + "recipe." + j + ".inputs", ""));
                List<RecipeStep.ItemAmount> outs = decodeItemAmounts(p.getProperty(pre + "recipe." + j + ".outputs", ""));
                if (!outs.isEmpty()) {
                    recipes.add(new ProductionLine.LineRecipe(rid, ins, outs));
                }
            }
            List<ItemKey> passiveOuts = decodeItemKeys(p.getProperty(pre + "passiveOutputs", ""));
            var peers = java.util.Arrays.stream(p.getProperty(pre + "peers", "").split(";"))
                    .map(ProductionLineStore::decodePos).filter(java.util.Objects::nonNull).distinct().toList();
            var buffers = java.util.Arrays.stream(p.getProperty(pre + "buffers", "").split(";"))
                    .map(ProductionLineStore::decodePos).filter(java.util.Objects::nonNull).distinct().toList();
            var waste = decodePos(p.getProperty(pre + "waste"));
            var sink = waste == null ? null : new ProductionLine.Waste(waste,
                    Boolean.parseBoolean(p.getProperty(pre + "trash")), decodeItemKeys(p.getProperty(pre + "wasteFluids")));
            outLines.put(id, new ProductionLine(id, name, mode, region, machinePos,
                    inPorts, outPorts, recipes, passiveOuts, enabled,
                    new ProductionLine.Setup(decodeItemKeys(p.getProperty(pre + "supplies", "")),
                            decodeItemKeys(p.getProperty(pre + "outputs", "")),
                    Integer.parseInt(p.getProperty(pre + "circuit", "-1")), sink, peers), buffers));
        }
    }

    private static void writePort(Properties p, String pre, ProductionLine.PortBinding port) {
        p.setProperty(pre + "pos", encodePos(port.pos));
        p.setProperty(pre + "label", port.label);
        if (port.tank) p.setProperty(pre + "tank", "true");
        if (port.itemsOnly) p.setProperty(pre + "itemsOnly", "true");
        if (!port.filterKeys.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (String fk : port.filterKeys) {
                if (sb.length() > 0) sb.append(';');
                sb.append(fk);
            }
            p.setProperty(pre + "filters", sb.toString());
        }
    }

    private static ProductionLine.PortBinding readPort(Properties p, String pre, ProductionLine.PortRole role) {
        BlockPos3 pos = decodePos(p.getProperty(pre + "pos", ""));
        if (pos == null) return null;
        String label = p.getProperty(pre + "label", "");
        String rawF = p.getProperty(pre + "filters", "").trim();
        Set<String> filters = new LinkedHashSet<>();
        if (!rawF.isEmpty()) {
            for (String tok : rawF.split(";")) {
                String t = tok.trim();
                if (!t.isEmpty()) filters.add(t);
            }
        }
        return new ProductionLine.PortBinding(pos, role, filters, label, Boolean.parseBoolean(p.getProperty(pre + "tank")),
                Boolean.parseBoolean(p.getProperty(pre + "itemsOnly")));
    }

    private static String encodePos(BlockPos3 pos) {
        return pos.x + "," + pos.y + "," + pos.z;
    }

    private static BlockPos3 decodePos(String raw) {
        if (raw == null) return null;
        String t = raw.trim();
        if (t.isEmpty()) return null;
        String[] p = t.split(",");
        if (p.length != 3) return null;
        try {
            return new BlockPos3(Integer.parseInt(p[0].trim()), Integer.parseInt(p[1].trim()), Integer.parseInt(p[2].trim()));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String encodeItemAmounts(List<RecipeStep.ItemAmount> list) {
        StringBuilder sb = new StringBuilder();
        for (RecipeStep.ItemAmount ia : list) {
            if (ia == null || ia.item == null) continue;
            if (sb.length() > 0) sb.append(';');
            sb.append(escape(ia.item.registryId)).append('|')
                    .append(ia.item.meta).append('|')
                    .append(ia.count).append('|')
                    .append(escape(ia.item.displayName));
        }
        return sb.toString();
    }

    private static List<RecipeStep.ItemAmount> decodeItemAmounts(String raw) {
        List<RecipeStep.ItemAmount> out = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) return out;
        for (String tok : raw.split(";")) {
            String[] p = tok.split("\\|", -1);
            if (p.length >= 3) {
                try {
                    String reg = unescape(p[0]);
                    int meta = Integer.parseInt(p[1].trim());
                    int cnt = Math.max(1, Integer.parseInt(p[2].trim()));
                    String disp = p.length >= 4 && !p[3].isEmpty() ? unescape(p[3]) : reg;
                    ItemKey key = reg.startsWith(ItemKey.FLUID_PREFIX)
                            ? ItemKey.fluid(reg.substring(ItemKey.FLUID_PREFIX.length()), disp)
                            : ItemKey.of(reg, meta, disp);
                    out.add(new RecipeStep.ItemAmount(key, cnt));
                } catch (NumberFormatException ignored) {}
            }
        }
        return out;
    }

    private static String encodeItemKeys(List<ItemKey> keys) {
        StringBuilder sb = new StringBuilder();
        for (ItemKey k : keys) {
            if (k == null) continue;
            if (sb.length() > 0) sb.append(';');
            sb.append(escape(k.registryId)).append('|')
                    .append(k.meta).append('|')
                    .append(escape(k.displayName));
        }
        return sb.toString();
    }

    private static List<ItemKey> decodeItemKeys(String raw) {
        List<ItemKey> out = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) return out;
        for (String tok : raw.split(";")) {
            String[] p = tok.split("\\|", -1);
            if (p.length >= 2) {
                try {
                    String reg = unescape(p[0]);
                    int meta = Integer.parseInt(p[1].trim());
                    String disp = p.length >= 3 && !p[2].isEmpty() ? unescape(p[2]) : reg;
                    ItemKey key = reg.startsWith(ItemKey.FLUID_PREFIX)
                            ? ItemKey.fluid(reg.substring(ItemKey.FLUID_PREFIX.length()), disp)
                            : ItemKey.of(reg, meta, disp);
                    out.add(key);
                } catch (NumberFormatException ignored) {}
            }
        }
        return out;
    }

    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("%", "%25").replace("|", "%7C").replace(";", "%3B");
    }

    private static String unescape(String s) {
        if (s == null) return "";
        return s.replace("%3B", ";").replace("%7C", "|").replace("%25", "%");
    }
}
