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
 * 客户端生产队列、按世界保存的样板和本单配方选择。
 * 与 GUI 渲染完全解耦，以便对队列增删改与重规划逻辑直接进行单元测试。
 */
public final class ProductionQueue {
    // 物品键都以 @数字 结尾。把全局模式放入规划快照，防止缓存和后台任务混用两种规则。
    private boolean requirePatterns;
    static final String MANUAL_TREE_KEY = "gtnhrts.manual-tree";
    // 沿用已保存的物品规则键。旧值 1/0 分别为只用现货、允许补做，不能按新复选框反转。
    private static final String STOCK_ONLY = "gtnhrts.stock-only/";
    private static final String MAKE_NEW = "make-new";
    private static final String PAUSED = "gtnhrts.paused/";
    /** 本单开工时直接取用的库存。只用于恢复，不能写回玩家的样板。 */
    public static final String ORDER_STOCK = "gtnhrts.order-stock";

    /** 仅对本次补方放开“仅样板”，保留现货规则、手选和已有样板。 */
    public Map<String, String> recipeSearchPins(QueueEntry row) {
        var pins = new LinkedHashMap<>(getEffectivePinnedRecipes(row));
        pins.remove(MANUAL_TREE_KEY);
        return pins;
    }

    public static Map<String, String> missingChoices(ProductionPlan plan, Map<String, String> pins) {
        var choices = new LinkedHashMap<String, String>();
        if (plan.rootTree == null) return choices;
        var pending = new java.util.ArrayDeque<RecipeTreeNode>();
        pending.add(plan.rootTree);
        while (!pending.isEmpty()) {
            var node = pending.remove();
            pending.addAll(node.children);
            var item = node == plan.rootTree ? plan.target : node.item;
            if (node.recipe == null || item == null || stockOnly(pins, item)
                    || lookupPinnedValue(pins, item) != null) continue;
            String pin = PinnedRecipeSpec.encodeIndexedChoice(node.recipe.physical());
            if (pin != null && !pin.isBlank()) choices.putIfAbsent(item.canonicalKey(), pin);
        }
        return choices;
    }

    public static boolean stockOnly(Map<String, String> pins, ItemKey item) {
        if (pins == null || item == null) return false;
        return stockRule(pins, item.canonicalKey()) || item.meta != ItemKey.WILDCARD_META
                && stockRule(pins, item.registryId + "@" + ItemKey.WILDCARD_META);
    }

    private static boolean stockRule(Map<String, String> pins, String key) {
        String rule = pins.get(STOCK_ONLY + key);
        return "1".equals(rule) || ORDER_STOCK.equals(rule) || "1".equals(pins.get(PAUSED + key));
    }

    public static boolean useStock(Map<String, String> pins, ItemKey item) {
        if (pins == null || item == null || stockOnly(pins, item)) return true;
        return !MAKE_NEW.equals(pins.get(STOCK_ONLY + item.canonicalKey()))
                && (item.meta == ItemKey.WILDCARD_META
                || !MAKE_NEW.equals(pins.get(STOCK_ONLY + item.registryId + "@" + ItemKey.WILDCARD_META)));
    }

    public static java.util.Set<ItemKey> freshInputs(Map<String, String> pins) {
        if (pins == null || !pins.containsValue(MAKE_NEW)) return java.util.Set.of();
        var items = new java.util.LinkedHashSet<ItemKey>();
        pins.forEach((key, value) -> {
            if (!MAKE_NEW.equals(value) || !key.startsWith(STOCK_ONLY)) return;
            ItemKey item = ItemKey.fromCanonicalKey(key.substring(STOCK_ONLY.length()));
            if (item != null && !stockOnly(pins, item)) items.add(item);
        });
        return items;
    }

    /** 供队列预览与恢复规划共享的在途/暂停订单分支上下文（零 Minecraft 依赖）。 */
    public record RecoveryPinContext(Map<String, String> savedPins,
                                     Map<String, String> confirmedRecipes,
                                     Map<String, String> committedRecipes) {}

    public static final class QueueEntry {
        public final String entryId;
        public final ItemKey target;
        private final ItemStack iconStack;
        private int count;
        private String pinnedRecipeOverride;
        private boolean manualTree;
        // A nested component tree edits the original saved tree, even before this component has a pattern.
        private ItemKey editorRoot;
        private List<ToolReplacement> replacements = List.of();
        private final Map<String, String> routePins = new LinkedHashMap<>();
        private final java.util.Set<String> clearedRouteKeys = new java.util.LinkedHashSet<>();
        private volatile ProductionPlan lastPlan;
        private long editVersion;
        private final java.util.Set<String> automatic = new java.util.LinkedHashSet<>();

        private Map<ItemKey, Integer> kitTargets = Map.of();
        private List<String> kitSettings = List.of();
        private String kitSnapshot;

        public boolean isKit() { return !kitTargets.isEmpty(); }
        public Map<ItemKey, Integer> kitTargets() { return kitTargets; }
        List<String> kitSettings() { return kitSettings; }
        public Map<ItemKey, Integer> manufacturingTargets() {
            return isKit() ? kitTargets : Map.of(target, 1);
        }

        public void setKitTargets(Map<ItemKey, Integer> targets) { setKit(targets, List.of()); }

        void setKit(Map<ItemKey, Integer> targets, List<String> settings) {
            if (isToolUpgrade() || INSTANCE.executing.test(this)) return;
            if (targets.isEmpty() || targets.equals(Map.of(target, 1))) targets = Map.of();
            var saved = KitItem.save(targets);
            kitTargets = KitItem.restore(saved);
            kitSnapshot = saved == null ? null : QUEUE_JSON.toJson(saved);
            kitSettings = List.copyOf(settings);
            editVersion++;
            lastPlan = null;
        }

        private Map<String, String> withKit(Map<String, String> pins) {
            if (!isKit() && !pins.containsKey(KIT)) return pins;
            var result = new LinkedHashMap<>(pins);
            if (isKit()) result.put(KIT, kitSnapshot);
            else result.remove(KIT);
            return Collections.unmodifiableMap(result);
        }

        /** Independent part drafts remember the parent's overrides, including unexpanded branches. */
        public QueueEntry partDraft(ItemKey item, int amount, RecipeTreeNode root) {
            var child = new QueueEntry(item, null, amount);
            child.editorRoot = editorRoot == null ? target : editorRoot;
            child.routePins.putAll(routePins);
            child.automatic.addAll(automatic);
            child.clearedRouteKeys.addAll(clearedRouteKeys);
            if (pinnedRecipeOverride != null) child.routePins.putIfAbsent(target.canonicalKey(), pinnedRecipeOverride);
            if (root != null) inheritBranch(this, child, root, false);
            return child;
        }

        public void mergePartEdits(QueueEntry before, QueueEntry after) {
            if (after == null || !before.target.equals(after.target) || INSTANCE.executing.test(this)) return;
            if (!java.util.Objects.equals(before.pinnedRecipeOverride, after.pinnedRecipeOverride))
                setRoutePin(after.target, after.pinnedRecipeOverride);
            var keys = new java.util.LinkedHashSet<>(before.routePins.keySet());
            keys.addAll(after.routePins.keySet());
            keys.addAll(after.clearedRouteKeys);
            for (var key : keys) {
                var pin = after.routePins.get(key);
                if (java.util.Objects.equals(before.routePins.get(key), pin)
                        && before.clearedRouteKeys.contains(key) == after.clearedRouteKeys.contains(key)
                        && before.automatic.contains(key) == after.automatic.contains(key)) continue;
                if (key.equals(target.canonicalKey())) pinnedRecipeOverride = null;
                if (pin == null) routePins.remove(key);
                else routePins.put(key, pin);
                if (after.automatic.contains(key)) automatic.add(key);
                else automatic.remove(key);
                if (after.clearedRouteKeys.contains(key)) clearedRouteKeys.add(key);
                else clearedRouteKeys.remove(key);
                editVersion++;
                lastPlan = null;
            }
        }

        public long editVersion() { return editVersion; }
        java.util.Set<String> automaticKeys() { return java.util.Set.copyOf(automatic); }

        // 保留原有的现货规则。只有玩家明确选方时才把对应自动选择升级为手选。
        public boolean applyRecommendations(long expectedVersion, Map<String, String> choices) {
            if (editVersion != expectedVersion || isToolUpgrade() || choices.isEmpty()) return false;
            for (String key : choices.keySet()) {
                if (routePins.containsKey(key) && !automatic.contains(key)
                        || pinnedRecipeOverride != null && target.canonicalKey().equals(key)) return false;
            }
            routePins.putAll(choices);
            automatic.addAll(choices.keySet());
            clearedRouteKeys.removeAll(choices.keySet());
            editVersion++;
            lastPlan = null;
            return true;
        }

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
            this(java.util.UUID.randomUUID().toString(), target, iconStack, count, pinnedRecipeOverride);
        }

