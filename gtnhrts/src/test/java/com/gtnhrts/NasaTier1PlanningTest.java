package com.gtnhrts;

import com.gtnhrts.production.recipe.IRecipeSource;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.NasaTier1Layout;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 验证 GalaxySpace 一级火箭 NASA 工作台的 21 格物理槽位布局映射、非法通配符拦截与生产规划器真实站点约束。 */
class NasaTier1PlanningTest {
    private static final ItemKey ROCKET = ItemKey.of("GalacticraftCore:item.spaceship", 0);
    private static final ItemKey PLATE = ItemKey.of("GalacticraftCore:item.heavyPlating", 0);
    private static final ItemKey FIN = ItemKey.of("GalacticraftCore:item.rocketFins", 0);
    private static final ItemKey CPU = ItemKey.of("fixture:computer", 1);

    private static Map<Integer, ItemKey> baseSlots() {
        Map<Integer, ItemKey> slots = new HashMap<>();
        slots.put(1, ItemKey.of("fixture:lander"));
        slots.put(2, CPU);
        slots.put(3, ItemKey.of("fixture:fuel"));
        slots.put(4, ItemKey.of("fixture:fuel"));
        slots.put(7, ItemKey.of("fixture:nose"));
        for (int i = 8; i <= 15; i++) slots.put(i, PLATE);
        slots.put(16, ItemKey.of("fixture:engine"));
        for (int i = 17; i <= 20; i++) slots.put(i, FIN);
        slots.put(21, null);
        return slots;
    }

    /** 验证 1..21 号物理矩阵槽位保留空洞位置与重复部件计数（8 块重型镀层 + 4 片尾翼共 18 件），且绝不降级为普通工作台。 */
    @Test
    void mapsPhysicalMatrixSlotsWithoutPackingHolesOrDroppingRepeatedComponents() {
        RecipeStep step = NasaTier1Layout.toStep(ROCKET, 1, baseSlots());
        assertNotNull(step);
        assertEquals(RecipeStep.Kind.NASA_T1_WORKBENCH, step.kind);
        assertFalse(step.isCraftingRecipe(), "不能把 NASA 工作台降级为背包或普通工作台");
        assertEquals(21, step.craftingGrid.size());
        assertNull(step.craftingGrid.get(4));
        assertNull(step.craftingGrid.get(5));
        assertNull(step.craftingGrid.get(20));
        assertEquals(CPU, step.craftingGrid.get(1).alternatives.get(0));
        assertFalse(step.craftingGrid.get(1).accepts(ItemKey.of("fixture:computer", 0)));
        assertEquals(7, step.inputs.size());
        assertEquals(18, step.inputs.stream().mapToInt(s -> s.count).sum());
        for (int i = 8; i <= 15; i++) {
            assertEquals(PLATE, step.craftingGrid.get(i - 1).alternatives.get(0));
            assertEquals(1, step.craftingGrid.get(i - 1).count);
        }
        for (int i = 17; i <= 20; i++) assertEquals(FIN, step.craftingGrid.get(i - 1).alternatives.get(0));
    }

    /** 验证越界槽位、通配符损伤值及空配方均被严格拒绝，且相同槽位映射在不同遍历顺序下生成稳定一致的 recipeId。 */
    @Test
    void rejectsUnknownSlotsWildcardKeysAndEmptyStubsInsteadOfFreeCrafts() {
        assertNull(NasaTier1Layout.toStep(ROCKET, 1, Collections.emptyMap()));
        assertNull(NasaTier1Layout.toStep(ROCKET, 1, Collections.singletonMap(0, PLATE)));
        assertNull(NasaTier1Layout.toStep(ROCKET, 1, Collections.singletonMap(22, FIN)));
        assertNull(NasaTier1Layout.toStep(ROCKET, 1, Collections.singletonMap(1, ItemKey.of("fixture:plate", ItemKey.WILDCARD_META))));
        Map<Integer, ItemKey> base = baseSlots();
        String baseId = NasaTier1Layout.toStep(ROCKET, 1, base).recipeId;
        Map<Integer, ItemKey> reverse = new LinkedHashMap<>();
        for (int i = 21; i >= 1; i--) if (base.containsKey(i)) reverse.put(i, base.get(i));
        assertEquals(baseId, NasaTier1Layout.toStep(ROCKET, 1, reverse).recipeId);
        reverse.put(21, ItemKey.of("fixture:chest"));
        assertNotEquals(baseId, NasaTier1Layout.toStep(ROCKET, 1, reverse).recipeId);
    }

    /** 验证规划器必须匹配已扫描的真实 NASA 工作台站点、足量 8 块重型镀层及精确子类型控制电脑才允许生成合成计划。 */
    @Test
    void plannerRequiresRealStationAllEightPlatesAndMatchingComputerSubtype() {
        RecipeStep step = NasaTier1Layout.toStep(ROCKET, 1, baseSlots());
        Map<ItemKey, Integer> stock = new HashMap<>();
        for (IngredientSpec input : step.inputs) stock.put(input.alternatives.get(0), input.count);
        IRecipeSource src = key -> ROCKET.equals(key) ? Collections.singletonList(step) : Collections.emptyList();
        WorldStation bench = new WorldStation(new BlockPos3(377, 4, -279), StationType.NASA_T1_WORKBENCH,
                NasaTier1Layout.MACHINE_ID, "NASA", 0, -1, -1);
        List<WorldStation> stations = Collections.singletonList(bench);
        ProductionPlan pass = ProductionPlanner.plan(ROCKET, 1, stock, stations, src);
        assertTrue(pass.success, pass.summary);
        assertEquals(1, pass.stages.size());
        assertSame(bench, pass.stages.get(0).station);
        assertEquals(8, pass.stages.get(0).consumedInputs.get(PLATE).intValue());
        assertFalse(ProductionPlanner.plan(ROCKET, 1, stock, Collections.emptyList(), src).success);
        stock.put(PLATE, 7);
        assertFalse(ProductionPlanner.plan(ROCKET, 1, stock, stations, src).success);
        stock.put(PLATE, 8);
        stock.remove(CPU);
        stock.put(ItemKey.of("fixture:computer", 0), 1);
        assertFalse(ProductionPlanner.plan(ROCKET, 1, stock, stations, src).success);
    }
}
