package com.gtnhrts.production.recipe;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 只记住普通工具的主材。现货能否使用始终由原矿辞槽和实物耐久决定。 */
public final class GtCraftTools {
    public static final String ID = "gregtech:gt.metatool.01";
    private static final String OPTION = "$craftTool/";
    private static final Type FORMAT = new TypeToken<Map<String, String>>() {}.getType();

    static boolean isPlanningKey(String key) {
        return key != null && key.startsWith(OPTION);
    }

    // GT5U IDMetaTool01。其它模式只用来识别用途、阻止递归，绝不向配方添加替代物。
    public enum Role {
        SCREWDRIVER("螺丝刀", "Screwdriver", 22, 150, 152, 154, 190),
        FILE("锉刀", "File", 18, 202, 204, 206, 184),
        HARD_HAMMER("锻造锤", "Forge hammer", 12, 130, 132, 134),
        SOFT_MALLET("软锤", "Soft mallet", 14),
        WRENCH("扳手", "Wrench", 16, 120, 122, 124),
        WIRE_CUTTER("剪线钳", "Wire cutter", 26, 196, 198, 200, 192),
        SAW("锯子", "Saw", 10, 110, 112, 114, 140, 142, 144, 188),
        CROWBAR("撬棍", "Crowbar", 20),
        MORTAR("研钵", "Mortar", 24),
        KNIFE("小刀", "Knife", 34, 36, 186),
        BRANCH_CUTTER("剪枝器", "Branch cutter", 30, 182),
        SCOOP("捕虫网", "Scoop", 28),
        PLUNGER("搋子", "Plunger", 44),
        ROLLING_PIN("擀面杖", "Rolling pin", 46);

        private final String cn, en;
        private final int standard;
        private final int[] otherModes;

        Role(String cn, String en, int standard, int... otherModes) {
            this.cn = cn;
            this.en = en;
            this.standard = standard;
            this.otherModes = otherModes;
        }

        public String title() { return zhEn(cn, en); }
        public ItemKey key() { return ItemKey.of(ID, standard, title()); }
        public boolean ordinary(ItemKey item) {
            return item != null && item.meta == standard && ID.equals(item.registryId);
        }
    }

    public static Role role(ItemKey item) {
        if (item == null || !ID.equals(item.registryId)) return null;
        for (Role role : Role.values()) {
            if (role.standard == item.meta) return role;
            for (int other : role.otherModes) if (other == item.meta) return role;
        }
        return null;
    }

    static boolean ordinaryMeta(int meta) {
        for (Role role : Role.values()) if (role.standard == meta) return true;
        return false;
    }

    public static Role roleOf(IngredientSpec spec) {
        if (spec == null || !spec.nonConsumed || spec.isProgrammedCircuit) return null;
        for (ItemKey alt : spec.alternatives) {
            Role role = role(alt);
            if (role != null && role.ordinary(alt)) return role;
        }
        return null;
    }

    public static boolean reusableSlot(RecipeStep recipe, ItemKey key) {
        return recipe.isCraftingRecipe() && recipe.inputs.stream().anyMatch(spec ->
                roleOf(spec) != null && spec.accepts(key));
    }

    /** 先在完整的配方槽中找现货，只有补做才调用这里。 */
    static List<ItemKey> replacements(IngredientSpec spec, Set<ItemKey> visiting, Predicate<ItemKey> pinned) {
        Role role = roleOf(spec);
        if (role == null && spec.alternatives.stream().noneMatch(k -> ID.equals(k.registryId))) {
            return spec.alternatives;
        }
        if (role != null && visiting.stream().anyMatch(k -> role(k) == role)) return List.of();
        var manual = spec.alternatives.stream().filter(pinned).toList();
        if (!manual.isEmpty()) return manual;
        return role == null ? List.of() : spec.alternatives.stream().filter(role::ordinary).distinct().toList();
    }

    /** 一次性分支可消耗现货。不能从混合工具格自动倒推一次性工具的生产线。 */
    static boolean requiresDisposableProduction(RecipeStep step, int batches, Map<ItemKey, Integer> stock) {
        var original = step.beforeToolSplit();
        if (original == null || !step.usesDisposableTool()) return false;
        for (int i = 0; i < step.inputs.size(); i++) {
            var input = step.inputs.get(i);
            if (input.nonConsumed || roleOf(original.inputs.get(i)) == null) continue;
            long need = (long) input.count * batches;
            for (var entry : stock.entrySet()) if (input.accepts(entry.getKey())) need -= entry.getValue();
            if (need > 0) return true;
        }
        return false;
    }

    private final Map<Role, String> materials;
    public static final GtCraftTools AUTO = new GtCraftTools(Map.of());