        private QueueEntry(String id, ItemKey target, ItemStack iconStack, int count, String pinnedRecipeOverride) {
            this.entryId = id;
            this.target = target;
            this.iconStack = iconStack != null ? iconStack.copy() : null;
            this.count = Math.max(1, Math.min(maxAllowedCount(target), count));
            this.pinnedRecipeOverride = normalizePin(pinnedRecipeOverride);
        }

        public int getCount() {
            return count;
        }

        /** 修改数量时独立试算，保留本单的成品和分支选择，不影响原订单的数量、缓存及锁定状态。 */
        public QueueEntry previewWithCount(int amount) {
            var preview = new QueueEntry(target, iconStack, isToolUpgrade() ? 1 : amount, pinnedRecipeOverride);
            preview.kitTargets = kitTargets;
            preview.kitSettings = kitSettings;
            preview.kitSnapshot = kitSnapshot;
            preview.manualTree = manualTree;
            preview.editorRoot = editorRoot;
            preview.replacements = replacements;
            preview.routePins.putAll(routePins);
            preview.automatic.addAll(automatic);
            preview.clearedRouteKeys.addAll(clearedRouteKeys);
            return preview;
        }

        /** 显示本单指定的同矿辞产物，仍使用原始目标查找样板和恢复进度。 */
        public ItemKey displayTarget() {
            if (target == null) return null;
            String pin = routePins.getOrDefault(target.canonicalKey(), pinnedRecipeOverride);
            ItemKey output = PinnedRecipeSpec.pinnedOutputOverride(pin);
            return output == null || output.equals(target) || output.isFluid() != target.isFluid()
                    || output.isSmelteryFluid() != target.isSmelteryFluid() ? target : output;
        }

        public boolean isToolUpgrade() {
            return !replacements.isEmpty();
        }

        /** 是否用逐步编辑入口建单。旧存档保留此标记和所有手选项，自动补全统一由全局设置决定。 */
        public boolean isManualTree() {
            return manualTree;
        }

        private boolean canMerge(ItemKey key) {
            return !isKit() && !manualTree && !isToolUpgrade() && pinnedRecipeOverride == null && routePins.isEmpty() && target.equals(key);
        }

        public void setCount(int count) {
            if (isToolUpgrade() || INSTANCE.executing.test(this)) return;
            reviseTotal(count);
        }

        private void reviseTotal(int count) {
            int next = Math.max(1, Math.min(maxAllowedCount(target), count));
            if (next == this.count) return;
            this.count = next;
            editVersion++;
            lastPlan = null;
        }

        private int adjustedCount(int delta) {
            return (int) Math.min(maxAllowedCount(target), (long) count + delta);
        }

        public void adjustCount(int delta) {
            setCount(adjustedCount(delta));
        }

        public ItemStack getIconStack() {
            return iconStack != null ? iconStack : ItemKeyAdapter.toStack(target);
        }

        public String getPinnedRecipeOverride() {
            return pinnedRecipeOverride;
        }

        public void setPinnedRecipeOverride(String machineOrRecipeId) {
            String next = normalizePin(machineOrRecipeId);
            if (target != null) {
                if (next == null && pinnedRecipeOverride != null) clearedRouteKeys.add(target.canonicalKey());
                else if (next != null) clearedRouteKeys.remove(target.canonicalKey());
            }
            if (java.util.Objects.equals(next, pinnedRecipeOverride)) return;
            pinnedRecipeOverride = next;
            editVersion++;
            lastPlan = null;
        }

        public ProductionPlan getLastPlan() {
            return lastPlan;
        }

        public boolean hasRoutePin(ItemKey item) {
            return (pinnedRecipeOverride != null && item.equals(target)) || routePins.containsKey(item.canonicalKey());
        }

        /** 1 强制用现货，0 临时解除成品样板中的现货限制。与做法一起随草稿及队列保存。 */
        public void setStockOnly(ItemKey item, boolean enabled) {
            if (item == null || item.equals(target) || isToolUpgrade()) return;
            String key = item.canonicalKey();
            clearedRouteKeys.remove(key);
            routePins.remove(key);
            automatic.remove(key);
            editVersion++;
            routePins.put(STOCK_ONLY + key, enabled ? "1" : "0");
            lastPlan = null;
        }

        /** 只改本单材料的取用方式。重新勾选仍沿用刚选好的做法补缺。 */
        public void setUseStock(ItemKey item, boolean enabled) {
            if (item == null || item.equals(target) || isToolUpgrade()) return;
            editVersion++;
            routePins.put(STOCK_ONLY + item.canonicalKey(), enabled ? "0" : MAKE_NEW);
            lastPlan = null;
        }

        /** 树、NEI 和改用料共用入口。选方只指定缺口的做法，使用库存由独立开关决定。 */
        public void selectRecipe(ItemKey item, String pin) {
            setRoutePin(item, pin);
        }

        /** 同一订单中，同种物品共用一条手选路线。清除后按当前模式决定是否自动补全。 */
        public void setRoutePin(ItemKey item, String pin) {
            // 改选或撤销成品配方时，同时替换从下单入口带来的选择。
            if (item.equals(target)) setPinnedRecipeOverride(null);
            String key = item.canonicalKey();
            pin = normalizePin(pin);
            editVersion++;
            automatic.remove(key);
            boolean hadCleared = clearedRouteKeys.contains(key);
            String previous;
            if (pin == null) {
                previous = routePins.remove(key);
                clearedRouteKeys.add(key);
            } else {
                previous = routePins.put(key, pin);
                clearedRouteKeys.remove(key);
            }
            // 选方可解除旧样板的“只用库存”，但不能撤销玩家明确选择的“全部制作”。
            String rule = STOCK_ONLY + key;
            boolean clearedStockOnly = !MAKE_NEW.equals(routePins.get(rule)) && routePins.remove(rule) != null;
            if (clearedStockOnly || !java.util.Objects.equals(previous, pin)
                    || (pin == null && !hadCleared)) {
                lastPlan = null;
            }
        }

        public java.util.Set<String> clearedRouteKeys() {
            return Collections.unmodifiableSet(clearedRouteKeys);
        }

