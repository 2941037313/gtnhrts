package com.gtnhrts.lines;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.RecipeStep;
import com.gtnhrts.world.PassiveBlacklistStore;
import com.gtnhrts.world.StorageCacheStore;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * Pure-client persistent store for all {@link ProductionLine} definitions (Single-Machine Explicit I/O Proxies,
 * Multi-Port Black-Box Production Lines, and Output-Only Passive Production Lines), plus learned EMA cycle durations.
 *
 * <p>Persists atomically per world/server + dimension under {@code config/gtnhrts/production_lines/}.</p>
 */
public final class ProductionLineStore {
    private static final ProductionLineStore INSTANCE = new ProductionLineStore();

    private final Map<String, ProductionLine> linesById = new LinkedHashMap<>();
    /** Learned per-recipe observed cycle durations in ticks (key = lineId + ":" + recipeId). */
    private final Map<String, Double> learnedCycleTicks = new LinkedHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong revision = new java.util.concurrent.atomic.AtomicLong(1L);
    private String loadedWorldKey = "";
    private int loadedDim = Integer.MIN_VALUE;

    private ProductionLineStore() {}

    public static ProductionLineStore get() {
        return INSTANCE;
    }

    /** Monotonic revision counter bumped whenever production lines are added, updated, removed, or reloaded. */
    public long getRevision() {
        return revision.get();
    }

    private void onLinesMutated() {
        revision.incrementAndGet();
        try {
            com.gtnhrts.recipe.InGameRecipeSource.get().invalidateLineCache();
        } catch (Throwable ignored) {}
    }

    public synchronized void clearAllInMemory() {
        boolean hadAny = !linesById.isEmpty();
        linesById.clear();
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
        linesById.clear();
        learnedCycleTicks.clear();
        VirtualMachineShadowManager.get().clearAll();
        File f = resolveFile(worldKey, dim);
        if (f != null && f.isFile()) {
            loadFromFile(f, linesById, learnedCycleTicks);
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
        if (line == null || line.id.isEmpty()) return;
        linesById.put(line.id, line);
        VirtualMachineShadowManager.get().invalidateForLineUpdate(line);
        saveCurrent();
        onLinesMutated();
    }

    public synchronized boolean removeLine(String id) {
        if (id == null) return false;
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
            if (!linesById.containsKey(cand)) return cand;
        }
        return p + "_" + System.currentTimeMillis();
    }

    /** Finds an enabled {@link ProductionLine.Mode#SINGLE_MACHINE_PROXY} bound to {@code machinePos}, or null. */
    public synchronized ProductionLine findSingleMachineProxy(BlockPos3 machinePos) {
        if (machinePos == null) return null;
        for (ProductionLine l : linesById.values()) {
            if (l.enabled && l.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY && machinePos.equals(l.machinePos)) {
                return l;
            }
        }
        return null;
    }

    /** Finds a line owning {@code portPos} as an OUTPUT_PORT (for live cache sync / shadow reconciliation). */
    public synchronized List<ProductionLine> findLinesWithOutputPort(BlockPos3 portPos) {
        if (portPos == null) return Collections.emptyList();
        List<ProductionLine> out = new ArrayList<>();
        for (ProductionLine l : linesById.values()) {
            if (l.enabled && l.isOutputPort(portPos)) out.add(l);
        }
        return out;
    }

    // ======================== Strict Zone-Lock & Port Isolation Guards ========================

    /** True if {@code pos} is a machine locked inside any BLACK_BOX / PASSIVE / PROXY protected region. */
    public synchronized boolean isBlockedFromPublicMachine(BlockPos3 pos) {
        if (pos == null) return false;
        for (ProductionLine l : linesById.values()) {
            if (l.blocksPublicMachineAt(pos)) return true;
        }
        return false;
    }

    /** True if a {@link WorldStation} (or any hatch/bus of a multiblock) is blocked from public machine borrowing. */
    public synchronized boolean isStationBlockedFromPublicMachine(WorldStation st) {
        if (st == null) return false;
        if (isBlockedFromPublicMachine(st.pos)) return true;
        for (BlockPos3 p : st.inputBuses) if (isBlockedFromPublicMachine(p)) return true;
        for (BlockPos3 p : st.outputBuses) if (isBlockedFromPublicMachine(p)) return true;
        for (BlockPos3 p : st.inputHatches) if (isBlockedFromPublicMachine(p)) return true;
        for (BlockPos3 p : st.outputHatches) if (isBlockedFromPublicMachine(p)) return true;
        return false;
    }

