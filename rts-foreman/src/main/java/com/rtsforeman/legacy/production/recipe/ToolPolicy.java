package com.rtsforeman.legacy.production.recipe;

import com.google.gson.*;
import java.util.*;

/** Immutable for the duration of a simulation. Settings are copied into the submitted order. */
public final class ToolPolicy {
    public boolean manufacture = true;
    // minimum / toolLevels 保留旧工单的下限语义。新页面指定精确等级，空值表示自动。
    public int minimum = -1;
    public Integer exactLevel;
    public Map<String,Integer> exactLevels = new LinkedHashMap<>();
    public Map<String,Set<Integer>> simulatedGrades = new LinkedHashMap<>();
    public String material = "";
    public boolean locked;
    public Map<String,String> pins = new LinkedHashMap<>();
    public Map<String,String> preferred = new LinkedHashMap<>();
    public Map<String,String> toolMaterials = new LinkedHashMap<>();
    public Map<String,Integer> toolLevels = new LinkedHashMap<>();
    public Set<String> fixedTools = new LinkedHashSet<>();

    public static ToolPolicy from(JsonObject args, ProductionQueue.QueueEntry entry) {
        ToolPolicy p = args != null && args.has("policy") && args.get("policy").isJsonObject()
                ? new Gson().fromJson(args.get("policy"), ToolPolicy.class) : new ToolPolicy();
        if (p.minimum < -1 || p.minimum > 127 || p.material == null || p.pins == null || p.preferred == null
                || p.toolMaterials == null
                || p.toolLevels == null || p.fixedTools == null || p.exactLevels == null || p.simulatedGrades == null)
            throw new IllegalArgumentException("工具策略不完整");
        if (p.exactLevel != null && invalidGrade(p.exactLevel)
                || p.exactLevels.values().stream().anyMatch(ToolPolicy::invalidGrade)
                || p.simulatedGrades.values().stream().anyMatch(s -> s == null || s.isEmpty()
                    || s.stream().anyMatch(ToolPolicy::invalidGrade))
                || p.toolLevels.values().stream().anyMatch(v -> v == null || v < -1 || v > 127)
                || p.toolMaterials.containsValue(null) || (p.locked && p.material.isBlank()))
            throw new IllegalArgumentException("工具等级或材质无效");
        if (entry != null) {
            ProductionQueue q = ProductionQueue.get();
            for (var e : q.getEffectivePinnedRecipes(entry).entrySet()) {
                if (e.getKey().indexOf('@') < 0) continue;
                ItemKey k = ItemKey.fromCanonicalKey(e.getKey());
                if (k == null) continue;
                if (entry.hasRoutePin(k) || (k.equals(entry.target) && entry.getPinnedRecipeOverride() != null))
                    p.pins.put(e.getKey(), e.getValue());
                else p.preferred.putIfAbsent(e.getKey(),e.getValue());
            }
        }
        return p;
    }

    private static boolean invalidGrade(Integer grade) { return grade == null || grade < 0 || grade > 127; }

    public Integer exact(ItemKey key) {
        return exactLevels == null ? exactLevel : exactLevels.getOrDefault(key.canonicalKey(), exactLevel);
    }

    private boolean specific(String key) {
        return exactLevels != null && exactLevels.containsKey(key) || fixedTools.contains(key)
                || simulatedGrades != null && simulatedGrades.containsKey(key);
    }

    // 指定了某一种工具时，同槽的电动替代品不能绕过指定等级或材质。
    public boolean allowsAlternative(IngredientSpec spec, ItemKey key) {
        if (specific(key.canonicalKey())) return true;
        for (ItemKey alt : spec.alternatives) {
            if (alt == null) continue;
            if (specific(alt.canonicalKey())) return false;
            if ((exactLevel != null || locked) && ToolFacts.requiresObservation(alt)
                    && !ToolFacts.requiresObservation(key)) return false;
        }
        return true;
    }

    /** 只锁定实际分配过的等级。多个旧工具可以分担同一槽的耐久。 */
    public void bindSimulation(ToolPolicy simulated, RecipeTreeNode tree) {
        if (simulated == null || manufacture != simulated.manufacture || minimum != simulated.minimum
                || !Objects.equals(exactLevel, simulated.exactLevel) || !exactLevels.equals(simulated.exactLevels)
                || locked != simulated.locked || !material.equals(simulated.material)
                || !toolLevels.equals(simulated.toolLevels) || !toolMaterials.equals(simulated.toolMaterials)
                || !fixedTools.equals(simulated.fixedTools))
            throw new IllegalArgumentException("工具策略已变化，请重新仿真");
        simulatedGrades.clear();
        collectGrades(tree, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private void collectGrades(RecipeTreeNode node, Set<RecipeTreeNode> seen) {
        if (node == null || !seen.add(node)) return;
        if (node.tool != null && node.tool.shortage == 0) {
            for (ToolLedger.Use piece : node.tool.pieces) {
                if (piece.grade >= 0) simulatedGrades.computeIfAbsent(piece.key, k -> new LinkedHashSet<>()).add(piece.grade);
            }
        }
        for (RecipeTreeNode child : node.children) collectGrades(child, seen);
        collectGrades(node.machineTree, seen);
    }

    public String wanted(ItemKey k) {
        String m = toolMaterials.getOrDefault(k.canonicalKey(), material);
        return "燧石".equals(m) ? "Flint" : m;
    }
    public int level(ItemKey k) { return Math.max(minimum,toolLevels.getOrDefault(k.canonicalKey(),-1)); }
    public boolean accepts(ItemKey k, ToolFacts f) {
        if (f == null) return !ToolFacts.requiresObservation(k);
        Integer required = exact(k);
        if (required != null && f.grade != required || f.grade < level(k)) return false;
        Set<Integer> selected = simulatedGrades == null ? null : simulatedGrades.get(k.canonicalKey());
        if (selected != null && !selected.contains(f.grade)) return false;
        String m = wanted(k);
        boolean exact = toolMaterials.containsKey(k.canonicalKey()) ? fixedTools.contains(k.canonicalKey()) : locked;
        return !exact || m.isEmpty() || m.equalsIgnoreCase(f.material);
    }
    int preference(ItemKey k, ToolFacts t) {
        return t != null && !wanted(k).isEmpty() && wanted(k).equalsIgnoreCase(t.material) ? 0 : 1;
    }
}