        public void clearRouteClearMarks() {
            clearedRouteKeys.clear();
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
    private final ProductionHistory history = new ProductionHistory();

    public ProductionHistory history() { return history; }

    private File queueFile;
    private com.google.gson.JsonElement lastSavedQueue;
    private static final com.google.gson.Gson QUEUE_JSON = new com.google.gson.Gson();

    /** Only intent is durable. Live GUI references, workstations, plans and run state must never be replayed. */
    private static final class SavedQueue {
        int version = 1;
        int selected;
        List<SavedEntry> rows = new ArrayList<>();
        com.google.gson.JsonElement history;
    }

    // Like tool upgrades, the order travels in the immutable planning snapshot, never in the pattern library.
    private static final String KIT = "gtnhrts.multiblock-kit";

    public static boolean isKit(Map<String, String> pins) {
        return pins != null && pins.containsKey(KIT);
    }

    public static Map<ItemKey, Integer> kitTargets(Map<String, String> pins) {
        if (!isKit(pins)) return Map.of();
        return KitItem.restore(QUEUE_JSON.fromJson(pins.get(KIT), KitItem[].class));
    }

    private static final class KitItem {
        String key, name;
        java.util.Set<String> tags;
        int quantity;

        static KitItem[] save(Map<ItemKey, Integer> items) {
            if (items.isEmpty()) return null;
            return items.entrySet().stream().map(entry -> {
                var saved = new KitItem();
                saved.key = entry.getKey().canonicalKey();
                saved.name = entry.getKey().displayName;
                saved.tags = entry.getKey().oreTags;
                saved.quantity = entry.getValue();
                return saved;
            }).toArray(KitItem[]::new);
        }

        static Map<ItemKey, Integer> restore(KitItem[] saved) {
            if (saved == null) return Map.of();
            var result = new LinkedHashMap<ItemKey, Integer>();
            for (var part : saved) {
                var k = ItemKey.fromCanonicalKey(part.key);
                if (k == null || !k.canonicalKey().equals(part.key) || part.quantity <= 0
                        || part.quantity > Integer.MAX_VALUE / QueueEntry.MAX_SOLID_COUNT || result.containsKey(k))
                    throw new IllegalArgumentException("Invalid kit part");
                result.put(new ItemKey(k.registryId, k.meta, part.name, part.tags), part.quantity);
            }
            return Collections.unmodifiableMap(result);
        }
    }

    static final class SavedEntry {
        KitItem[] kitTargets;
        List<String> kitSettings;
        String id, target, display, override;
        java.util.Set<String> tags;
        int count;
        boolean manual;
        Map<String, String> pins = new LinkedHashMap<>();
        List<String> cleared, automatic;
        List<String> results = new ArrayList<>(), upgrades = new ArrayList<>();

        SavedEntry() {}

        SavedEntry(QueueEntry entry) {
            kitTargets = KitItem.save(entry.kitTargets);
            if (!entry.kitSettings.isEmpty()) kitSettings = entry.kitSettings;
            id = entry.entryId;
            target = entry.target.canonicalKey();
            display = entry.target.displayName;
            tags = entry.target.oreTags;
            count = entry.count;
            manual = entry.manualTree;
            override = entry.pinnedRecipeOverride;
            pins.putAll(entry.routePins);
            if (!entry.automatic.isEmpty()) automatic = new ArrayList<>(entry.automatic);
            if (!entry.clearedRouteKeys.isEmpty()) cleared = new ArrayList<>(entry.clearedRouteKeys);
            for (var replacement : entry.replacements) {
                results.add(replacement.result().canonicalKey());
                upgrades.add(replacement.recipeId());
            }
        }

        QueueEntry restore() {
            var key = ItemKey.fromCanonicalKey(target);
            if (id == null || !java.util.UUID.fromString(id).toString().equals(id) || key == null
                    || !target.equals(key.canonicalKey()) || count <= 0 || count > QueueEntry.maxAllowedCount(key)
                    || upgrades.size() > 4 || upgrades.size() != results.size()) return null;
            var entry = new QueueEntry(id, new ItemKey(key.registryId, key.meta, display, tags), null, count, override);
            entry.kitTargets = KitItem.restore(kitTargets);
            if (kitTargets != null) entry.kitSnapshot = QUEUE_JSON.toJson(kitTargets);
            if (kitSettings != null) entry.kitSettings = List.copyOf(kitSettings);
            entry.manualTree = manual;
            if (pins != null) pins.forEach((k, v) -> { if (k != null && normalizePin(v) != null) entry.routePins.put(k, v); });
            if (automatic != null) {
                for (String k : automatic) if (entry.routePins.containsKey(k)) entry.automatic.add(k);
            }
            if (cleared != null) {
                for (String ck : cleared) {
                    if (ck != null && !ck.isBlank()) entry.clearedRouteKeys.add(ck);
                }
            }
            List<ToolReplacement> steps = new ArrayList<>();
            for (int i = 0; i < upgrades.size(); i++) {
                var result = ItemKey.fromCanonicalKey(results.get(i));
                if (result == null) return null;
                var step = ToolReplacement.read(result, upgrades.get(i));
                if (step == null || (!steps.isEmpty() && !steps.get(i - 1).result().equals(step.original()))) return null;
                steps.add(step);
            }
            if (!steps.isEmpty() && (count != 1 || !steps.get(steps.size() - 1).result().equals(key))) return null;
            entry.replacements = List.copyOf(steps);
            return entry;
        }
    }

    public void useQueueWorld(File file) {
        if (java.util.Objects.equals(queueFile, file)) return;
        flushQueue();
        queueFile = null;
        history.load(null);
        clear();
        queueFile = file;
        lastSavedQueue = null;
        if (file == null || !file.isFile()) return;
        try (var reader = java.nio.file.Files.newBufferedReader(file.toPath(), java.nio.charset.StandardCharsets.UTF_8)) {
            SavedQueue saved = QUEUE_JSON.fromJson(reader, SavedQueue.class);
            if (saved == null || saved.version != 1 || saved.rows == null) {
                throw new IllegalArgumentException("Invalid production queue");
            }
            var ids = new java.util.HashSet<String>();
            for (var row : saved.rows) {
                try {
                    var restored = row.restore();
                    if (restored != null && ids.add(restored.entryId)) entries.add(restored);
                } catch (RuntimeException invalidRow) {
                    com.gtnhrts.GtnhRtsMod.LOG.warn("Skipped invalid production queue row in {}", file, invalidRow);
                }
            }
            history.load(saved.history);
            setSelectedIndex(saved.selected);
            lastSavedQueue = snapshotQueue();
        } catch (java.io.IOException | RuntimeException invalid) {
            // Do not turn a parse error or an unknown format into an empty saved queue.
            queueFile = null;
            com.gtnhrts.GtnhRtsMod.LOG.warn("Could not read production queue {}", file, invalid);
        }
    }

    private com.google.gson.JsonElement snapshotQueue() {
        var snapshot = new SavedQueue();
        snapshot.selected = selectedIndex;
        snapshot.history = history.snapshot();
        for (var row : entries) snapshot.rows.add(new SavedEntry(row));
        return QUEUE_JSON.toJsonTree(snapshot);
    }

    public void flushQueue() {
        if (queueFile == null || (lastSavedQueue == null && entries.isEmpty() && history.rows().isEmpty())) return;
        var current = snapshotQueue();
        if (!current.equals(lastSavedQueue)
                && SuccessfulRecipeRoutes.writeJson(queueFile, current, com.google.gson.JsonElement.class)) {
            lastSavedQueue = current;
        }
    }
    private java.util.function.Predicate<QueueEntry> executing = row -> false;
    private java.util.function.Function<QueueEntry, RecoveryPinContext> recoveryContext = row -> null;

    /** 只在客户端队列绑定执行器。临时预览队列仍可独立使用。 */
    public void protectExecutingEntries(java.util.function.Predicate<QueueEntry> predicate) {
        executing = java.util.Objects.requireNonNull(predicate);
    }

    /** 只在客户端队列绑定执行器，使暂停/受阻订单的合成树预览与恢复规划共享同一已承诺分支。 */
    public void bindRecoveryContext(java.util.function.Function<QueueEntry, RecoveryPinContext> provider) {
        recoveryContext = java.util.Objects.requireNonNull(provider);
    }
    public record Pattern(String key, String pin, boolean fromNei, boolean preferred, boolean paused) {
        public Pattern(String key, String pin, boolean fromNei, boolean preferred) {
            this(key, pin, fromNei, preferred, false);
        }
    }

    public boolean setPatternPaused(Pattern expected, boolean paused) {
        return recipeWorld != null && library.pause(expected, paused);
    }

    public boolean isPatternPaused(ItemKey item) {
        var keys = library.pausedProducts();
        return item != null && !keys.isEmpty() && (keys.contains(item.canonicalKey())
                || keys.contains(item.registryId + "@" + ItemKey.WILDCARD_META));
    }
    private final RecipePatterns library = new RecipePatterns(this::patternsChanged);
    private File recipeWorld;
    private File toolFile;
    private GtCraftTools tools = GtCraftTools.AUTO;

    public GtCraftTools toolPreferences() { return tools; }

    /** 先写本存档，失败时保持原选项和规划。null 表示下次需要补做时重新询问。 */
    public boolean setToolPreference(GtCraftTools.Role role, String material) {
        if (role == null || material != null && !GtCraftTools.valid(material)) return false;
        GtCraftTools next = tools.with(role, material);
        if (next == tools) return true;
        if (!next.save(toolFile)) return false;
        tools = next;
        manualPinsRevision++;
        for (var row : entries) if (!executing.test(row)) row.setLastPlan(null);
        if (lastDiagnosticEntry != null) lastDiagnosticEntry.setLastPlan(null);
        return true;
    }

    private void loadToolPreferences(File dataFile) {
        toolFile = dataFile == null ? null : new File(dataFile.getParentFile(), dataFile.getName() + ".tools.json");
        try {
            tools = GtCraftTools.load(toolFile);
        } catch (java.io.IOException | com.google.gson.JsonParseException | IllegalStateException e) {
            com.gtnhrts.GtnhRtsMod.LOG.warn("Could not read crafting tool preferences from {}", toolFile, e);
            tools = GtCraftTools.AUTO;
            toolFile = null; // Leave unreadable settings intact.
        }
    }

    /** 样板按世界、产物保存。订单里的临时选择优先，不写回样板。 */
    public Map<String, String> patterns() { return library.defaults(); }
    public List<Pattern> patternChoices() { return library.choices(); }
    public Map<String, String> neiFavorites() { return library.nei(); }
    public java.io.File patternsFile() { return library.file(); }

    /** 重读当前世界的样板。发布后由 patternsChanged 使未执行订单和诊断缓存失效。 */
    public Map<String, String> reloadPatterns(boolean rebuildRecipes) {
        File file = patternsFile();
        Map<String, String> before = patterns();
        if (!library.reload(recipeWorld))
            throw new IllegalStateException("Failed to reload patterns. Current patterns kept.");
        if (rebuildRecipes) InGameRecipeSource.get().clearCache();
        com.gtnhrts.GtnhRtsMod.LOG.info("[RTS] Reloaded {} patterns from {} (rebuildRecipes={})",
                patterns().size(), file, rebuildRecipes);
        Map<String, String> diff = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : patterns().entrySet()) {
            if (!java.util.Objects.equals(e.getValue(), before.get(e.getKey()))) {
                diff.put("+" + e.getKey(), e.getValue());
            }
        }
        for (Map.Entry<String, String> e : before.entrySet()) {
            if (!patterns().containsKey(e.getKey())) diff.put("-" + e.getKey(), e.getValue());
        }
        return diff;
    }

