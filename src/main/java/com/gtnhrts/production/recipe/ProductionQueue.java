package com.gtnhrts.production.recipe;

import com.gtnhrts.world.WorldStation;
import net.minecraft.item.ItemStack;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 客户端 RTS 生产队列与按物品绑定的 NEI 配方锁定注册表。
 * 与 GUI 渲染完全解耦，以便对队列增删改与重规划逻辑直接进行单元测试。
 */
public final class ProductionQueue {
    public static final class QueueEntry {
        public final String entryId = java.util.UUID.randomUUID().toString();
        public final ItemKey target;
        private final ItemStack iconStack;
        private int count;
        private String pinnedRecipeOverride;
        private List<ToolReplacement> replacements = List.of();
        private final Map<String, String> routePins = new LinkedHashMap<>();
        private volatile ProductionPlan lastPlan;

        public static final int MAX_SOLID_COUNT = 9999;
        public static final int MAX_FLUID_COUNT = 1_000_000;

        public static int maxAllowedCount(ItemKey target) {
            return (target != null && (target.isFluid() || target.isSmelteryFluid()))
                    ? MAX_FLUID_COUNT : MAX_SOLID_COUNT;
        }

        public QueueEntry(ItemKey target, ItemStack iconStack, int count) {
            this(target, iconStack, count, null);
        }

        public QueueEntry(ItemKey target, ItemStack iconStack, int count, String pinnedRecipeOverride) {
            this.target = target;
            this.iconStack = iconStack != null ? iconStack.copy() : null;
            this.count = Math.max(1, Math.min(maxAllowedCount(target), count));
            this.pinnedRecipeOverride = normalizePin(pinnedRecipeOverride);
        }

        public int getCount() {
            return count;
        }

        public boolean isToolUpgrade() {
            return !replacements.isEmpty();
        }

        public void setCount(int count) {
            if (isToolUpgrade()) return;
            int next = Math.max(1, Math.min(maxAllowedCount(target), count));
            if (next == this.count) return;
            this.count = next;
            lastPlan = null;
        }

        public void adjustCount(int delta) {
            setCount(this.count + delta);
        }

        public ItemStack getIconStack() {
            return iconStack;
        }

        public String getPinnedRecipeOverride() {
            return pinnedRecipeOverride;
        }

        public void setPinnedRecipeOverride(String machineOrRecipeId) {
            String next = normalizePin(machineOrRecipeId);
            if (java.util.Objects.equals(next, pinnedRecipeOverride)) return;
            pinnedRecipeOverride = next;
            lastPlan = null;
        }

        public ProductionPlan getLastPlan() {
            return lastPlan;
        }

        public boolean hasRoutePin(ItemKey item) {
            return routePins.containsKey(item.canonicalKey());
        }

        /** 当前订单指定的诊断路线；清除后重新使用原有钉选和自动选择。 */
        public void setRoutePin(ItemKey item, String pin) {
            String key = item.canonicalKey();
            String previous = pin == null ? routePins.remove(key) : routePins.put(key, pin);
            if (!java.util.Objects.equals(previous, pin)) lastPlan = null;
        }

        public void setLastPlan(ProductionPlan plan) {
            this.lastPlan = plan;
        }
    }

