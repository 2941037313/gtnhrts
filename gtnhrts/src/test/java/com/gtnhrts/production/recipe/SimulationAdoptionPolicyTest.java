package com.gtnhrts.production.recipe;

import com.gtnhrts.production.recipe.ProductionQueue.QueueEntry;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 用户决定「手选优先」：仿真成功但订单有手动树 / 手选配方 / 生效 pin（含收藏、样板）时
 * 不回填配方树，只提示先清除手选。本测试锁定冲突判定的语义。
 */
class SimulationAdoptionPolicyTest {

    private static RecipeTreeNode node(ItemKey item, int count, RecipeTreeNode... children) {
        return new RecipeTreeNode(item, count, 0, count, null, null, 1, false, false, "",
                Arrays.asList(children));
    }

    private static ProductionPlan plan(ItemKey target, RecipeTreeNode root) {
        return ProductionPlan.ok(target, Math.max(1, root.requiredCount), List.of(), Map.of(), Map.of(), root);
    }

    @Test
    void orderWithoutManualChoicesCanBeFilled() {
        ItemKey target = ItemKey.of("test:policy_root", 0, "Root");
        ItemKey child = ItemKey.of("test:policy_child", 0, "Child");
        ProductionPlan plan = plan(target, node(target, 8, node(child, 4)));

        assertTrue(SimulationAdoptionPolicy.conflicts(new QueueEntry(target, null, 8), Map.of(), plan).isEmpty());
        assertTrue(SimulationAdoptionPolicy.conflicts(new QueueEntry(target, null, 8), null, plan).isEmpty());
        assertEquals(List.of("Child"), SimulationAdoptionPolicy.conflicts(null,
                        Map.of(child.canonicalKey(), "r:child"), plan),
                "a null entry skips only the manual-tree check; pins/plan are still judged");
    }

    @Test
    void pinOnAnItemInsideThePlannedTreeBlocksAdoption() {
        ItemKey target = ItemKey.of("test:policy_root", 0, "Root");
        ItemKey child = ItemKey.of("test:policy_child", 0, "Child");
        ItemKey grandchild = ItemKey.of("test:policy_grandchild", 0, "Grandchild");
        ItemKey unrelated = ItemKey.of("test:policy_unrelated", 0, "Unrelated");
        ProductionPlan plan = plan(target, node(target, 8, node(child, 4, node(grandchild, 2))));
        QueueEntry entry = new QueueEntry(target, null, 8);

        assertEquals(List.of("Child"), SimulationAdoptionPolicy.conflicts(entry,
                Map.of(child.canonicalKey(), "r:child"), plan));
        assertEquals(List.of("Grandchild"), SimulationAdoptionPolicy.conflicts(entry,
                Map.of(grandchild.canonicalKey(), "r:grandchild"), plan),
                "pins must be checked on the whole tree, not only the target");
        assertEquals(List.of("Root"), SimulationAdoptionPolicy.conflicts(entry,
                Map.of(target.canonicalKey(), "r:root"), plan),
                "a target-level override pin is a hand-pick too");
        assertTrue(SimulationAdoptionPolicy.conflicts(entry,
                        Map.of(unrelated.canonicalKey(), "r:unrelated"), plan).isEmpty(),
                "pins unrelated to this plan must not block the simulation");
    }

    @Test
    void manualTreeBlocksAdoptionEvenWithoutAnyPins() {
        ItemKey target = ItemKey.of("test:policy_manual", 0, "Manual Target");
        ProductionPlan plan = plan(target, node(target, 2));
        QueueEntry entry = new QueueEntry(target, null, 2);
        entry.setManualTree(true);

        List<String> conflicts = SimulationAdoptionPolicy.conflicts(entry, Map.of(), plan);
        assertEquals(1, conflicts.size());
        assertTrue(conflicts.get(0).contains("手动") || conflicts.get(0).toLowerCase().contains("manual"),
                "manual tree should be reported: " + conflicts);
    }

    @Test
    void conflictsAreDeduplicatedAndKeepTreeOrder() {
        ItemKey target = ItemKey.of("test:policy_dedupe", 0, "Dedupe Root");
        ItemKey child = ItemKey.of("test:policy_dedupe_child", 0, "Dedupe Child");
        RecipeTreeNode duplicated = node(child, 2);
        ProductionPlan plan = plan(target, node(target, 8,
                node(child, 2), node(child, 2), node(child, 2, duplicated)));
        Map<String, String> pins = new LinkedHashMap<>();
        pins.put(child.canonicalKey(), "r:child");

        assertEquals(List.of("Dedupe Child"), SimulationAdoptionPolicy.conflicts(
                new QueueEntry(target, null, 8), pins, plan));
    }

    @Test
    void wildcardMetaPinAlsoCountsAsAHandPick() {
        ItemKey target = ItemKey.of("test:policy_meta", 0, "Meta Root");
        ItemKey child = new ItemKey("test:policy_meta_child", 3, "Meta Child 3", java.util.Set.of());
        ProductionPlan plan = plan(target, node(target, 4, node(child, 1)));
        String wildcardKey = ItemKey.of("test:policy_meta_child", ItemKey.WILDCARD_META).canonicalKey();

        assertEquals(List.of("Meta Child 3"), SimulationAdoptionPolicy.conflicts(
                new QueueEntry(target, null, 4), Map.of(wildcardKey, "r:child"), plan),
                "a @32767 pin applies to every meta of that registry id (same as ProductionQueue.lookupPinnedValue)");
    }
}