    private GtCraftTools(Map<Role, String> materials) { this.materials = Map.copyOf(materials); }

    public String get(Role role) { return role == null ? null : materials.get(role); }

    GtCraftTools with(Role role, String material) {
        if (java.util.Objects.equals(get(role), material)) return this;
        var copy = new EnumMap<Role, String>(Role.class);
        copy.putAll(materials);
        if (material == null) copy.remove(role);
        else copy.put(role, material);
        return copy.isEmpty() ? AUTO : new GtCraftTools(copy);
    }

    // 与配方锁定共用不可变的规划快照和缓存键。恢复旧订单时以本存档的最新选择为准。
    public Map<String, String> planningInput(Map<String, String> pins) {
        if (materials.isEmpty() && pins.keySet().stream().noneMatch(k -> k.startsWith(OPTION))) return pins;
        var result = new LinkedHashMap<>(pins);
        result.keySet().removeIf(k -> k.startsWith(OPTION));
        materials.forEach((role, material) -> result.put(OPTION + role.name(), material));
        return Collections.unmodifiableMap(result);
    }

    static GtCraftTools fromPlanningInput(Map<String, String> pins) { return decode(pins, OPTION); }

    private static GtCraftTools decode(Map<String, String> stored, String prefix) {
        if (stored == null || stored.isEmpty()) return AUTO;
        var result = new EnumMap<Role, String>(Role.class);
        for (Role role : Role.values()) {
            String material = stored.get(prefix + role.name());
            if (valid(material)) result.put(role, material);
        }
        return result.isEmpty() ? AUTO : new GtCraftTools(result);
    }

    static boolean valid(String material) {
        return material != null && !material.isBlank() && !material.contains("|") && !material.equals("_NULL");
    }

    static GtCraftTools load(File path) throws IOException {
        if (path == null || !path.exists()) return AUTO;
        try (var reader = Files.newBufferedReader(path.toPath(), StandardCharsets.UTF_8)) {
            return decode(new Gson().fromJson(reader, FORMAT), "");
        }
    }

    boolean save(File path) {
        Map<String, String> saved = new LinkedHashMap<>();
        materials.forEach((role, material) -> saved.put(role.name(), material));
        return SuccessfulRecipeRoutes.writeJson(path, saved, FORMAT);
    }

    /** 仅限制作为工具补做的配方。显式成品和玩家指定的配方走原有逻辑。 */
    boolean permits(ItemKey tool, RecipeStep recipe) {
        Role role = role(tool);
        if (role == null || !role.ordinary(tool)) return true;
        String material = get(role);
        return role.ordinary(recipe.primaryOutput) && recipe.isCraftingRecipe()
                && (material == null || material.equals(recipe.toolMaterial()));
    }

    /** 只供实际派单调用。树上展示的示例图标、显式目标和已经选定的配方都不触发询问。 */
    public Role firstChoice(ProductionPlan plan, Map<String, String> pins) {
        var node = plan.rootTree;
        if (node == null) return null;
        if (plan.success) return firstChoice(node, pins);
        // 如果订单只卡在补工具，允许先指定材料再按缺口补货。其它缺料或未核实的分支仍只做诊断。
        if (node.hasUnverifiedBranch) return null;
        while (node.missing && !node.isStationMissing() && node.recipe != null) {
            if (node.catalyst && node.recipe.toolMaterial() != null) {
                Role choice = choiceFor(node, pins);
                if (choice != null) return choice;
            }
            RecipeTreeNode gap = null;
            for (var child : node.children) if (child.missing) {
                if (gap != null) return null;
                gap = child;
            }
            if (gap == null || gap.catalyst && !node.recipe.isCraftingRecipe()) return null;
            node = gap;
        }
        return null;
    }

    private Role choiceFor(RecipeTreeNode node, Map<String, String> pins) {
        Role role = role(node.item);
        if (node.catalyst && node.recipe != null
                && role != null && role.ordinary(node.item) && get(role) == null
                && ProductionQueue.lookupPinnedValue(pins, node.item) == null) return role;
        return null;
    }

    private Role firstChoice(RecipeTreeNode node, Map<String, String> pins) {
        Role current = choiceFor(node, pins);
        if (current != null) return current;
        for (var child : node.children) {
            Role choice = firstChoice(child, pins);
            if (choice != null) return choice;
        }
        return null;
    }

    static RecipeTreeNode missingTool(RecipeTreeNode node) {
        if (node == null || !node.missing) return null;
        Role role = role(node.item);
        if (node.catalyst && role != null && role.ordinary(node.item)) return node;
        for (var child : node.children) {
            var missing = missingTool(child);
            if (missing != null) return missing;
        }
        return null;
    }
}