    public String patternFor(ItemKey item) {
        return item == null ? null : patterns().get(item.canonicalKey());
    }

    public boolean savePatterns(Map<ItemKey, String> batch) {
        return savePatterns(batch, Map.of());
    }

    private boolean savePatterns(Map<ItemKey, String> batch, Map<ItemKey, String> remove) {
        if (batch == null || batch.isEmpty()) return remove.isEmpty();
        Map<String, String> selected = new LinkedHashMap<>();
        for (var e : batch.entrySet()) {
            String pin = e.getValue();
            if (e.getKey() == null || !savablePattern(pin)) return false;
            selected.put(e.getKey().canonicalKey(), pin);
        }
        Map<String, String> deletes = new LinkedHashMap<>();
        remove.forEach((item, pin) -> deletes.put(item.canonicalKey(), pin));
        return recipeWorld != null && library.save(selected, deletes);
    }

    private boolean savablePattern(String pin) {
        String identity = pin == null ? "" : PinnedRecipeSpec.recipeIdentityOf(pin);
        return !identity.isEmpty() && !disabledRecipes.entries().containsKey(identity);
    }

    /** 新建时传 null，编辑时校验网格中点选的原记录，避免覆盖同步更新过的样板。 */
    public boolean saveEditedPattern(ItemKey target, String pin, Pattern expected) {
        return recipeWorld != null && target != null && savablePattern(pin)
                && library.edit(target.canonicalKey(), pin, expected);
    }

    public boolean usesPattern(RecipeStep step) {
        return step != null && patternChoices().stream()
                .anyMatch(p -> step.successfulRouteSignature().equals(PinnedRecipeSpec.recipeIdentityOf(p.pin())));
    }

    /** Compare the complete choice, including locked ingredients, against all variants of this product. */
    public boolean hasPattern(ItemKey item, String pin) {
        if (item == null || pin == null) return false;
        String key = item.canonicalKey();
        return patternChoices().stream().anyMatch(p -> key.equals(p.key()) && RecipePatterns.same(pin, p.pin()));
    }

    public boolean savePattern(ItemKey item, String pin) {
        return item != null && pin != null && savePatterns(Map.of(item, pin));
    }

    public enum TreeSelection { TEMPORARY, SAVED, SAVE_FAILED, IGNORED }

    public boolean updatesTreePattern(QueueEntry entry, ItemKey item) {
        var local = manualPins();
        return local.containsKey(entry.target.canonicalKey()) || local.containsKey(item.canonicalKey())
                || entry.editorRoot != null && local.containsKey(entry.editorRoot.canonicalKey());
    }

    /** Only explicit edits in a tree reach here. Previews, automatic choices and quantity changes never write. */
    public TreeSelection selectTreeRecipe(QueueEntry entry, ItemKey item, String pin) {
        if (entry == null || item == null || normalizePin(pin) == null || executing.test(entry)
                || entry.isToolUpgrade()) return TreeSelection.IGNORED;
        if (!updatesTreePattern(entry, item)) {
            entry.selectRecipe(item, pin);
            return TreeSelection.TEMPORARY;
        }
        Map<ItemKey, String> batch = new LinkedHashMap<>();
        batch.put(item, pin);
        // A recipe selection explicitly releases this ingredient from the saved "stock only" list.
        var local = manualPins();
        var parents = entry.editorRoot == null ? List.of(entry.target) : List.of(entry.editorRoot, entry.target);
        for (var parent : parents) {
            if (parent.equals(item)) continue;
            String old = local.get(parent.canonicalKey());
            var only = new java.util.LinkedHashSet<>(PinnedRecipeSpec.stockOnlyInputs(old));
            if (only.remove(item.canonicalKey())) batch.put(parent, PinnedRecipeSpec.withStockOnlyInputs(old, only));
        }
        if (!savePatterns(batch)) {
            entry.selectRecipe(item, pin);
            return TreeSelection.SAVE_FAILED;
        }
        entry.setRoutePin(item, null);
        entry.setLastPlan(null);
        return TreeSelection.SAVED;
    }

    /** 显式保存当前节点和这条分支中本单手选的步骤，成功后才解除对应的临时选择。 */
    public int saveTreePatterns(QueueEntry entry, RecipeTreeNode node, ItemKey target, String selected) {
        return saveTreePatterns(entry, node, target, selected, Map.of());
    }

    /** 确认框只列这次改成现货、有单独样板、且仍在当前分支上的材料。 */
    public Map<ItemKey, String> stockOnlyDeletions(QueueEntry entry, RecipeTreeNode node) {
        Map<ItemKey, String> result = new LinkedHashMap<>();
        if (entry != null && node != null) {
            var existing = PinnedRecipeSpec.stockOnlyInputs(patternFor(node.item));
            for (var item : editedStockInputs(entry, node)) {
                if (existing.contains(item.canonicalKey())) continue;
                String pin = patternFor(item);
                if ("1".equals(entry.routePins.get(STOCK_ONLY + item.canonicalKey())) && pin != null) result.put(item, pin);
            }
        }
        return Collections.unmodifiableMap(result);
    }

    private static java.util.Set<ItemKey> editedStockInputs(QueueEntry entry, RecipeTreeNode node) {
        var inputs = new java.util.LinkedHashSet<ItemKey>();
        if (entry.routePins.isEmpty()) return inputs;
        var pending = new java.util.ArrayDeque<>(node.children);
        while (!pending.isEmpty()) {
            var child = pending.removeFirst();
            if (child.item == null || child.item.equals(entry.target)) continue;
            String key = child.item.canonicalKey();
            if (entry.routePins.containsKey(STOCK_ONLY + key) || entry.routePins.containsKey(key)) inputs.add(child.item);
            pending.addAll(child.children);
        }
        return inputs;
    }

    public int saveTreePatterns(QueueEntry entry, RecipeTreeNode node, ItemKey target, String selected,
                                Map<ItemKey, String> confirmedDeletes) {
        if (entry == null || node == null || target == null || confirmedDeletes == null) return 0;
        if (selected == null) {
            if (node.recipe == null) return 0;
            String current = lookupPinnedValue(getEffectivePinnedRecipes(entry), target);
            selected = PinnedRecipeSpec.matchesExactRecipe(node.recipe, current)
                    && !PinnedRecipeSpec.recipeIdentityOf(current).isEmpty()
                    ? current : PinnedRecipeSpec.encodeIndexedChoice(node.recipe);
        }
        Map<ItemKey, String> batch = new LinkedHashMap<>();
        // 换成另一条做法时，画面仍然显示旧分支，不能把旧用料一并写入。
        boolean current = PinnedRecipeSpec.matchesExactRecipe(node.recipe, selected);
        var edited = current ? editedStockInputs(entry, node) : java.util.Set.<ItemKey>of();
        var only = new java.util.LinkedHashSet<>(PinnedRecipeSpec.stockOnlyInputs(selected));
        for (var material : edited) {
            String key = material.canonicalKey();
            if ("1".equals(entry.routePins.get(STOCK_ONLY + key))) only.add(key);
            else only.remove(key);
        }
        if (!confirmedDeletes.isEmpty() && (!current || !stockOnlyDeletions(entry, node).equals(confirmedDeletes)))
            return 0;
        String pattern = current ? PinnedRecipeSpec.patternFromTree(node, selected) : selected;
        batch.put(target, PinnedRecipeSpec.withStockOnlyInputs(pattern, only));
        if (current && !collectManualInputs(entry, node, batch)) return 0;
        if (!savePatterns(batch, confirmedDeletes)) return 0;
        for (ItemKey item : batch.keySet()) entry.setRoutePin(item, null);
        for (ItemKey item : edited) {
            String key = STOCK_ONLY + item.canonicalKey();
            if (!MAKE_NEW.equals(entry.routePins.get(key))) entry.routePins.remove(key);
        }
        entry.setLastPlan(null);
        return batch.size();
    }

    private boolean collectManualInputs(QueueEntry entry, RecipeTreeNode parent, Map<ItemKey, String> batch) {
        for (RecipeTreeNode child : parent.children) {
            if (child == null || child.item == null) continue;
            String choice = entry.routePins.get(child.item.canonicalKey());
            if (choice != null && child.recipe != null && !PinnedRecipeSpec.matchesExactRecipe(child.recipe, choice))
                continue; // 改过做法但尚未复算，不能继续保存旧分支下面的手选步骤。
            if (savablePattern(choice)) {
                String pattern = PinnedRecipeSpec.patternFromTree(child, choice);
                if (pattern == null) return false;
                batch.putIfAbsent(child.item, pattern);
            }
            if (!collectManualInputs(entry, child, batch)) return false;
        }
        return true;
    }