    /** True if {@code pos} is blocked from public storage fetching (INPUT_PORTs + non-port internal storages + non-passive OUTPUT_PORTs). */
    public synchronized boolean isBlockedFromPublicStorageFetch(BlockPos3 pos) {
        if (pos == null) return false;
        for (ProductionLine l : linesById.values()) {
            if (l.blocksPublicStorageFetchAt(pos)) return true;
        }
        return false;
    }

    /** True if {@code pos} is blocked from public overflow deposit (all protected regions, INPUT_PORTs, and OUTPUT_PORTs). */
    public synchronized boolean isBlockedFromPublicDeposit(BlockPos3 pos) {
        if (pos == null) return false;
        for (ProductionLine l : linesById.values()) {
            if (l.blocksPublicDepositAt(pos)) return true;
        }
        return false;
    }

    /** True if {@code pos} lies inside any enabled line's protected region (used for Crops/Baritone safety). */
    public synchronized boolean isInsideAnyProtectedRegion(BlockPos3 pos) {
        if (pos == null) return false;
        for (ProductionLine l : linesById.values()) {
            if (l.enabled && l.isInsideProtectedRegion(pos)) return true;
        }
        return false;
    }

    // ======================== Learned Adaptive Cycle Time EMA ========================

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

    // ======================== Atomic Persistence ========================

    private void saveCurrent() {
        if (loadedWorldKey == null || loadedWorldKey.isEmpty() || loadedDim == Integer.MIN_VALUE) return;
        File f = resolveFile(loadedWorldKey, loadedDim);
        if (f != null) {
            saveToFile(f, linesById, learnedCycleTicks);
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
        if (file == null) return;
        Properties p = new Properties();
        List<ProductionLine> list = new ArrayList<>(lines.values());
        p.setProperty("lineCount", Integer.toString(list.size()));
        for (int i = 0; i < list.size(); i++) {
            ProductionLine l = list.get(i);
            String pre = "line." + i + ".";
            p.setProperty(pre + "id", l.id);
            p.setProperty(pre + "name", l.name);
            p.setProperty(pre + "mode", l.mode.name());
            p.setProperty(pre + "enabled", Boolean.toString(l.enabled));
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
        if (learnedCycles != null && !learnedCycles.isEmpty()) {
            int idx = 0;
            for (Map.Entry<String, Double> e : learnedCycles.entrySet()) {
                p.setProperty("cycle." + idx + ".key", e.getKey());
                p.setProperty("cycle." + idx + ".ticks", String.format(java.util.Locale.ROOT, "%.2f", e.getValue()));
                idx++;
            }
            p.setProperty("cycleCount", Integer.toString(idx));
        }

        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try {
            if (file.getParentFile() != null && !file.getParentFile().exists()) {
                file.getParentFile().mkdirs();
            }
            try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
                p.store(w, "GTNH-RTS Production Lines (Pure Client)");
            }
            if (file.exists() && !file.delete()) {
                GtnhRtsMod.LOG.debug("[ProductionLines] Could not delete old file before atomic replace: {}", file);
            }
            if (!tmp.renameTo(file)) {
                try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
                    p.store(w, "GTNH-RTS Production Lines (Pure Client)");
                }
                tmp.delete();
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[ProductionLines] Save failed: {}", t.toString());
        }
    }

    public static void loadFromFile(File file, Map<String, ProductionLine> outLines, Map<String, Double> outCycles) {
        if (file == null || !file.isFile()) return;
        Properties p = new Properties();
        try (InputStreamReader r = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            p.load(r);
            int lc = Integer.parseInt(p.getProperty("lineCount", "0").trim());
            for (int i = 0; i < lc; i++) {
                String pre = "line." + i + ".";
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
                outLines.put(id, new ProductionLine(id, name, mode, region, machinePos,
                        inPorts, outPorts, recipes, passiveOuts, enabled));
            }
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

    private static void writePort(Properties p, String pre, ProductionLine.PortBinding port) {
        p.setProperty(pre + "pos", encodePos(port.pos));
        p.setProperty(pre + "label", port.label);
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
        return new ProductionLine.PortBinding(pos, role, filters, label);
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
