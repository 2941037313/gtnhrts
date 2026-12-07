package com.gtnhrts.recipe;

import com.gtnhrts.world.WorldStation;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Client-side RTS production queue and per-item NEI recipe pin registry.
 * Decoupled from GUI rendering so queue mutations and replanning are unit-testable.
 */
public final class ProductionQueue {
    public static final class QueueEntry {
        public final String entryId = java.util.UUID.randomUUID().toString();
        public final ItemKey target;
        private final ItemStack iconStack;
        private int count;
        private String pinnedRecipeOverride;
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

        public void setCount(int count) {
            this.count = Math.max(1, Math.min(maxAllowedCount(this.target), count));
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
            this.pinnedRecipeOverride = normalizePin(machineOrRecipeId);
        }

        public ProductionPlan getLastPlan() {
            return lastPlan;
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
    /** User-pinned machineId or recipeId per output item canonical key (set from NEI). */
    private final Map<String, String> pinnedRecipes = new LinkedHashMap<>();
    private int selectedIndex = -1;

    /**
     * Pure-Java headless-safe resolution lifecycle rules (zero Minecraft dependencies).
     */
    public static final class ResolutionPolicy {
        public static final long UNOPENED_STALE_TIMEOUT_MS = 1500L;

        private ResolutionPolicy() {}

        /**
         * Decides whether a pending NEI recipe resolution should be cleared when a GUI opens.
         * Leaving {@code GuiRecipe} (Esc to world, opening inventory/console, or stale unopened request)
         * always clears the pending resolution so future NEI views never get stuck on red {@code S} buttons.
         */
        public static boolean shouldClearOnGuiChange(boolean hasPending,
                                                     boolean isGuiRecipe,
                                                     boolean recipeGuiWasSeen,
                                                     long startedAtMs,
                                                     long nowMs) {
            if (!hasPending || isGuiRecipe) return false;
            if (recipeGuiWasSeen) return true;
            // Even if GuiRecipe never opened (e.g. item had 0 recipes or user immediately switched screens),
            // opening any non-GuiRecipe screen after a resolution request indicates we left the flow.
            return startedAtMs <= 0L || (nowMs - startedAtMs) >= 0L;
        }

        /**
         * Decides the effective button mode on an NEI recipe card while a resolution is pending:
         * <ul>
         *   <li>{@code KEEP_RESOLVE_ENABLED}: card produces target -> show green clickable {@code [S]}</li>
         *   <li>{@code KEEP_RESOLVE_DISABLED}: card does not produce target, but another recipe in this crafting tab does</li>
         *   <li>{@code FALLBACK_TO_ADD_KEEP_PENDING}: user opened a Usage GUI or unrelated tab temporarily -> show {@code [R]}</li>
         *   <li>{@code CLEAR_AND_FALLBACK_TO_ADD}: user navigated to a different item's Crafting GUI -> clear stale pending &amp; show {@code [R]}</li>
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

    /** Set when user clicks a node in the RTS Recipe Tree to pick an alternate recipe in NEI. */
    private ItemKey pendingResolutionKey;
    private ItemStack pendingResolutionStack;

    /**
     * Snapshot of the most recent failed/missing-material production plan so the Recipe Tree tab
     * can open immediately and show exactly which materials or stations are missing even if the
     * unplannable entry was removed from the active queue (Bug #4).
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
            if (e.target.equals(key)) {
                e.setCount(count);
                selectedIndex = i;
                return i;
            }
        }
        entries.add(new QueueEntry(key, iconStack, count));
        selectedIndex = entries.size() - 1;
        return selectedIndex;
    }

    public int addOrIncrement(ItemKey key, ItemStack iconStack, int delta) {
        if (key == null || delta <= 0) return -1;
        for (int i = 0; i < entries.size(); i++) {
            QueueEntry e = entries.get(i);
            if (e.target.equals(key)) {
                e.adjustCount(delta);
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
            pinnedRecipes.put(key.canonicalKey(), norm);
        }
        int idx = addOrIncrement(key, iconStack, delta);
        if (idx >= 0 && norm != null) {
            entries.get(idx).setPinnedRecipeOverride(norm);
        }
        return idx;
    }

    /** Appends a fresh distinct queue entry with its own per-entry recipe pin (never mutating a live running entry). */
    public int addNewEntryWithPinnedRecipe(ItemKey key, ItemStack iconStack, int count, String machineOrRecipeId) {
        if (key == null || count <= 0) return -1;
        String norm = normalizePin(machineOrRecipeId);
        if (norm != null) {
            pinnedRecipes.putIfAbsent(key.canonicalKey(), norm);
        }
        entries.add(new QueueEntry(key, iconStack, count, norm));
        selectedIndex = entries.size() - 1;
        return selectedIndex;
    }

    public void setEntryPinnedRecipe(int index, String machineOrRecipeId) {
        if (index < 0 || index >= entries.size()) return;
        entries.get(index).setPinnedRecipeOverride(machineOrRecipeId);
    }

    public Map<String, String> getEffectivePinnedRecipes(QueueEntry entry) {
        if (entry == null || entry.pinnedRecipeOverride == null || entry.target == null) {
            return Collections.unmodifiableMap(pinnedRecipes);
        }
        Map<String, String> merged = new LinkedHashMap<>(pinnedRecipes);
        merged.put(entry.target.canonicalKey(), entry.pinnedRecipeOverride);
        return Collections.unmodifiableMap(merged);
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
        entries.get(index).adjustCount(delta);
    }

    public void remove(int index) {
        if (index < 0 || index >= entries.size()) return;
        entries.remove(index);
        if (entries.isEmpty()) {
            selectedIndex = -1;
        } else if (selectedIndex >= entries.size()) {
            selectedIndex = entries.size() - 1;
        }
    }

    public void clear() {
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
        if (norm == null) {
            pinnedRecipes.remove(item.canonicalKey());
        } else {
            pinnedRecipes.put(item.canonicalKey(), norm);
        }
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
        if (pending != null) {
            pinRecipe(pending, pinForPending);
        }
        if (actualOutput != null && !actualOutput.equals(pending)) {
            String effActual = normalizePin(pinForActual) != null ? pinForActual : pinForPending;
            if (normalizePin(effActual) != null) {
                pinRecipe(actualOutput, effActual);
            }
        }
    }

    public void clearPinnedRecipes() {
        pinnedRecipes.clear();
        for (QueueEntry e : entries) {
            e.setPinnedRecipeOverride(null);
        }
        if (lastDiagnosticEntry != null) {
            lastDiagnosticEntry.setPinnedRecipeOverride(null);
        }
    }

    public boolean unpinRecipe(String canonicalItemKey) {
        if (canonicalItemKey == null || canonicalItemKey.isEmpty()) return false;
        boolean removed = pinnedRecipes.remove(canonicalItemKey) != null;
        for (QueueEntry e : entries) {
            if (e.target != null && canonicalItemKey.equals(e.target.canonicalKey()) && e.pinnedRecipeOverride != null) {
                e.setPinnedRecipeOverride(null);
                removed = true;
            }
        }
        if (lastDiagnosticEntry != null && lastDiagnosticEntry.target != null
                && canonicalItemKey.equals(lastDiagnosticEntry.target.canonicalKey())
                && lastDiagnosticEntry.pinnedRecipeOverride != null) {
            lastDiagnosticEntry.setPinnedRecipeOverride(null);
            removed = true;
        }
        return removed;
    }

    public Map<String, String> getPinnedRecipes() {
        return Collections.unmodifiableMap(pinnedRecipes);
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
        QueueEntry copy = new QueueEntry(source.target, source.getIconStack(), source.getCount(), source.getPinnedRecipeOverride());
        copy.setLastPlan(plan);
        this.lastDiagnosticEntry = copy;
    }

    public QueueEntry getLastDiagnosticEntry() {
        return lastDiagnosticEntry;
    }

    public void clearLastDiagnosticPlan() {
        this.lastDiagnosticEntry = null;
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
                    e.target, e.getCount(), true, workingStock, stations, source, effectivePins, fluidCellKey);
            e.setLastPlan(plan);
            if (plan != null && plan.success && !plan.baseResourcesUsed.isEmpty()) {
                deductBaseResources(workingStock, plan.baseResourcesUsed);
            }
        }
        if (lastDiagnosticEntry != null && lastDiagnosticEntry.target != null) {
            Map<String, String> diagPins = getEffectivePinnedRecipes(lastDiagnosticEntry);
            ProductionPlan diagPlan = ProductionPlanner.plan(
                    lastDiagnosticEntry.target, lastDiagnosticEntry.getCount(), true,
                    workingStock, stations, source, diagPins, fluidCellKey);
            lastDiagnosticEntry.setLastPlan(diagPlan);
            if (diagPlan != null && diagPlan.success) {
                boolean alreadyQueued = false;
                for (QueueEntry existing : entries) {
                    if (lastDiagnosticEntry.target.equals(existing.target)) {
                        alreadyQueued = true;
                        break;
                    }
                }
                if (!alreadyQueued) {
                    entries.add(lastDiagnosticEntry);
                    selectedIndex = entries.size() - 1;
                }
                lastDiagnosticEntry = null;
            }
        }
    }

    /** Pure-Java stock deduction helper subtracting a successful plan's {@code baseResourcesUsed} for subsequent queue entries. */
    public static void deductBaseResources(Map<ItemKey, Integer> workingStock, Map<ItemKey, Integer> baseUsed) {
        if (workingStock == null || workingStock.isEmpty() || baseUsed == null || baseUsed.isEmpty()) {
            return;
        }
        for (Map.Entry<ItemKey, Integer> used : baseUsed.entrySet()) {
            ItemKey usedKey = used.getKey();
            int rem = used.getValue() != null ? used.getValue() : 0;
            if (usedKey == null || rem <= 0) continue;

            Integer exact = workingStock.get(usedKey);
            if (exact != null && exact > 0) {
                int take = Math.min(exact, rem);
                if (exact - take <= 0) {
                    workingStock.remove(usedKey);
                } else {
                    workingStock.put(usedKey, exact - take);
                }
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
                    rem -= take;
                }
            }
        }
        workingStock.entrySet().removeIf(e -> e.getValue() == null || e.getValue() <= 0);
    }
}