    private static String normalizePin(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static final ProductionQueue INSTANCE = new ProductionQueue();

    private final List<QueueEntry> entries = new ArrayList<>();
    /** 按产出物品规范化键记录的用户锁定 machineId 或 recipeId（从 NEI 界面点击指定）。 */
    private final Map<String, String> pinnedRecipes = new LinkedHashMap<>();
    private File manualPinsFile;
    private File disabledFile;
    private volatile DisabledRecipes disabledRecipes = DisabledRecipes.EMPTY;
    private volatile long disabledRevision;

    public DisabledRecipes disabledRecipes() { return disabledRecipes; }
    long disabledRevision() { return disabledRevision; }

    public void disableRecipe(RecipeStep step) {
        if (step != null) updateDisabledRecipes(disabledRecipes.disable(step));
    }

    public void restoreRecipe(String signature) {
        updateDisabledRecipes(disabledRecipes.restore(signature));
    }

    private void updateDisabledRecipes(DisabledRecipes next) {
        if (next == disabledRecipes) return;
        disabledRecipes = next;
        disabledRevision++;
        next.save(disabledFile);
        invalidateFrom(0);
        if (lastDiagnosticEntry != null) lastDiagnosticEntry.setLastPlan(null);
    }

    private long manualPinsRevision;
    private static final java.lang.reflect.Type PIN_MAP =
            new com.google.gson.reflect.TypeToken<Map<String, String>>() {}.getType();

    public Map<String, String> manualPins() { return Collections.unmodifiableMap(pinnedRecipes); }
    public long manualPinsRevision() { return manualPinsRevision; }

    private void saveManualPins() {
        manualPinsRevision++;
        SuccessfulRecipeRoutes.writeJson(manualPinsFile, pinnedRecipes, PIN_MAP);
        for (QueueEntry entry : entries) entry.setLastPlan(null);
        if (lastDiagnosticEntry != null) lastDiagnosticEntry.setLastPlan(null);
    }

    private Map<String, String> neiFavorites = Collections.emptyMap();
    private final SuccessfulRecipeRoutes successfulRoutes = new SuccessfulRecipeRoutes();
    private int selectedIndex = -1;

    /**
     * 纯 Java、无头安全的 NEI 配方重选生命周期规则（零 Minecraft 类依赖）。
     */
    public static final class ResolutionPolicy {
        public static final long UNOPENED_STALE_TIMEOUT_MS = 1500L;

        private ResolutionPolicy() {}

        /**
         * 判断打开某个 GUI 时是否应清除挂起的 NEI 配方选择状态。
         * 一旦离开 {@code GuiRecipe}（按 Esc 返回世界、打开背包/控制台，或上次请求根本未能打开配方界面），
         * 一律清除挂起的选择状态，确保后续打开 NEI 时绝不会卡在红色的 {@code S} 按钮模式。
         */
        public static boolean shouldClearOnGuiChange(boolean hasPending,
                                                     boolean isGuiRecipe,
                                                     boolean recipeGuiWasSeen,
                                                     long startedAtMs,
                                                     long nowMs) {
            if (!hasPending || isGuiRecipe) return false;
            if (recipeGuiWasSeen) return true;
            // 即便 GuiRecipe 从未成功打开（例如该物品没有任何配方，或用户立刻切换到了其他界面），
            // 只要在发起配方选择请求后打开了任何非 GuiRecipe 界面，即表明已退出选择流程。
            return startedAtMs <= 0L || (nowMs - startedAtMs) >= 0L;
        }

        /**
         * 当存在挂起的配方选择请求时，决定 NEI 配方卡片上按钮的实际显示模式：
         * <ul>
         *   <li>{@code KEEP_RESOLVE_ENABLED}：当前卡片能产出目标物品 -> 显示绿色可点击的 {@code [S]}</li>
         *   <li>{@code KEEP_RESOLVE_DISABLED}：当前卡片不产出目标物品，但当前合成标签页内的其他配方可以产出</li>
         *   <li>{@code FALLBACK_TO_ADD_KEEP_PENDING}：用户临时查看了用途界面或无关标签页 -> 暂时显示 {@code [R]} 并保留挂起状态</li>
         *   <li>{@code CLEAR_AND_FALLBACK_TO_ADD}：用户跳转到了其他物品的合成界面 -> 清除过期挂起状态并恢复显示 {@code [R]}</li>
         * </ul>
         */
        public enum ButtonDecision {
            NORMAL_ADD,
            KEEP_RESOLVE_ENABLED,
            KEEP_RESOLVE_DISABLED,
            FALLBACK_TO_ADD_KEEP_PENDING,
            CLEAR_AND_FALLBACK_TO_ADD
        }

        public static ButtonDecision decideButtonMode(boolean hasPending,
                                                      boolean isUsageGui,
                                                      boolean thisRecipeProducesTarget,
                                                      boolean currentHandlerProducesTarget,
                                                      boolean anyHandlerInGuiProducesTarget) {
            if (!hasPending) return ButtonDecision.NORMAL_ADD;
            if (thisRecipeProducesTarget) return ButtonDecision.KEEP_RESOLVE_ENABLED;
            if (isUsageGui) return ButtonDecision.FALLBACK_TO_ADD_KEEP_PENDING;
            if (currentHandlerProducesTarget) return ButtonDecision.KEEP_RESOLVE_DISABLED;
            if (anyHandlerInGuiProducesTarget) return ButtonDecision.FALLBACK_TO_ADD_KEEP_PENDING;
            return ButtonDecision.CLEAR_AND_FALLBACK_TO_ADD;
        }
    }

    /** 当用户在 RTS 配方树中点击某个节点以跳转到 NEI 挑选替代配方时设置。 */
    private ItemKey pendingResolutionKey;
    private ItemStack pendingResolutionStack;

    /**
     * 最近一次规划失败/缺料的生产计划快照，即使无法规划的条目已从活动队列中移除，
     * 配方树标签页也能立即打开并清晰展示具体缺少哪些材料或工作站（Bug #4）。
     */
    private QueueEntry lastDiagnosticEntry;
    private long pendingResolutionStartedAtMs;
    private boolean pendingResolutionGuiSeen;

    public ProductionQueue() {}

    public static ProductionQueue get() {
        return INSTANCE;
    }

    public List<QueueEntry> getEntries() {
        return Collections.unmodifiableList(entries);
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    public int size() {
        return entries.size();
    }

    public int getSelectedIndex() {
        if (entries.isEmpty()) return -1;
        if (selectedIndex < 0 || selectedIndex >= entries.size()) {
            selectedIndex = 0;
        }
        return selectedIndex;
    }

    public void setSelectedIndex(int idx) {
        if (entries.isEmpty()) {
            this.selectedIndex = -1;
        } else {
            this.selectedIndex = Math.max(0, Math.min(entries.size() - 1, idx));
        }
    }

    public QueueEntry getSelectedEntry() {
        int idx = getSelectedIndex();
        return idx >= 0 ? entries.get(idx) : null;
    }

    public int setOrAdd(ItemKey key, ItemStack iconStack, int count) {
        if (key == null || count <= 0) return -1;
        for (int i = 0; i < entries.size(); i++) {
            QueueEntry e = entries.get(i);
            if (!e.isToolUpgrade() && e.target.equals(key)) {
                updateCount(i, count);
                selectedIndex = i;
                return i;
            }
        }
        entries.add(new QueueEntry(key, iconStack, count));
        selectedIndex = entries.size() - 1;
        return selectedIndex;
    }

    /** 每次换件只针对一把实物。重复点击同一把工具不能追加第二单。 */
    public int addToolUpgrade(List<ToolReplacement> steps, ItemStack icon) {
        if (steps == null || steps.isEmpty() || steps.size() > 4) return -1;
        for (QueueEntry entry : entries) {
            for (ToolReplacement pending : entry.replacements) {
                if (pending.before().equals(steps.get(0).before())) return -1;
            }
        }
        QueueEntry entry = new QueueEntry(steps.get(steps.size() - 1).result(), icon, 1);
        entry.replacements = List.copyOf(steps);
        entries.add(entry);
        selectedIndex = entries.size() - 1;
        return selectedIndex;
    }

    public int addOrIncrement(ItemKey key, ItemStack iconStack, int delta) {
        if (key == null || delta <= 0) return -1;
        for (int i = 0; i < entries.size(); i++) {
            QueueEntry e = entries.get(i);
            if (!e.isToolUpgrade() && e.target.equals(key)) {
                adjustCount(i, delta);
                selectedIndex = i;
                return i;
            }
        }
        entries.add(new QueueEntry(key, iconStack, delta));
        selectedIndex = entries.size() - 1;
        return selectedIndex;
    }

    public int addWithPinnedRecipe(ItemKey key, ItemStack iconStack, int delta, String machineOrRecipeId) {
        String norm = normalizePin(machineOrRecipeId);
        if (key != null && norm != null) {
            if (!norm.equals(pinnedRecipes.put(key.canonicalKey(), norm))) saveManualPins();
        }
        int idx = addOrIncrement(key, iconStack, delta);
        if (idx >= 0 && norm != null) {
            entries.get(idx).setPinnedRecipeOverride(norm);
        }
        return idx;
    }

    /** 追加一条带独立配方锁定的全新队列任务（绝不篡改正在运行中的任务条目）。 */
    public int addNewEntryWithPinnedRecipe(ItemKey key, ItemStack iconStack, int count, String machineOrRecipeId) {
        if (key == null || count <= 0) return -1;
        String norm = normalizePin(machineOrRecipeId);
        if (norm != null) {
            if (pinnedRecipes.putIfAbsent(key.canonicalKey(), norm) == null) saveManualPins();
        }
        entries.add(new QueueEntry(key, iconStack, count, norm));
        selectedIndex = entries.size() - 1;
        return selectedIndex;
    }

    public void setEntryPinnedRecipe(int index, String machineOrRecipeId) {
        if (index < 0 || index >= entries.size()) return;
        QueueEntry entry = entries.get(index);
        String previous = entry.getPinnedRecipeOverride();
        entry.setPinnedRecipeOverride(machineOrRecipeId);
        if (!java.util.Objects.equals(previous, entry.getPinnedRecipeOverride())) invalidateFrom(index + 1);
    }

    public void useSuccessfulRecipeWorld(File dataFile) {
        successfulRoutes.useWorld(dataFile);
        File file = dataFile == null ? null : new File(dataFile.getParentFile(), dataFile.getName() + ".pins.json");
        if (java.util.Objects.equals(file, manualPinsFile)) return;
        manualPinsFile = file;
        disabledFile = dataFile == null ? null : new File(dataFile.getParentFile(), dataFile.getName() + ".disabled.json");
        disabledRecipes = DisabledRecipes.load(disabledFile);
        disabledRevision++;
        invalidateFrom(0);
        if (lastDiagnosticEntry != null) lastDiagnosticEntry.setLastPlan(null);
        pinnedRecipes.clear();
        manualPinsRevision++;
        if (file == null || !file.isFile()) return;
        try (java.io.Reader in = java.nio.file.Files.newBufferedReader(file.toPath(), java.nio.charset.StandardCharsets.UTF_8)) {
            Map<String, String> saved = new com.google.gson.Gson().fromJson(in, PIN_MAP);
            if (saved != null) saved.forEach((key, pin) -> {
                if (key != null && normalizePin(pin) != null) pinnedRecipes.put(key, pin);
            });
        } catch (java.io.IOException | com.google.gson.JsonParseException e) {
            com.gtnhrts.GtnhRtsMod.LOG.warn("Could not read recipe pins from {}", file, e);
        }
    }

    public void rememberSuccessfulRoute(ItemKey target, Map<String, String> route) {
        successfulRoutes.remember(target, route);
    }

    public Map<String, String> getSuccessfulRoute(ItemKey target) {
        return successfulRoutes.get(target);
    }

    public void forgetSuccessfulRoute(ItemKey target) {
        successfulRoutes.forget(target);
    }

    public Map<String, String> getEffectivePinnedRecipes(ItemKey target, int orderCount) {
        return disabledRecipes.activePins(getPinnedRecipes());
    }

    public Map<String, String> getEffectivePinnedRecipes(QueueEntry entry) {
        return disabledRecipes.activePins(entry == null ? getPinnedRecipes() : Collections.unmodifiableMap(manualPinsFor(entry)));
    }

    private Map<String, String> manualPinsFor(QueueEntry entry) {
        if (!entry.isToolUpgrade() && entry.pinnedRecipeOverride == null && entry.routePins.isEmpty()) return getPinnedRecipes();
        Map<String, String> manual = new LinkedHashMap<>(getPinnedRecipes());
        if (entry.target != null && entry.pinnedRecipeOverride != null) {
            manual.put(entry.target.canonicalKey(), entry.pinnedRecipeOverride);
        }
        manual.putAll(entry.routePins);
        for (ToolReplacement step : entry.replacements) manual.put(step.result().canonicalKey(), step.recipeId());
        return manual;
    }

    public int indexOfEntryId(String entryId) {
        if (entryId == null || entryId.isEmpty()) return -1;
        for (int i = 0; i < entries.size(); i++) {
            if (entryId.equals(entries.get(i).entryId)) return i;
        }
        return -1;
    }

    public QueueEntry findByEntryId(String entryId) {
        int idx = indexOfEntryId(entryId);
        return idx >= 0 ? entries.get(idx) : null;
    }

    public boolean removeByEntryId(String entryId) {
        int idx = indexOfEntryId(entryId);
        if (idx < 0) return false;
        remove(idx);
        return true;
    }

    public void adjustCount(int index, int delta) {
        if (index < 0 || index >= entries.size()) return;
        updateCount(index, entries.get(index).getCount() + delta);
    }

    private void updateCount(int index, int count) {
        QueueEntry entry = entries.get(index);
        int previous = entry.getCount();
        entry.setCount(count);
        if (previous != entry.getCount()) invalidateFrom(index + 1);
    }

    // 后面的订单使用前面订单扣料后的余额，前一单变化时不能再显示旧的“就绪”。
    private void invalidateFrom(int start) {
        for (int i = start; i < entries.size(); i++) entries.get(i).setLastPlan(null);
    }

    public void remove(int index) {
        if (index < 0 || index >= entries.size()) return;
        entries.remove(index);
        invalidateFrom(index);
        if (selectedIndex > index) selectedIndex--;
        if (entries.isEmpty()) {
            selectedIndex = -1;
        } else if (selectedIndex >= entries.size()) {
            selectedIndex = entries.size() - 1;
        }
    }

    /** 显式删除订单时一并丢弃对应诊断。执行器正常移走缺料单时仍可保留诊断。 */
    public void discardEntry(String entryId) {
        QueueEntry entry = findByEntryId(entryId);
        if (entry == null) return;
        removeByEntryId(entryId);
        if (lastDiagnosticEntry == entry || (lastDiagnosticEntry != null
                && lastDiagnosticEntry.target.equals(entry.target) && !hasQueuedTarget(entry.target))) {
            clearLastDiagnosticPlan();
        }
        if (entry.target.equals(pendingResolutionKey)) clearPendingResolution();
    }

    public boolean hasQueuedTarget(ItemKey target) {
        for (QueueEntry entry : entries) {
            if (entry.target.equals(target)) return true;
        }
        return false;
    }

    public void clear() {
        clearLastDiagnosticPlan();
        clearPendingResolution();
        entries.clear();
        selectedIndex = -1;
    }

    /**
     * Resolves a user-pinned recipe spec for {@code target} from {@code pins}, supporting exact canonical keys,
     * Tinkers' Smeltery fluid ({@code ticfluid:*}) &harr; standard fluid ({@code fluid:*}) equivalence, and
     * wildcard metadata ({@code reg@32767}) &harr; concrete metadata ({@code reg@meta}) lookups.
     */
    public static String lookupPinnedValue(Map<String, String> pins, ItemKey target) {
        if (pins == null || pins.isEmpty() || target == null) return null;
        String exact = pins.get(target.canonicalKey());
        if (exact != null && !exact.isEmpty()) return exact;

        if (target.isSmelteryFluid()) {
            String alt = pins.get(ItemKey.FLUID_PREFIX + target.getSmelteryFluidName() + "@0");
            if (alt != null && !alt.isEmpty()) return alt;
        } else if (target.isFluid()) {
            String alt = pins.get(ItemKey.SMELTERY_FLUID_PREFIX + target.getFluidName() + "@0");
            if (alt != null && !alt.isEmpty()) return alt;
        } else {
            if (target.meta != ItemKey.WILDCARD_META) {
                String wild = pins.get(target.registryId + "@" + ItemKey.WILDCARD_META);
                if (wild != null && !wild.isEmpty()) return wild;
            } else {
                String prefix = target.registryId + "@";
                for (Map.Entry<String, String> e : pins.entrySet()) {
                    if (e.getKey() != null && e.getKey().startsWith(prefix)
                            && e.getValue() != null && !e.getValue().isEmpty()) {
                        return e.getValue();
                    }
                }
            }
        }
        return null;
    }

    /**
     * True if {@code alt} has a direct non-wildcard pin in {@code pins} (used to prioritize a user-pinned
     * OreDictionary alternative such as Spruce Planks over Oak Planks or an alternate circuit).
     */
    public static boolean hasDirectPinForAlternative(Map<String, String> pins, ItemKey alt) {
        if (pins == null || pins.isEmpty() || alt == null) return false;
        String exact = pins.get(alt.canonicalKey());
        if (exact != null && !exact.isEmpty()) return true;
        if (alt.isSmelteryFluid()) {
            String fl = pins.get(ItemKey.FLUID_PREFIX + alt.getSmelteryFluidName() + "@0");
            return fl != null && !fl.isEmpty();
        }
        if (alt.isFluid()) {
            String fl = pins.get(ItemKey.SMELTERY_FLUID_PREFIX + alt.getFluidName() + "@0");
            return fl != null && !fl.isEmpty();
        }
        return false;
    }

    public void pinRecipe(ItemKey item, String machineOrRecipeId) {
        if (item == null) return;
        String norm = normalizePin(machineOrRecipeId);
        String prior = pinnedRecipes.get(item.canonicalKey());
        if (norm == null) {
            pinnedRecipes.remove(item.canonicalKey());
        } else {
            pinnedRecipes.put(item.canonicalKey(), norm);
        }
        if (!java.util.Objects.equals(prior, norm)) saveManualPins();
        for (QueueEntry e : entries) {
            if (e.target != null && ItemKeyAdapter.MatchLogic.matchesKey(e.target, item)) {
                e.setPinnedRecipeOverride(norm);
            }
        }
        if (lastDiagnosticEntry != null && lastDiagnosticEntry.target != null
                && ItemKeyAdapter.MatchLogic.matchesKey(lastDiagnosticEntry.target, item)) {
            lastDiagnosticEntry.setPinnedRecipeOverride(norm);
        }
    }

    /**
     * Records an NEI {@code [S]} recipe resolution for {@code pending} (and {@code actualOutput} when the
     * selected card produces a concrete subtype or smeltery fluid variant of {@code pending}).
     */
    public void pinRecipeResolution(ItemKey pending,
                                    ItemKey actualOutput,
                                    String pinForPending,
                                    String pinForActual) {
        if (pending == null || normalizePin(pinForPending) == null) return;
        pinRecipe(pending, pinForPending);
        if (actualOutput != null && !actualOutput.equals(pending) && normalizePin(pinForActual) != null) {
            pinRecipe(actualOutput, pinForActual);
        }
    }

    public void clearPinnedRecipes() {
        pinnedRecipes.clear();
        saveManualPins();
        for (QueueEntry e : entries) {
            e.setPinnedRecipeOverride(null);
        }
        if (lastDiagnosticEntry != null) {
            lastDiagnosticEntry.setPinnedRecipeOverride(null);
        }
    }

    public boolean unpinRecipe(String canonicalItemKey) {
        if (canonicalItemKey == null || canonicalItemKey.isEmpty()) return false;
        String old = pinnedRecipes.remove(canonicalItemKey);
        boolean removed = old != null;
        if (removed) saveManualPins();
        for (QueueEntry e : entries) {
            if (e.target != null && canonicalItemKey.equals(e.target.canonicalKey()) && e.pinnedRecipeOverride != null
                    && (old == null || old.equals(e.pinnedRecipeOverride))) {
                e.setPinnedRecipeOverride(null);
                removed = true;
            }
        }
        if (lastDiagnosticEntry != null && lastDiagnosticEntry.target != null
                && canonicalItemKey.equals(lastDiagnosticEntry.target.canonicalKey())
                && lastDiagnosticEntry.pinnedRecipeOverride != null
                && (old == null || old.equals(lastDiagnosticEntry.pinnedRecipeOverride))) {
            lastDiagnosticEntry.setPinnedRecipeOverride(null);
            removed = true;
        }
        return removed;
    }

    public Map<String, String> getPinnedRecipes() {
        if (neiFavorites.isEmpty()) return Collections.unmodifiableMap(pinnedRecipes);
        if (pinnedRecipes.isEmpty()) return neiFavorites;
        Map<String, String> merged = new LinkedHashMap<>(neiFavorites);
        merged.putAll(pinnedRecipes);
        return Collections.unmodifiableMap(merged);
    }

    /** NEI 是收藏的唯一数据源，取消爱心后下次规划立即使用新的快照。 */
    public void replaceNeiFavorites(Map<String, String> current) {
        if (neiFavorites.equals(current)) return;
        neiFavorites = Collections.unmodifiableMap(new LinkedHashMap<>(current));
        for (QueueEntry e : entries) e.setLastPlan(null);
        if (lastDiagnosticEntry != null) lastDiagnosticEntry.setLastPlan(null);
    }

    public void beginRecipeResolution(ItemKey item, ItemStack stack) {
        this.pendingResolutionKey = item;
        this.pendingResolutionStack = stack != null ? stack.copy() : null;
        this.pendingResolutionStartedAtMs = System.currentTimeMillis();
        this.pendingResolutionGuiSeen = false;
    }

    public void markResolutionGuiOpened() {
        if (this.pendingResolutionKey != null) {
            this.pendingResolutionGuiSeen = true;
        }
    }

    public boolean onGuiChanged(boolean isGuiRecipe) {
        if (isGuiRecipe) {
            markResolutionGuiOpened();
            return false;
        }
        if (ResolutionPolicy.shouldClearOnGuiChange(
                pendingResolutionKey != null,
                false,
                pendingResolutionGuiSeen,
                pendingResolutionStartedAtMs,
                System.currentTimeMillis())) {
            clearPendingResolution();
            return true;
        }
        return false;
    }

    public ItemKey getPendingResolutionKey() {
        return pendingResolutionKey;
    }

    public ItemStack getPendingResolutionStack() {
        return pendingResolutionStack;
    }

    public boolean isResolvingRecipe() {
        return pendingResolutionKey != null;
    }

    public void setLastDiagnosticPlan(QueueEntry source, ProductionPlan plan) {
        if (source == null || source.target == null || plan == null) return;
        source.setLastPlan(plan);
        this.lastDiagnosticEntry = source;
    }

    public QueueEntry getLastDiagnosticEntry() {
        return lastDiagnosticEntry;
    }

    public void clearLastDiagnosticPlan() {
        this.lastDiagnosticEntry = null;
    }

    /** 重试或补料成功时恢复原订单，保留数量和每个中间件的配方选择。 */
    public int restoreDiagnosticEntry(QueueEntry entry) {
        if (entry == null || entry != lastDiagnosticEntry) return -1;
        int index = entries.indexOf(entry);
        if (index < 0) {
            entries.add(entry);
            index = entries.size() - 1;
        }
        selectedIndex = index;
        clearLastDiagnosticPlan();
        return index;
    }

    public void clearPendingResolution() {
        this.pendingResolutionKey = null;
        this.pendingResolutionStack = null;
        this.pendingResolutionStartedAtMs = 0L;
        this.pendingResolutionGuiSeen = false;
    }

    public void replanAll(Map<ItemKey, Integer> stock, List<WorldStation> stations, IRecipeSource source) {
        replanAll(stock, stations, source, null);
    }

    public void replanAll(Map<ItemKey, Integer> stock, List<WorldStation> stations, IRecipeSource source, ItemKey fluidCellKey) {
        IRecipeSource enabledSource = disabledRecipes.applyTo(source);
        Map<ItemKey, Integer> workingStock = new LinkedHashMap<>();
        if (stock != null) {
            for (Map.Entry<ItemKey, Integer> se : stock.entrySet()) {
                if (se.getKey() != null && se.getValue() != null && se.getValue() > 0) {
                    workingStock.put(se.getKey(), se.getValue());
                }
            }
        }
        for (QueueEntry e : entries) {
            Map<String, String> effectivePins = getEffectivePinnedRecipes(e);
            ProductionPlan plan = ProductionPlanner.plan(
                    e.target, e.getCount(), true, workingStock, stations, enabledSource, effectivePins, fluidCellKey);
            e.setLastPlan(plan);
            if (plan != null && plan.success && !plan.baseResourcesUsed.isEmpty()) {
                deductBaseResources(workingStock, plan.baseResourcesUsed);
            }
        }
        if (lastDiagnosticEntry != null && lastDiagnosticEntry.target != null) {
            if (entries.contains(lastDiagnosticEntry)) {
                // 已在自己的队列位置验算过，不能再扣一次本单预留的材料。
                if (lastDiagnosticEntry.getLastPlan().success) restoreDiagnosticEntry(lastDiagnosticEntry);
                return;
            }
            Map<String, String> diagPins = getEffectivePinnedRecipes(lastDiagnosticEntry);
            ProductionPlan diagPlan = ProductionPlanner.plan(
                    lastDiagnosticEntry.target, lastDiagnosticEntry.getCount(), true,
                    workingStock, stations, enabledSource, diagPins, fluidCellKey);
            lastDiagnosticEntry.setLastPlan(diagPlan);
            if (diagPlan != null && diagPlan.success) {
                restoreDiagnosticEntry(lastDiagnosticEntry);
            }
        }
    }

    /** 纯 Java 库存扣减辅助方法：从虚拟库存中减去前序成功计划已占用的 {@code baseResourcesUsed}，供后续队列条目规划使用。 */
    public static void deductBaseResources(Map<ItemKey, Integer> workingStock, Map<ItemKey, Integer> baseUsed) {
        if (workingStock == null || workingStock.isEmpty() || baseUsed == null || baseUsed.isEmpty()) {
            return;
        }
        // 同一只氧单元同时出现在物品和流体库存中。跨订单预留也要像单笔规划一样同步扣减。
        Map<ItemKey, Integer> mirrored = ProductionPlanner.FluidContainerStockMirrorPolicy
                .initMirroredContainerCounts(workingStock);
        for (Map.Entry<ItemKey, Integer> used : baseUsed.entrySet()) {
            ItemKey usedKey = used.getKey();
            int rem = used.getValue() != null ? used.getValue() : 0;
            if (usedKey == null || rem <= 0) continue;

            Integer exact = workingStock.get(usedKey);
            if (exact != null && exact > 0) {
                int take = Math.min(exact, rem);
                workingStock.put(usedKey, exact - take);
                ProductionPlanner.FluidContainerStockMirrorPolicy.applyMirroredConsumption(
                        workingStock, mirrored, usedKey, exact, take);
                rem -= take;
            }
            if (rem <= 0) continue;

            for (Map.Entry<ItemKey, Integer> se : workingStock.entrySet()) {
                if (rem <= 0) break;
                int have = se.getValue() != null ? se.getValue() : 0;
                if (have <= 0 || se.getKey() == null) continue;
                if (se.getKey().matches(usedKey) || usedKey.matches(se.getKey())) {
                    int take = Math.min(have, rem);
                    se.setValue(have - take);
                    ProductionPlanner.FluidContainerStockMirrorPolicy.applyMirroredConsumption(
                            workingStock, mirrored, se.getKey(), have, take);
                    rem -= take;
                }
            }
        }
        workingStock.entrySet().removeIf(e -> e.getValue() == null || e.getValue() <= 0);
    }
}