    public boolean removePattern(String key, String expected) {
        return library.remove(key, expected);
    }

    private void patternsChanged() {
        manualPinsRevision++;
        for (var row : entries) if (!executing.test(row)) row.setLastPlan(null);
        if (lastDiagnosticEntry != null) lastDiagnosticEntry.setLastPlan(null);
    }

    private File disabledFile;
    private volatile DisabledRecipes disabledRecipes = DisabledRecipes.EMPTY;
    private volatile long disabledRevision;

    public DisabledRecipes disabledRecipes() { return disabledRecipes; }
    long disabledRevision() { return disabledRevision; }

    public void disableRecipe(RecipeStep step) {
        if (step != null && !usesPattern(step)) updateDisabledRecipes(disabledRecipes.disable(step));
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
    public Map<String, String> manualPins() { return library.local(); }
    public long manualPinsRevision() { return manualPinsRevision; }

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
    private ItemKey pendingParent;
    private ItemStack pendingResolutionStack;
    private QueueEntry pendingResolutionEntry;
    private boolean resolvingDraft;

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
            if (e.canMerge(key) && !executing.test(e)) {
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
            if (e.canMerge(key) && !executing.test(e)
                    && delta <= QueueEntry.maxAllowedCount(key) - e.getCount()) {
                adjustCount(i, delta);
                selectedIndex = i;
                return i;
            }
        }
        entries.add(new QueueEntry(key, iconStack, delta));
        selectedIndex = entries.size() - 1;
        return selectedIndex;
    }

    /** A detached tree stays out of the queue until confirmation. Revalidate against earlier orders on entry. */
    public int enqueueDraft(QueueEntry draft) {
        return enqueueDraft(draft, true);
    }

    public int enqueueDraft(QueueEntry draft, boolean manualTree) {
        return enqueueDraft(draft, manualTree, false);
    }

    public int enqueueDraft(QueueEntry draft, boolean manualTree, boolean pinToTop) {
        if (draft == null || draft.target == null || draft.isToolUpgrade() || findByEntryId(draft.entryId) != null)
            return -1;
        draft.editorRoot = null;
        draft.manualTree = manualTree;
        draft.setLastPlan(null);
        int index = pinToTop ? 0 : entries.size();
        while (index < entries.size() && isEntryProtected(index)) index++;
        entries.add(index, draft);
        selectedIndex = index;
        invalidateFrom(index + 1);
        return selectedIndex;
    }

    /** Insert a separate order without changing the parent's count, pins or running plan. */
    public QueueEntry enqueueChild(QueueEntry parent, RecipeTreeNode root, ItemKey target) {
        return enqueueChild(parent, root, target, null);
    }

    public QueueEntry enqueueChild(QueueEntry parent, RecipeTreeNode root, ItemKey target, RecipeTreeNode selected) {
        int count = childDemand(root, target);
        if (count == 0 || parent != null && parent.target.equals(target)) return null;
        var child = branch(parent, root, target, count, selected);
        int index = entries.indexOf(parent);
        if (index < 0) index = entries.size();
        while (index < entries.size() && executing.test(entries.get(index))) index++;
        entries.add(index, child);
        selectedIndex = index;
        invalidateFrom(index + 1);
        return child;
    }

    /** The constructor clamps the fallback quantity, including fully stocked branches. */
    public static QueueEntry childDraft(QueueEntry parent, RecipeTreeNode root, RecipeTreeNode node) {
        if (node == null || root == null || node == root || node.item == null || node.item.equals(root.item))
            return null;
        int demand = childDemand(root, node.item);
        var draft = branch(parent, root, node.item, demand > 0 ? demand : node.requiredCount, node);
        if (parent != null) draft.editorRoot = parent.editorRoot == null ? parent.target : parent.editorRoot;
        return draft;
    }

    private static QueueEntry branch(QueueEntry parent, RecipeTreeNode root, ItemKey target, int count,
                                     RecipeTreeNode selected) {
        var child = new QueueEntry(target, null, count);
        if (parent != null) child.manualTree = parent.manualTree;
        // One pin per item. If repeated occurrences use different routes, the clicked branch wins.
        if (selected != null && target.equals(selected.item)) inheritBranch(parent, child, selected, true);
        inheritBranch(parent, child, root, false);
        return child;
    }

    public static int childDemand(RecipeTreeNode root, ItemKey target) {
        if (root == null || target == null || target.equals(root.item)) return 0;
        return childDemands(root).getOrDefault(target, 0);
    }

    public static Map<ItemKey, Integer> childDemands(RecipeTreeNode root) {
        if (root == null) return Map.of();
        var totals = new java.util.HashMap<ItemKey, Integer>();
        var pending = new java.util.ArrayDeque<>(root.children);
        while (!pending.isEmpty()) {
            var node = pending.removeFirst();
            // A batch can overproduce. Only count demand still unpaid at this occurrence.
            long net = (long) node.requiredCount - node.fromStockCount - node.fromEarlierStages;
            if (net > 0 && node.item != null && !node.item.equals(root.item)) {
                long total = net + totals.getOrDefault(node.item, 0);
                totals.put(node.item, (int) Math.min(total, QueueEntry.maxAllowedCount(node.item)));
            }
            pending.addAll(node.children);
        }
        return totals;
    }

    private static void inheritBranch(QueueEntry source, QueueEntry child, RecipeTreeNode node, boolean inside) {
        inside |= child.target.equals(node.item);
        if (inside && node.item != null) {
            String key = node.item.canonicalKey();
            if (source != null && !node.item.equals(child.target) && source.routePins.containsKey(STOCK_ONLY + key))
                child.routePins.put(STOCK_ONLY + key, source.routePins.get(STOCK_ONLY + key));
            if (source != null && source.routePins.containsKey(key)) {
                child.routePins.put(key, source.routePins.get(key));
                if (source.automatic.contains(key)) child.automatic.add(key);
            } else if (source != null && source.clearedRouteKeys.contains(key)) {
                child.clearedRouteKeys.add(key);
            } else if (node.recipe != null && !"1".equals(child.routePins.get(STOCK_ONLY + key))
                    && !child.routePins.containsKey(key)) {
                String pin = PinnedRecipeSpec.encodeIndexedChoice(node.recipe.physical());
                String focused = PinnedRecipeSpec.patternFromTree(node, pin);
                child.routePins.put(key, focused == null ? pin : focused);
                child.automatic.add(key);
            }
        }
        for (var input : node.children) inheritBranch(source, child, input, inside);
    }

    /** 每棵手动树独占一单，入口带来的配方也可以通过节点菜单更换。 */
    public int addManualTreeEntry(ItemKey key, ItemStack iconStack, int count, String pin) {
        if (key == null || count <= 0) return -1;
        // 仅打开预览或加入队列不会改写样板。
        QueueEntry entry = new QueueEntry(key, iconStack, count, pin);
        entry.manualTree = true;
        // 第一层不需要查询库存或工作站。即使前一单仍在规划，玩家也能立即选根配方。
        if (requirePatterns && !entry.hasRoutePin(key) && lookupPinnedValue(patterns(), key) == null) {
            entry.setLastPlan(ProductionPlanner.waitingForSelection(key, entry.count, entry.count, Map.of()));
        }
        entries.add(entry);
        selectedIndex = entries.size() - 1;
        return selectedIndex;
    }

    public int addWithPinnedRecipe(ItemKey key, ItemStack iconStack, int delta, String machineOrRecipeId) {
        String norm = normalizePin(machineOrRecipeId);
        if (norm == null) return addOrIncrement(key, iconStack, delta);
        // 带配方的下单不能改写同名旧订单或全局偏好。
        return addNewEntryWithPinnedRecipe(key, iconStack, delta, norm);
    }

    /** 追加一条带独立配方锁定的全新队列任务（绝不篡改正在运行中的任务条目）。 */
    public int addNewEntryWithPinnedRecipe(ItemKey key, ItemStack iconStack, int count, String machineOrRecipeId) {
        if (key == null || count <= 0) return -1;
        String norm = normalizePin(machineOrRecipeId);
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
        if (java.util.Objects.equals(dataFile, recipeWorld)) return;
        recipeWorld = dataFile;
        library.load(dataFile);
        loadToolPreferences(dataFile);
        disabledFile = dataFile == null ? null : new File(dataFile.getParentFile(), dataFile.getName() + ".disabled.json");
        disabledRecipes = DisabledRecipes.load(disabledFile);
        disabledRevision++;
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

    public boolean requiresPatterns() { return requirePatterns; }

    public void setRequirePatterns(boolean required) {
        if (requirePatterns == required) return;
        requirePatterns = required;
        patternsChanged();
    }

    public Map<String, String> getEffectivePinnedRecipes(ItemKey target, int orderCount) {
        return planningPins(target == null ? patterns() : withStockRules(patterns(), target, Map.of()));
    }

    public Map<String, String> getEffectivePinnedRecipes(QueueEntry entry) {
        if (entry != null) {
            RecoveryPinContext recovery = recoveryContext.apply(entry);
            if (recovery != null) {
                return resolveRecoveryPins(entry, recovery.savedPins(),
                        recovery.confirmedRecipes(), recovery.committedRecipes());
            }
        }
        return entry == null ? planningPins(patterns()) : entry.withKit(planningPins(manualPinsFor(entry),
                entry != null && entry.target != null && entry.hasRoutePin(entry.target) ? entry.target : null));
    }

    /**
     * 为进行中受阻重试、暂停继续或重启恢复的订单解析有效配方约束：
     * 保留开工时承诺的合成树分支与只用库存约束，同时确保玩家在暂停后的明确手动重选、
     * 样板重存、只用库存切换或清除操作立即覆盖旧分支。
     */
    public Map<String, String> resolveRecoveryPins(QueueEntry entry,
                                                   Map<String, String> savedPins,
                                                   Map<String, String> confirmedRecipes,
                                                   Map<String, String> committedRecipes) {
        Map<String, String> merged = new LinkedHashMap<>();
        if (savedPins != null) {
            for (Map.Entry<String, String> e : savedPins.entrySet()) {
                String k = e.getKey();
                String v = e.getValue();
                if (k == null || v == null || MANUAL_TREE_KEY.equals(k) || k.startsWith(PAUSED)
                        || ORDER_STOCK.equals(v)
                        || GtCraftTools.isPlanningKey(k)) {
                    continue;
                }
                merged.put(k, v);
            }
        } else {
            merged.putAll(patterns());
        }

        overlayRecoveryBranchPins(merged, confirmedRecipes);
        overlayRecoveryBranchPins(merged, committedRecipes);

        ItemKey explicitProduct = null;
        if (entry != null) {
            String targetKey = entry.target == null ? null : entry.target.canonicalKey();
            boolean targetReplaced = targetKey != null
                    && (entry.clearedRouteKeys.contains(targetKey)
                    || entry.pinnedRecipeOverride != null
                    || entry.routePins.containsKey(targetKey));
            if (targetReplaced && savedPins != null) {
                String oldTargetPin = lookupPinnedValue(savedPins, entry.target);
                for (String oldStockKey : PinnedRecipeSpec.stockOnlyInputs(oldTargetPin)) {
                    merged.remove(STOCK_ONLY + oldStockKey);
                }
            }
            for (String key : entry.clearedRouteKeys) {
                merged.remove(key);
                merged.remove(STOCK_ONLY + key);
                String livePattern = patterns().get(key);
                if (livePattern != null && !stockRule(merged, key)) {
                    merged.put(key, livePattern);
                }
            }
            if (entry.target != null && entry.pinnedRecipeOverride != null) {
                merged.remove(STOCK_ONLY + targetKey);
                merged.put(targetKey, entry.pinnedRecipeOverride);
            }
            for (Map.Entry<String, String> e : entry.routePins.entrySet()) {
                String k = e.getKey();
                String v = e.getValue();
                if (k == null || v == null) continue;
                if (k.startsWith(STOCK_ONLY)) {
                    String itemKey = k.substring(STOCK_ONLY.length());
                    if ("1".equals(v)) {
                        merged.remove(itemKey);
                        merged.put(k, "1");
                    } else {
                        merged.remove(k);
                    }
                } else {
                    merged.remove(STOCK_ONLY + k);
                    merged.put(k, v);
                }
            }
            for (ToolReplacement step : entry.replacements) {
                String resultKey = step.result().canonicalKey();
                merged.remove(STOCK_ONLY + resultKey);
                merged.put(resultKey, step.recipeId());
            }
            if (entry.target != null) {
                merged = withStockRules(merged, entry.target, entry.routePins);
                if (entry.hasRoutePin(entry.target)) {
                    explicitProduct = entry.target;
                }
            }
        }
        // 玩家禁用这单已定下的做法后，不能由 activePins 删除约束再暗中改走其他做法。
        var disabled = disabledRecipes.entries();
        if (!disabled.isEmpty() && committedRecipes != null) {
            for (String key : committedRecipes.keySet()) {
                String pin = merged.get(key);
                if (pin != null && disabled.containsKey(PinnedRecipeSpec.recipeIdentityOf(pin))) {
                    merged.remove(key);
                    merged.put(STOCK_ONLY + key, ORDER_STOCK);
                }
            }
        }
        var pins = planningPins(merged, explicitProduct);
        return entry == null ? pins : entry.withKit(pins);
    }

    /** Retry only the unavailable, unstarted ingredient branches after refreshing the machines. */
    public Map<String, String> retryMissingStations(QueueEntry entry, ItemKey target, Map<String, String> pins,
                                                   Map<String, String> confirmed, java.util.Set<ItemKey> gaps) {
        if (gaps.isEmpty()) return pins;
        var retry = new LinkedHashMap<>(pins);
        var current = planningPins(entry == null ? patterns() : manualPinsFor(entry));
        for (ItemKey item : gaps) {
            String key = item.canonicalKey();
            if (target.matches(item) || !pins.containsKey(key) || stockOnly(pins, item)
                    || stockOnly(current, item) || isPatternPaused(item)
                    || lookupPinnedValue(confirmed, item) != null
                    || entry != null && entry.hasRoutePin(item) && !entry.automatic.contains(key)) continue;
            // A disabled or deleted pattern is not permission to invent a new one in pattern-only mode.
            String replacement = lookupPinnedValue(current, item);
            if (replacement != null && !replacement.equals(pins.get(key))) retry.put(key, replacement);
            else if (!requirePatterns && patternFor(item) == null) retry.remove(key);
        }
        return retry;
    }

    private static void overlayRecoveryBranchPins(Map<String, String> target, Map<String, String> branchPins) {
        if (branchPins == null || branchPins.isEmpty()) return;
        for (Map.Entry<String, String> e : branchPins.entrySet()) {
            String k = e.getKey();
            String v = e.getValue();
            if (k == null || v == null || v.isBlank() || k.startsWith(STOCK_ONLY) || k.startsWith(PAUSED)
                    || MANUAL_TREE_KEY.equals(k) || GtCraftTools.isPlanningKey(k)) {
                continue;
            }
            if (stockRule(target, k)) continue;
            ItemKey parsed = ItemKey.fromCanonicalKey(k);
            if (parsed != null && stockOnly(target, parsed)) continue;
            if (ORDER_STOCK.equals(v)) {
                target.remove(k);
                target.put(STOCK_ONLY + k, ORDER_STOCK);
            } else {
                target.put(k, v);
            }
        }
    }

    /** 旧断点可能带有上次的开关状态。保留原来的指定配方，按当前设置重新检查。 */
    public Map<String, String> planningPins(Map<String, String> chosen) {
        return planningPins(chosen, null);
    }

    private Map<String, String> planningPins(Map<String, String> chosen, ItemKey explicitProduct) {
        Map<String, String> pins = disabledRecipes.activePins(chosen);
        var paused = library.pausedProducts();
        if (!paused.isEmpty() || pins.keySet().stream().anyMatch(k -> k.startsWith(PAUSED))) {
            pins = new LinkedHashMap<>(pins);
            // 断点重算要以世界当前状态为准。主动编辑成品本身时仍可查看它的树。
            pins.keySet().removeIf(k -> k.startsWith(PAUSED));
            for (String key : paused) {
                if (explicitProduct != null && key.equals(explicitProduct.canonicalKey())) continue;
                pins.remove(key);
                pins.put(PAUSED + key, "1");
            }
        }
        if (pins.containsKey(MANUAL_TREE_KEY) != requirePatterns) {
            pins = new LinkedHashMap<>(pins);
            if (requirePatterns) pins.put(MANUAL_TREE_KEY, "1");
            else pins.remove(MANUAL_TREE_KEY);
        }
        return tools.planningInput(Collections.unmodifiableMap(pins));
    }

    /** 再做一份只沿用本单指定的成品配方，自动规划的订单仍按当前库存选配方。 */
    public String recipeForRepeat(QueueEntry entry) {
        if (entry == null || !entry.hasRoutePin(entry.target)) return null;
        return getEffectivePinnedRecipes(entry).get(entry.target.canonicalKey());
    }

    private Map<String, String> manualPinsFor(QueueEntry entry) {
        if (!entry.isToolUpgrade() && entry.pinnedRecipeOverride == null && entry.routePins.isEmpty())
            return withStockRules(patterns(), entry.target, Map.of());
        // 未存样板的草稿及从入口带入的选择可临时覆盖已有做法。
        Map<String, String> manual = new LinkedHashMap<>(patterns());
        if (entry.target != null && entry.pinnedRecipeOverride != null) {
            manual.put(entry.target.canonicalKey(), entry.pinnedRecipeOverride);
        }
        entry.routePins.forEach((key, value) -> {
            if (key.startsWith(STOCK_ONLY)) return;
            if (entry.automatic.contains(key)) manual.putIfAbsent(key, value);
            else manual.put(key, value);
        });
        for (ToolReplacement step : entry.replacements) manual.put(step.result().canonicalKey(), step.recipeId());
        return withStockRules(manual, entry.target, entry.routePins);
    }

    private static Map<String, String> withStockRules(Map<String, String> pins, ItemKey target, Map<String, String> edits) {
        if (target == null) return pins;
        var saved = PinnedRecipeSpec.stockOnlyInputs(lookupPinnedValue(pins, target));
        if (saved.isEmpty() && edits.keySet().stream().noneMatch(key -> key.startsWith(STOCK_ONLY))) return pins;
        var keys = new java.util.LinkedHashSet<>(saved);
        edits.forEach((key, value) -> {
            if (!key.startsWith(STOCK_ONLY)) keys.remove(key);
            else if ("1".equals(value)) keys.add(key.substring(STOCK_ONLY.length()));
            else keys.remove(key.substring(STOCK_ONLY.length()));
        });
        keys.remove(target.canonicalKey());
        if (keys.isEmpty() && !edits.containsValue(MAKE_NEW)) return pins;
        var result = new LinkedHashMap<>(pins);
        for (String key : keys) {
            result.remove(key);
            result.put(STOCK_ONLY + key, "1");
        }
        edits.forEach((key, value) -> {
            if (key.startsWith(STOCK_ONLY) && MAKE_NEW.equals(value)) result.put(key, value);
        });
        return result;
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
        updateCount(index, entries.get(index).adjustedCount(delta));
    }

    public boolean setCountByEntryId(String entryId, int count) {
        int index = indexOfEntryId(entryId);
        if (index < 0) return false;
        return updateCount(index, count);
    }

    /** Explicit edits change the order goal. The scheduler settles its current batch
     * against the original plan before using the new total. Never merge into a live row. */
    public boolean reviseOrderTotal(String entryId, int count) {
        int index = indexOfEntryId(entryId);
        if (index < 0) return false;
        QueueEntry row = entries.get(index);
        if (row.isToolUpgrade() || count < 1 || count > QueueEntry.maxAllowedCount(row.target)) return false;
        if (row.getCount() != count) {
            row.reviseTotal(count);
            invalidateFrom(index + 1);
            flushQueue();
        }
        return true;
    }

    /** Return the edge of the pending group without changing the position of an active order. */
    public int pendingEdge(int index, boolean first) {
        if (isEntryProtected(index)) return index;
        int step = first ? -1 : 1;
        while (canMoveEntry(index, index + step)) index += step;
        return index;
    }

    public boolean isEntryProtected(int index) {
        return index < 0 || index >= entries.size() || executing.test(entries.get(index));
    }

    public boolean canMoveEntry(int fromIndex, int toIndex) {
        if (fromIndex < 0 || fromIndex >= entries.size()
                || toIndex < 0 || toIndex >= entries.size()
                || fromIndex == toIndex) return false;
        // 跨过正在加工、规划或等待恢复的订单，也会改变它在队列里的位置。
        for (int i = Math.min(fromIndex, toIndex); i <= Math.max(fromIndex, toIndex); i++) {
            if (executing.test(entries.get(i))) return false;
        }
        return true;
    }

    public boolean moveEntry(int fromIndex, int toIndex) {
        if (!canMoveEntry(fromIndex, toIndex)) return false;
        QueueEntry moving = entries.remove(fromIndex);
        entries.add(toIndex, moving);
        if (selectedIndex == fromIndex) selectedIndex = toIndex;
        else if (fromIndex < selectedIndex && selectedIndex <= toIndex) selectedIndex--;
        else if (toIndex <= selectedIndex && selectedIndex < fromIndex) selectedIndex++;
        invalidateFrom(Math.min(fromIndex, toIndex));
        flushQueue();
        return true;
    }

    private boolean updateCount(int index, int count) {
        QueueEntry entry = entries.get(index);
        if (entry.isToolUpgrade() || executing.test(entry)) return false;
        int previous = entry.getCount();
        entry.setCount(count);
        if (previous != entry.getCount()) {
            invalidateFrom(index + 1);
            flushQueue();
        }
        return true;
    }

    // 后面的订单使用前面订单扣料后的余额，前一单变化时不能再显示旧的“就绪”。
    private void invalidateFrom(int start) {
        for (int i = start; i < entries.size(); i++) {
            QueueEntry entry = entries.get(i);
            if (!executing.test(entry)) entry.setLastPlan(null);
        }
    }

    /** 前一单换了配方，后续订单能用的库存也可能不同。 */
    public void invalidateAfter(QueueEntry entry) {
        int index = entries.indexOf(entry);
        if (index >= 0) {
            invalidateFrom(index + 1);
            flushQueue();
        }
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
        flushQueue();
    }

    /** 显式删除订单时一并丢弃对应诊断。执行器正常移走缺料单时仍可保留诊断。 */
    public void discardEntry(String entryId) {
        finishEntry(entryId, ProductionHistory.Result.CANCELLED);
    }

    public void finishEntry(String entryId, ProductionHistory.Result result) {
        QueueEntry entry = findByEntryId(entryId);
        if (entry == null) return;
        history.record(entry, result);
        removeByEntryId(entryId);
        if (lastDiagnosticEntry == entry || (lastDiagnosticEntry != null
                && lastDiagnosticEntry.target.equals(entry.target) && !hasQueuedTarget(entry.target))) {
            clearLastDiagnosticPlan();
        }
        // 从本单跳到 NEI 后订单可能已被删除。保留本单上下文直到 S 回调或关闭页面，防止晚到的点击改写全局。
        if (pendingResolutionEntry == null && entry.target.equals(pendingResolutionKey)) clearPendingResolution();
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
        flushQueue();
    }

    /** 兼容旧版用另一种流体键保存的钉选。只有配方的实际产出位置相同才能借用。 */
    private static String compatibleFluidPin(Map<String, String> pins, ItemKey target) {
        String otherKey = target.isSmelteryFluid()
                ? ItemKey.FLUID_PREFIX + target.getSmelteryFluidName() + "@0"
                : ItemKey.SMELTERY_FLUID_PREFIX + target.getFluidName() + "@0";
        String pin = pins.get(otherKey);
        if (pin == null || pin.isEmpty()) return null;
        String machine = PinnedRecipeSpec.machineIdOf(pin);
        boolean furnace = "tconstruct:smeltery".equals(machine)
                || machine.startsWith("tic_melt:") || machine.startsWith("tic_alloy:");
        return target.isSmelteryFluid() == furnace ? pin : null;
    }

    public static String lookupPinnedValue(Map<String, String> pins, ItemKey target) {
        if (pins == null || pins.isEmpty() || target == null || stockOnly(pins, target)) return null;
        String exact = pins.get(target.canonicalKey());
        if (exact != null && !exact.isEmpty()) return exact;

        if (target.isSmelteryFluid() || target.isFluid()) {
            return compatibleFluidPin(pins, target);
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
        return (alt.isSmelteryFluid() || alt.isFluid()) && compatibleFluidPin(pins, alt) != null;
    }

    /** 兼容 UI API 早期的机器或配方锁定。和编辑器共用样板库，不再写旧收藏文件。 */
    public void pinRecipe(ItemKey item, String machineOrRecipeId) {
        if (item == null) return;
        String pin = normalizePin(machineOrRecipeId);
        if (pin == null) unpinRecipe(item.canonicalKey());
        else library.save(Map.of(item.canonicalKey(), pin));
    }

    /**
     * Records an NEI {@code [S]} recipe resolution for {@code pending} (and {@code actualOutput} when the
     * selected card produces a concrete subtype or smeltery fluid variant of {@code pending}).
     */
    public TreeSelection pinRecipeResolution(ItemKey pending,
                                    ItemKey actualOutput,
                                    String pinForPending,
                                    String pinForActual) {
        if (pending == null || normalizePin(pinForPending) == null) return TreeSelection.IGNORED;
        if (pendingResolutionEntry != null) {
            QueueEntry entry = pendingResolutionEntry;
            int index = entries.indexOf(entry);
            if (!canResolve(pending) || (index < 0 && entry != lastDiagnosticEntry && !resolvingDraft))
                return TreeSelection.IGNORED;
            // 只记录树里点击的目标。通配元数据和同名流体由 lookupPinnedValue 映射，避免撤销时残留第二条锁。
            var result = selectTreeRecipe(entry, pending, pinForPending);
            if (result != TreeSelection.IGNORED) invalidateAfter(entry);
            return result;
        }
        // 旧诊断入口直接提交目标配方，没有 beginRecipeResolution 上下文。
        // 只有唯一的缺料单可接收这次选择。
        if (pendingResolutionKey == null && entries.isEmpty() && lastDiagnosticEntry != null
                && pending.equals(lastDiagnosticEntry.target)) {
            return selectTreeRecipe(lastDiagnosticEntry, pending, pinForPending);
        }
        pinRecipe(pending, pinForPending);
        if (actualOutput != null && !actualOutput.equals(pending) && normalizePin(pinForActual) != null) {
            pinRecipe(actualOutput, pinForActual);
        }
        return normalizePin(pinForPending).equals(patternFor(pending)) ? TreeSelection.SAVED : TreeSelection.SAVE_FAILED;
    }

    public void clearPinnedRecipes() { library.clearLocal(); }

    public boolean unpinRecipe(String canonicalItemKey) {
        return canonicalItemKey != null && library.remove(canonicalItemKey, manualPins().get(canonicalItemKey));
    }

    public Map<String, String> getPinnedRecipes() { return patterns(); }

    /** 在一次完整的 NEI 扫描后提交，未匹配的卡片不会阻塞正常规划。 */
    public boolean replaceNeiFavorites(Map<String, String> current) {
        return library.sync(current);
    }

    public void beginRecipeResolution(ItemKey item, ItemStack stack) {
        beginRecipeResolution(null, item, stack);
    }

    public void beginRecipeResolution(QueueEntry entry, ItemKey item, ItemStack stack) {
        this.resolvingDraft = false;
        this.pendingResolutionEntry = entry;
        this.pendingResolutionKey = item;
        this.pendingParent = null;
        this.pendingResolutionStack = stack != null ? stack.copy() : null;
        this.pendingResolutionStartedAtMs = System.currentTimeMillis();
        this.pendingResolutionGuiSeen = false;
    }

    /** Keep a reference to the detached tree while the player chooses a recipe in NEI. */
    public void beginDraftResolution(QueueEntry entry, ItemKey item, ItemStack stack) {
        if (entry == null || item == null || entries.contains(entry)) return;
        beginRecipeResolution(entry, item, stack);
        resolvingDraft = true;
    }

    public QueueEntry pendingDraft() {
        return resolvingDraft ? pendingResolutionEntry : null;
    }

    public QueueEntry pendingOrder() { return pendingResolutionEntry; }

    /** U can show a recipe for the immediate consumer of this particular occurrence in the tree. */
    public void beginTreeResolution(QueueEntry order, ItemKey item, ItemStack stack, ItemKey parent, boolean draft) {
        if (order == null || item == null) return;
        if (parent != null && (parent.equals(item) || !parent.equals(order.target) && isPatternPaused(parent))) parent = null;
        if (!item.equals(order.target) && isPatternPaused(item)) {
            if (parent == null) return;
            item = parent;
            parent = null;
            stack = null;
        }
        if (draft) beginDraftResolution(order, item, stack);
        else beginRecipeResolution(order, item, stack);
        if (pendingResolutionEntry == order) pendingParent = parent;
    }

    public ItemKey pendingParent() { return pendingParent; }

    public boolean canResolve(ItemKey key) {
        return key != null && (key.equals(pendingResolutionKey) || key.equals(pendingParent));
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
        this.resolvingDraft = false;
        this.pendingResolutionEntry = null;
        this.pendingResolutionKey = null;
        this.pendingParent = null;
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
            reservePlan(workingStock, plan);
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

    public static Map<ItemKey, Integer> reservedForShortage(ProductionPlan plan) {
        Map<ItemKey, Integer> reserve = new LinkedHashMap<>();
        if (plan != null && plan.rootTree != null) {
            // 缺工具或耐久不足时还没有投料。单独缺工具的诊断分支不能占走后单能用的原料。
            if (!plan.success && plan.rootTree.children.stream().anyMatch(child -> child.catalyst && child.missing)
                    && plan.rootTree.children.stream().noneMatch(child -> !child.catalyst && child.missing))
                return reserve;
            for (var child : plan.rootTree.children) keepStock(child, reserve);
        }
        return reserve;
    }

    private static void keepStock(RecipeTreeNode node, Map<ItemKey, Integer> reserve) {
        int actual = node.fromStockCount;
        if (actual > 0 && !node.catalyst && node.item != null)
            reserve.merge(node.item, actual, (a, b) -> (int) Math.min(Integer.MAX_VALUE, (long) a + b));
        for (var child : node.children) keepStock(child, reserve);
    }

    /** 队列预览和逐单规划共用一份余量。工具仍可复用，但不能把同几次耐久分给两个订单。 */
    public static void reservePlan(Map<ItemKey, Integer> workingStock, ProductionPlan plan) {
        if (plan == null || workingStock == null || workingStock.isEmpty()) return;
        if (!plan.success) {
            deductBaseResources(workingStock, reservedForShortage(plan));
            return;
        }
        deductBaseResources(workingStock, plan.baseResourcesUsed, plan.stages);
        reserveToolUses(workingStock, plan.stages);
    }

    /** 同一工作台连续制作与队列预留都要扣减可确认的工具耐久。 */
    public static void reserveToolUses(Map<ItemKey, Integer> workingStock, List<ProductionPlan.PlannedStage> stages) {
        Map<ItemKey, Long> used = new LinkedHashMap<>();
        for (var stage : stages) {
            if (stage.requiredTools.isEmpty() || stage.recipe == null
                    || !(stage.recipe.isCraftingRecipe() || stage.recipe.isTreeFarm())) continue;
            for (ItemKey tool : stage.requiredTools) used.merge(tool, (long) stage.batches, Long::sum);
        }
        if (used.isEmpty()) return;
        // ItemKey 的相等性不含耐久，直接 put 会保留原来的键对象。
        List<ItemKey> tools = new ArrayList<>();
        for (ItemKey item : workingStock.keySet()) {
            if (item != null && item.remainingCraftUses >= 0 && used.containsKey(item)) tools.add(item);
        }
        for (ItemKey tool : tools) {
            int left = (int) Math.max(0L, tool.remainingCraftUses - used.get(tool));
            int count = workingStock.remove(tool);
            workingStock.put(tool.withCraftUses(left), count);
        }
    }

    /** 从虚拟库存中减去前序成功计划已占用的原料，供后续队列条目规划使用。 */
    public static void deductBaseResources(Map<ItemKey, Integer> workingStock, Map<ItemKey, Integer> baseUsed) {
        deductBaseResources(workingStock, baseUsed, List.of());
    }

    private static void deductBaseResources(Map<ItemKey, Integer> workingStock, Map<ItemKey, Integer> baseUsed,
                                            List<ProductionPlan.PlannedStage> stages) {
        if (workingStock == null || workingStock.isEmpty() || baseUsed == null || baseUsed.isEmpty()) {
            return;
        }
        // 同一只氧单元同时出现在物品和流体库存中。跨订单预留也要像单笔规划一样同步扣减。
        Map<ItemKey, Integer> mirrored = ProductionPlanner.FluidContainerStockMirrorPolicy
                .initMirroredContainerCounts(workingStock);
        // 先保留配方点名的实物，再扣通配材料和散装流体，避免供液提前占用唯一一只指定满桶。
        var reservations = new ArrayList<>(baseUsed.entrySet());
        reservations.sort(java.util.Comparator.comparingInt(entry -> {
            ItemKey key = entry.getKey();
            if (key == null || key.isFluid()) return 2;
            return key.meta == ItemKey.WILDCARD_META ? 1 : 0;
        }));
        for (Map.Entry<ItemKey, Integer> used : reservations) {
            ItemKey usedKey = used.getKey();
            int rem = used.getValue() != null ? used.getValue() : 0;
            if (usedKey == null || rem <= 0) continue;

            Integer exact = workingStock.get(usedKey);
            if (exact != null && exact > 0) {
                int take = Math.min(exact, rem);
                workingStock.put(usedKey, exact - take);
                if (usedKey.isFluid() && exact > take) {
                    // 以当前订单开始前的实物分装为准，不能复用旧订单中同名流体的观测值。
                    var current = workingStock.keySet().stream().filter(usedKey::equals).findFirst().orElse(usedKey);
                    int left = take;
                    // 两道工序可能分别选中不同单元，直接合计会让下一单看到错误的单件余量。
                    if (!stages.isEmpty() && current.canMeterFromCell(1)) {
                        for (var stage : stages) {
                            int total = stage.consumedInputs.getOrDefault(usedKey, 0);
                            int amount = Math.min(left, total);
                            if (amount <= 0) continue;
                            int perBatch = stage.batches > 0
                                    && current.canMeterFromCell(total, SolidifierCycle.standardCapacity(stage.station))
                                    && SolidifierCycle.canMeter(stage.station, stage.recipe) ? total / stage.batches : 0;
                            current = current.reserveCarriedFluid(workingStock, amount, perBatch);
                            left -= amount;
                            if (left == 0) break;
                        }
                    }
                    current.reserveCarriedFluid(workingStock, left, 0);
                }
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
