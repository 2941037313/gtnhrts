package com.gtnhrts.production.recipe;

import com.gtnhrts.navigation.world.ToolSet1710;
import com.gtnhrts.production.recipe.InGameRecipeSource.CraftingSelfLoopPolicy;
import com.gtnhrts.production.recipe.InGameRecipeSource.GraphBuilder;
import com.gtnhrts.production.recipe.ItemKeyAdapter.ItemMetaKey;
import com.gtnhrts.world.GtMachineInspector;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.CraftingManager;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.item.crafting.ShapedRecipes;
import net.minecraft.item.crafting.ShapelessRecipes;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraftforge.fluids.IFluidContainerItem;
import net.minecraftforge.oredict.OreDictionary;
import net.minecraftforge.oredict.ShapedOreRecipe;
import net.minecraftforge.oredict.ShapelessOreRecipe;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

final class CraftingRecipeReader {
    private CraftingRecipeReader() {}

    private static final int MAX_CRAFT_RECIPES_PER_ITEM = 600;
    private static final Set<String> PRIMARY_TOOL_MATERIALS = new HashSet<>(Arrays.asList(
            "Iron", "Bronze", "Steel", "WroughtIron", "Flint", "Wood", "Rubber"
    ));

    private static final Set<String> PREFERRED_TOOL_MATERIALS = new HashSet<>(Arrays.asList(
            "Iron", "Steel", "Bronze", "WroughtIron", "Copper", "Aluminium",
            "Wood", "Rubber", "Flint", "Gold", "Silver", "Invar", "Tin", "Lead", "Brass",
            "DamascusSteel", "StainlessSteel", "Titanium", "TungstenSteel", "TungstenCarbide",
            "VanadiumSteel", "CobaltBrass", "BlackSteel", "RedSteel", "BlueSteel", "DarkSteel",
            "Thaumium", "Void", "Chrome", "Nickel", "Electrum", "RoseGold", "SterlingSilver",
            "HSSE", "HSSG", "HSSS", "VibrantAlloy", "EnergeticAlloy", "Manyullyn", "Alumite",
            "Osmium", "Iridium", "Osmiridium", "Naquadah", "NaquadahAlloy", "Neutronium",
            "Duranium", "Tritanium", "Cobalt", "Tungsten", "Ultimet", "MeteoriticIron",
            "MeteoriticSteel", "Knightmetal", "FierySteel", "ShadowIron", "ShadowSteel"
    ));

    private static volatile boolean shapedOreReflectInit;
    private static Method shapedOreWidthMethod;
    private static Method shapedOreHeightMethod;
    private static volatile boolean ic2AdvReflectInit;
    private static Method ic2AdvExpandMethod;
    private static volatile boolean mtMcReflectInit;
    private static Method mtMcGetItemStackMethod;
    private static Method mtIngGetItemsMethod;
    private static final ConcurrentHashMap<Class<?>, Method[]> MT_RECIPE_METHODS_CACHE = new ConcurrentHashMap<>(4);
    private static volatile boolean ae2RecipeReflectInit;
    private static Method ae2ShapedIsEnabled;
    private static Method ae2ShapedGetWidth;
    private static Method ae2ShapedGetHeight;
    private static Method ae2ShapedGetIngredients;
    private static Method ae2ShapelessIsEnabled;
    private static Method ae2ShapelessGetInput;
    private static Method ae2IngIsAir;
    private static Method ae2IngGetItemStackSet;
    private static final ConcurrentHashMap<String, Object> REFLECT_FIELD_CACHE = new ConcurrentHashMap<>(32);
    private static final Object MISSING_REFLECT_FIELD = new Object();

    static int index(Map<ItemMetaKey, List<IRecipe>> craftByExact,
                     Map<Item, List<IRecipe>> craftByItem) {
        int total = 0;
        @SuppressWarnings("unchecked")
        List<IRecipe> recipes = CraftingManager.getInstance().getRecipeList();
        if (recipes == null) return 0;
        Map<ItemMetaKey, Integer> primaryEndIdx = new HashMap<>();
        Map<ItemMetaKey, Integer> preferredEndIdx = new HashMap<>();
        var seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<IRecipe, Boolean>());
        for (IRecipe recipe : recipes) {
            if (recipe == null || !seen.add(recipe)) continue;
            ItemStack out;
            try {
                out = recipe.getRecipeOutput();
            } catch (RuntimeException | LinkageError unsupported) {
                com.gtnhrts.GtnhRtsMod.LOG.warn("[RecipeIndex] Cannot read output of {}", recipe.getClass().getName(), unsupported);
                continue;
            }
            if (out == null || out.getItem() == null || out.stackSize <= 0) continue;
            Item item = out.getItem();
            ItemMetaKey key = new ItemMetaKey(item, out.getItemDamage());
            List<IRecipe> bucket = craftByExact.computeIfAbsent(key, k -> new ArrayList<>(2));
            // GT 工具共享物品 ID 和损伤值，材质只写在 NBT 中。常用材质先入队，避免被候选数量上限截断。
            String material = InGameRecipeSource.isGtMetaTool(item) ? toolMaterial(out) : null;
            if (PRIMARY_TOOL_MATERIALS.contains(material)) {
                int insertAt = primaryEndIdx.getOrDefault(key, 0);
                bucket.add(insertAt, recipe);
                primaryEndIdx.put(key, insertAt + 1);
                preferredEndIdx.put(key, Math.max(insertAt + 1, preferredEndIdx.getOrDefault(key, 0) + 1));
            } else if (PREFERRED_TOOL_MATERIALS.contains(material)) {
                int insertAt = preferredEndIdx.getOrDefault(key, primaryEndIdx.getOrDefault(key, 0));
                bucket.add(insertAt, recipe);
                preferredEndIdx.put(key, insertAt + 1);
            } else {
                bucket.add(recipe);
            }
            List<IRecipe> byItem = craftByItem.computeIfAbsent(item, k -> new ArrayList<>(4));
            if (byItem.size() < MAX_CRAFT_RECIPES_PER_ITEM) {
                byItem.add(recipe);
            } else InGameRecipeSource.reportLimit("crafting wildcard", MAX_CRAFT_RECIPES_PER_ITEM, item);
            total++;
        }
        return total;
    }

    static void collect(List<IRecipe> list, List<RecipeStep> out) {
        if (list == null || list.isEmpty()) return;
        // 无优选材质时保留所有可用工具，避免把唯一配方过滤掉。
        boolean hasAnyPreferredGtTool = false;
        for (IRecipe r : list) {
            if (r == null) continue;
            ItemStack o = r.getRecipeOutput();
            if (o != null && InGameRecipeSource.isGtMetaTool(o.getItem()) && isPreferredToolMaterial(o)) {
                hasAnyPreferredGtTool = true;
                break;
            }
        }
        int added = 0;
        for (IRecipe recipe : list) {
            if (added >= MAX_CRAFT_RECIPES_PER_ITEM) {
                InGameRecipeSource.reportLimit("crafting outputs", MAX_CRAFT_RECIPES_PER_ITEM, list.size());
                break;
            }
            if (recipe == null) continue;
            ItemStack output = recipe.getRecipeOutput();
            if (output == null || output.stackSize <= 0) continue;
            ItemKey outKey = ItemKeyAdapter.fromStack(output);
            if (outKey == null) continue;
            var role = GtCraftTools.role(outKey);
            boolean handTool = role != null && role.ordinary(outKey);
            if (!handTool && hasAnyPreferredGtTool && InGameRecipeSource.isGtMetaTool(output.getItem())
                    && !isPreferredToolMaterial(output)) continue;

            RecipeStep parsed = parse(recipe, outKey, output.stackSize, added);
            if (parsed != null) {
                if (handTool) parsed.withToolMaterial(toolMaterial(output), output);
                out.add(parsed);
                added++;
            }
        }
    }

    static String toolMaterial(ItemStack tool) {
        if (tool == null || !tool.hasTagCompound()) return null;
        NBTTagCompound tag = tool.getTagCompound();
        if (!tag.hasKey("GT.ToolStats")) return null;
        return tag.getCompoundTag("GT.ToolStats").getString("PrimaryMaterial");
    }

    static boolean isPreferredToolMaterial(ItemStack tool) {
        if (tool == null) return false;
        String material = toolMaterial(tool);
        // 动态配方可能在合成完成时才写入材质。
        return material == null || material.isEmpty() || PREFERRED_TOOL_MATERIALS.contains(material);
    }

    private static RecipeStep parse(IRecipe recipe, ItemKey outKey, int outCount, int idx) {
        List<IngredientSpec> grid = new ArrayList<>(Collections.nCopies(9, null));
        boolean shaped = false;
        int width = 3;
        int height = 3;

        if (recipe instanceof ShapedRecipes) {
            ShapedRecipes sr = (ShapedRecipes) recipe;
            shaped = true;
            width = sr.recipeWidth;
            height = sr.recipeHeight;
            if (width > 3 || height > 3 || sr.recipeItems == null) return null;
            for (int r = 0; r < height && r < 3; r++) {
                for (int c = 0; c < width && c < 3; c++) {
                    int pos = r * width + c;
                    ItemStack st = pos < sr.recipeItems.length ? sr.recipeItems[pos] : null;
                    if (st != null) {
                        IngredientSpec spec = toCraftingIngredient(st);
                        if (spec == null) return null;
                        grid.set(r * 3 + c, spec);
                    }
                }
            }
        } else if (recipe instanceof ShapelessRecipes) {
            ShapelessRecipes sl = (ShapelessRecipes) recipe;
            if (sl.recipeItems == null || sl.recipeItems.size() > 9) return null;
            shaped = false;
            int slot = 0;
            for (Object obj : sl.recipeItems) {
                if (slot >= 9) break;
                if (obj != null) {
                    if (!(obj instanceof ItemStack)) return null;
                    IngredientSpec spec = toCraftingIngredient((ItemStack) obj);
                    if (spec == null) return null;
                    grid.set(slot++, spec);
                }
            }
            width = slot <= 4 ? 2 : 3;
            height = slot <= 4 ? 2 : 3;
        } else if (recipe instanceof ShapedOreRecipe) {
            ShapedOreRecipe sor = (ShapedOreRecipe) recipe;
            shaped = true;
            width = readShapedOreWidth(sor);
            height = readShapedOreHeight(sor);
            Object[] items = sor.getInput();
            if (items == null) return null;
            for (int r = 0; r < height && r < 3; r++) {
                for (int c = 0; c < width && c < 3; c++) {
                    int pos = r * width + c;
                    if (pos < items.length && items[pos] != null) {
                        IngredientSpec spec = toOreCraftingIngredient(items[pos]);
                        if (spec == null) return null;
                        grid.set(r * 3 + c, spec);
                    }
                }
            }
        } else if (recipe instanceof ShapelessOreRecipe) {
            ShapelessOreRecipe slor = (ShapelessOreRecipe) recipe;
            shaped = false;
            int slot = 0;
            for (Object obj : slor.getInput()) {
                if (slot >= 9) break;
                if (obj != null) {
                    IngredientSpec spec = toOreCraftingIngredient(obj);
                    if (spec == null) return null;
                    grid.set(slot++, spec);
                }
            }
            width = slot <= 4 ? 2 : 3;
            height = slot <= 4 ? 2 : 3;
        } else {
            // 针对 IC2 AdvRecipe 与 AdvShapelessRecipe 的可选反射支持（例如：通用流体单元）
            String clsName = recipe.getClass().getName();
            if ("ic2.core.AdvRecipe".equals(clsName)) {
                shaped = true;
                width = readIntField(recipe, "inputWidth", 3);
                height = readIntField(recipe, "inputHeight", 3);
                Object[] items = readObjectArrayField(recipe, "input");
                if (items == null) return null;
                for (int r = 0; r < height && r < 3; r++) {
                    for (int c = 0; c < width && c < 3; c++) {
                        int pos = r * width + c;
                        if (pos < items.length && items[pos] != null) {
                            IngredientSpec spec = expandIc2Input(recipe.getClass(), items[pos]);
                            if (spec == null) return null;
                            grid.set(r * 3 + c, spec);
                        }
                    }
                }
            } else if ("ic2.core.AdvShapelessRecipe".equals(clsName)) {
                shaped = false;
                Object[] items = readObjectArrayField(recipe, "input");
                if (items == null) return null;
                int slot = 0;
                for (Object obj : items) {
                    if (slot >= 9) break;
                    if (obj != null) {
                        IngredientSpec spec = expandIc2Input(recipe.getClass(), obj);
                        if (spec == null) return null;
                        grid.set(slot++, spec);
                    }
                }
                width = slot <= 4 ? 2 : 3;
                height = slot <= 4 ? 2 : 3;
            } else if ("minetweaker.mc1710.recipes.ShapedRecipeAdvanced".equals(clsName)) {
                // CraftTweaker/MineTweaker 高级有序合成配方（在 GTNH 2.9.0 中大量使用）
                Object mtRec = readObjectField(recipe, "recipe");
                if (mtRec == null) return null;
                shaped = true;
                try {
                    Method[] mtMethods = getMineTweakerRecipeMethods(mtRec.getClass(), true);
                    if (mtMethods == null) return null;
                    width = ((Number) mtMethods[0].invoke(mtRec)).intValue();
                    height = ((Number) mtMethods[1].invoke(mtRec)).intValue();
                    Object[] ings = (Object[]) mtMethods[2].invoke(mtRec);
                    byte[] xs = (byte[]) mtMethods[3].invoke(mtRec);
                    byte[] ys = (byte[]) mtMethods[4].invoke(mtRec);
                    if (ings == null || xs == null || ys == null) return null;
                    for (int i = 0; i < ings.length && i < xs.length && i < ys.length; i++) {
                        if (ings[i] == null) continue;
                        int c = xs[i], r = ys[i];
                        if (r >= 0 && r < 3 && c >= 0 && c < 3) {
                            IngredientSpec spec = expandMineTweakerInput(ings[i]);
                            if (spec == null) return null;
                            grid.set(r * 3 + c, spec);
                        }
                    }
                } catch (Throwable ignored) {
                    return null;
                }
            } else if ("minetweaker.mc1710.recipes.ShapelessRecipeAdvanced".equals(clsName)) {
                Object mtRec = readObjectField(recipe, "recipe");
                if (mtRec == null) return null;
                shaped = false;
                try {
                    Method[] mtMethods = getMineTweakerRecipeMethods(mtRec.getClass(), false);
                    if (mtMethods == null) return null;
                    Object[] ings = (Object[]) mtMethods[0].invoke(mtRec);
                    if (ings == null) return null;
                    int slot = 0;
                    for (Object ing : ings) {
                        if (slot >= 9) break;
                        if (ing != null) {
                            IngredientSpec spec = expandMineTweakerInput(ing);
                            if (spec == null) return null;
                            grid.set(slot++, spec);
                        }
                    }
                    width = slot <= 4 ? 2 : 3;
                    height = slot <= 4 ? 2 : 3;
                } catch (Throwable ignored) {
                    return null;
                }
            } else if ("appeng.recipes.game.ShapedRecipe".equals(clsName)) {
                // AE2 ShapedRecipe 有序合成配方（ME 驱动器、终端、控制器、接口、线缆）
                try {
                    ensureAe2RecipeReflectInit(recipe.getClass().getClassLoader());
                    if (ae2ShapedIsEnabled == null || Boolean.FALSE.equals(ae2ShapedIsEnabled.invoke(recipe))) return null;
                    shaped = true;
                    width = ((Number) ae2ShapedGetWidth.invoke(recipe)).intValue();
                    height = ((Number) ae2ShapedGetHeight.invoke(recipe)).intValue();
                    Object[] ings = (Object[]) ae2ShapedGetIngredients.invoke(recipe);
                    if (ings == null) return null;
                    for (int r = 0; r < height && r < 3; r++) {
                        for (int c = 0; c < width && c < 3; c++) {
                            int pos = r * width + c;
                            if (pos < ings.length && ings[pos] != null) {
                                IngredientSpec spec = expandAe2Input(ings[pos]);
                                if (spec == null) return null;
                                grid.set(r * 3 + c, spec);
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    return null;
                }
            } else if ("appeng.recipes.game.ShapelessRecipe".equals(clsName)) {
                try {
                    ensureAe2RecipeReflectInit(recipe.getClass().getClassLoader());
                    if (ae2ShapelessIsEnabled == null || Boolean.FALSE.equals(ae2ShapelessIsEnabled.invoke(recipe))) return null;
                    shaped = false;
                    List<?> ings = (List<?>) ae2ShapelessGetInput.invoke(recipe);
                    if (ings == null) return null;
                    int slot = 0;
                    for (Object ing : ings) {
                        if (slot >= 9) break;
                        if (ing != null) {
                            IngredientSpec spec = expandAe2Input(ing);
                            if (spec == null) return null;
                            grid.set(slot++, spec);
                        }
                    }
                    width = slot <= 4 ? 2 : 3;
                    height = slot <= 4 ? 2 : 3;
                } catch (Throwable ignored) {
                    return null;
                }
            } else {
                CustomGrid custom = readCustomGrid(recipe);
                if (custom == null) return null;
                width = custom.width;
                height = custom.height;
                shaped = custom.shaped;
                for (int i = 0; i < custom.slots.size(); i++) {
                    Object slot = custom.slots.get(i);
                    if (slot == null) continue;
                    IngredientSpec spec = toOreCraftingIngredient(slot);
                    if (spec == null) return null;
                    if (custom.orbs.contains(i)) spec = IngredientSpec.tool(spec.alternatives, spec.label);
                    grid.set(shaped ? i / width * 3 + i % width : i, spec);
                }
            }
        }

        // 有序配方的匹配只允许非负偏移。保留顶部空行和左侧空列，避免改变粘土桶等配方的槽位。
        int nonEmptyCount = 0;
        for (int i = 0; i < 9; i++) {
            if (grid.get(i) != null) {
                nonEmptyCount++;
            }
        }
        if (nonEmptyCount == 0) return null;
        if (shaped && nonEmptyCount == 2 && outCount == 1) selectBlankCircuit(grid, outKey);
        // 无序配方统一规范化排布至左上角 2x2 子网格或紧凑连续槽位，防止稀疏槽位在 2x2 背包合成时越界丢料
        if (!shaped) {
            grid = RecipeStep.GridLayoutPolicy.normalize3x3ShapelessGrid(grid);
        }

        List<IngredientSpec> aggregated = aggregateGridIngredients(grid);
        if (aggregated.isEmpty()) return null;

        // 单格等量转换可以跳过。多原料配方只从候选中移除产物自身，保留其他有效的矿辞选项。
        if (CraftingSelfLoopPolicy.isPureSingleIngredientReskin(aggregated, outKey, outCount)) {
            return null;
        }
        grid = CraftingSelfLoopPolicy.pruneSelfOutputFromGrid(grid, outKey);
        if (grid == null) {
            return null;
        }
        aggregated = aggregateGridIngredients(grid);
        if (aggregated.isEmpty()) return null;

        // 有序配方要求包围盒 <= 2x2 且配料全部位于左上角 0..1 行列（且声明宽高 <= 2x2，或为 ShapedUniversalRecipe）；
        // 无序配方仅要求非空配料总数 <= 4，并由 normalize3x3ShapelessGrid / GridLayoutPolicy 紧凑排入 2x2 槽位。
        boolean isUniversal = "com.dreammaster.recipes.ShapedUniversalRecipe".equals(recipe.getClass().getName());
        boolean fits2x2 = RecipeStep.GridLayoutPolicy.canLiveRecipeFit2x2(
                grid, shaped, width, height, isUniversal);
        RecipeStep.Kind kind = fits2x2 ? RecipeStep.Kind.CRAFTING_2X2 : RecipeStep.Kind.CRAFTING_3X3;

        // 在 extraOutputs 中记录合成返还容器（如 clayBucketWater -> clayBucketFired、water_bucket -> bucket），
        // 使 ProductionPlanner 能够在多波次合成中循环回收并重新接水复用桶容器。
        Map<ItemKey, Integer> returnedContainers = new LinkedHashMap<>();
        for (IngredientSpec sp : aggregated) {
            if (sp.nonConsumed || sp.isProgrammedCircuit || sp.alternatives.isEmpty()) continue;
            ItemKey chosenContainer = null;
            int chosenScale = 1;
            for (ItemKey alt : sp.alternatives) {
                ItemStack repStack = ItemKeyAdapter.toStack(alt);
                if (repStack == null || repStack.getItem() == null || !repStack.getItem().hasContainerItem(repStack)) {
                    continue;
                }
                try {
                    ItemStack cont = repStack.getItem().getContainerItem(repStack);
                    if (cont != null && cont.getItem() != null && cont.stackSize > 0) {
                        ItemKey contKey = ItemKeyAdapter.fromStack(cont);
                        if (contKey != null && !contKey.matches(alt)) {
                            if (chosenContainer == null || "minecraft:bucket".equals(contKey.registryId)) {
                                chosenContainer = contKey;
                                chosenScale = cont.stackSize;
                                if ("minecraft:bucket".equals(contKey.registryId)) {
                                    break;
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
            if (chosenContainer != null) {
                returnedContainers.merge(chosenContainer, chosenScale * Math.max(1, sp.count), Integer::sum);
            }
        }
        List<RecipeStep.ItemAmount> extraOutputs = Collections.emptyList();
        if (!returnedContainers.isEmpty()) {
            extraOutputs = new ArrayList<>(returnedContainers.size());
            for (Map.Entry<ItemKey, Integer> ce : returnedContainers.entrySet()) {
                extraOutputs.add(new RecipeStep.ItemAmount(ce.getKey(), ce.getValue()));
            }
        }

        int toolScore = computeToolQualityScore(recipe.getRecipeOutput());

        return new RecipeStep(
                "craft:" + idx + ":" + outKey.canonicalKey(),
                kind,
                "vanilla:crafting_table",
                0,
                -1,
                0,
                false,
                false,
                10000,
                -1,
                0,
                1,
                aggregated,
                grid,
                shaped,
                outKey,
                outCount,
                extraOutputs,
                toolScore
        );
    }

    private static IngredientSpec expandIc2Input(Class<?> recipeClass, Object rawInput) {
        try {
            Method expand = getIc2AdvExpandMethod(recipeClass.getClassLoader());
            if (expand != null) {
                Object res = expand.invoke(null, rawInput);
                if (res instanceof List) {
                    return toOreCraftingIngredient(res);
                }
            }
        } catch (Throwable ignored) {}
        return toOreCraftingIngredient(rawInput);
    }

    private static void ensureMineTweakerReflectInit(ClassLoader loader) {
        if (mtMcReflectInit) return;
        synchronized (InGameRecipeSource.class) {
            if (mtMcReflectInit) return;
            try {
                Class<?> clsMtMc = Class.forName("minetweaker.api.minecraft.MineTweakerMC", false, loader);
                Class<?> clsIItemStack = Class.forName("minetweaker.api.item.IItemStack", false, loader);
                Class<?> clsIIngredient = Class.forName("minetweaker.api.item.IIngredient", false, loader);
                mtMcGetItemStackMethod = clsMtMc.getMethod("getItemStack", clsIItemStack);
                mtIngGetItemsMethod = clsIIngredient.getMethod("getItems");
            } catch (Throwable ignored) {
                mtMcGetItemStackMethod = null;
                mtIngGetItemsMethod = null;
            }
            mtMcReflectInit = true;
        }
    }

    private static Method[] getMineTweakerRecipeMethods(Class<?> mtRecClass, boolean shaped) {
        if (mtRecClass == null) return null;
        Method[] cached = MT_RECIPE_METHODS_CACHE.get(mtRecClass);
        if (cached != null) return cached.length == 0 ? null : cached;
        try {
            Method[] resolved = shaped
                    ? new Method[]{
                            mtRecClass.getMethod("getWidth"),
                            mtRecClass.getMethod("getHeight"),
                            mtRecClass.getMethod("getIngredients"),
                            mtRecClass.getMethod("getIngredientsX"),
                            mtRecClass.getMethod("getIngredientsY")
                    }
                    : new Method[]{
                            mtRecClass.getMethod("getIngredients")
                    };
            MT_RECIPE_METHODS_CACHE.putIfAbsent(mtRecClass, resolved);
            return resolved;
        } catch (Throwable ignored) {
            MT_RECIPE_METHODS_CACHE.putIfAbsent(mtRecClass, new Method[0]);
            return null;
        }
    }

    private static void ensureAe2RecipeReflectInit(ClassLoader loader) {
        if (ae2RecipeReflectInit) return;
        synchronized (InGameRecipeSource.class) {
            if (ae2RecipeReflectInit) return;
            try {
                Class<?> clsShaped = Class.forName("appeng.recipes.game.ShapedRecipe", false, loader);
                ae2ShapedIsEnabled = clsShaped.getMethod("isEnabled");
                ae2ShapedGetWidth = clsShaped.getMethod("getWidth");
                ae2ShapedGetHeight = clsShaped.getMethod("getHeight");
                ae2ShapedGetIngredients = clsShaped.getMethod("getIngredients");

                Class<?> clsShapeless = Class.forName("appeng.recipes.game.ShapelessRecipe", false, loader);
                ae2ShapelessIsEnabled = clsShapeless.getMethod("isEnabled");
                ae2ShapelessGetInput = clsShapeless.getMethod("getInput");

                Class<?> clsIng = Class.forName("appeng.api.recipes.IIngredient", false, loader);
                ae2IngIsAir = clsIng.getMethod("isAir");
                ae2IngGetItemStackSet = clsIng.getMethod("getItemStackSet");
            } catch (Throwable ignored) {
                ae2ShapedIsEnabled = null;
                ae2ShapelessIsEnabled = null;
                ae2IngIsAir = null;
                ae2IngGetItemStackSet = null;
            }
            ae2RecipeReflectInit = true;
        }
    }

    /** 将 CraftTweaker/MineTweaker 的 {@code minetweaker.api.item.IIngredient} 展开为 MC 1.7.10 的 ItemStack 列表。 */
    private static List<ItemStack> expandMineTweakerStacks(Object mtIng) {
        if (mtIng == null) return Collections.emptyList();
        try {
            ensureMineTweakerReflectInit(mtIng.getClass().getClassLoader());
            Method mGetItems = mtIngGetItemsMethod != null ? mtIngGetItemsMethod : mtIng.getClass().getMethod("getItems");
            Method mGetStack = mtMcGetItemStackMethod;
            if (mGetStack == null) return Collections.emptyList();
            Object itemsObj = mGetItems.invoke(mtIng);
            if (!(itemsObj instanceof List)) return Collections.emptyList();
            List<?> mtItems = (List<?>) itemsObj;
            if (mtItems.isEmpty()) return Collections.emptyList();
            List<ItemStack> out = new ArrayList<>();
            for (Object it : mtItems) {
                if (it == null) continue;
                Object mcSt = mGetStack.invoke(null, it);
                if (mcSt instanceof ItemStack && ((ItemStack) mcSt).getItem() != null) {
                    out.add(((ItemStack) mcSt).copy());
                    if (out.size() >= InGameRecipeSource.MAX_ORE_ALTERNATIVES) {
                        InGameRecipeSource.reportLimit("MineTweaker inputs", InGameRecipeSource.MAX_ORE_ALTERNATIVES, mcSt);
                        break;
                    }
                }
            }
            return out;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static IngredientSpec expandMineTweakerInput(Object mtIng) {
        List<ItemStack> stacks = expandMineTweakerStacks(mtIng);
        if (stacks.isEmpty()) return null;
        return toOreCraftingIngredient(stacks);
    }

    /** 将 AE2 的 {@code appeng.api.recipes.IIngredient}（或原始 ItemStack）展开为 MC 1.7.10 的 ItemStack 列表。 */
    private static List<ItemStack> expandAe2Stacks(Object aeIng) {
        if (aeIng == null) return Collections.emptyList();
        if (aeIng instanceof ItemStack) {
            return Collections.singletonList(((ItemStack) aeIng).copy());
        }
        try {
            ensureAe2RecipeReflectInit(aeIng.getClass().getClassLoader());
            Method mIsAir = ae2IngIsAir != null ? ae2IngIsAir : aeIng.getClass().getMethod("isAir");
            Method mGetSet = ae2IngGetItemStackSet != null ? ae2IngGetItemStackSet : aeIng.getClass().getMethod("getItemStackSet");
            Object isAir = mIsAir.invoke(aeIng);
            if (Boolean.TRUE.equals(isAir)) return Collections.emptyList();
            Object setObj = mGetSet.invoke(aeIng);
            if (setObj instanceof ItemStack[]) {
                List<ItemStack> out = new ArrayList<>();
                for (ItemStack st : (ItemStack[]) setObj) {
                    if (st != null && st.getItem() != null) {
                        out.add(st.copy());
                        if (out.size() >= InGameRecipeSource.MAX_ORE_ALTERNATIVES) {
                            InGameRecipeSource.reportLimit("AE2 recipe inputs", InGameRecipeSource.MAX_ORE_ALTERNATIVES, st);
                            break;
                        }
                    }
                }
                return out;
            }
        } catch (Throwable ignored) {}
        return Collections.emptyList();
    }

    private static IngredientSpec expandAe2Input(Object aeIng) {
        List<ItemStack> stacks = expandAe2Stacks(aeIng);
        if (stacks.isEmpty()) return null;
        return toOreCraftingIngredient(stacks);
    }

    private static void addExpandedCraftingAlternatives(ItemStack st, List<ItemKey> alts) {
        if (st == null || st.getItem() == null) return;
        ItemKey k = ItemKeyAdapter.fromStack(st);
        if (k != null && !alts.contains(k)) {
            alts.add(k);
        }
        if (st.getItemDamage() == OreDictionary.WILDCARD_VALUE) {
            Item item = st.getItem();
            // 有些罐子用损伤值表示液量，损伤值为零可能代表满罐，不能作为空罐替代。
            if (!item.isDamageable() || item.getHasSubtypes()) {
                ItemKey m0 = ItemKeyAdapter.fromStack(new ItemStack(item, 1, 0));
                if (m0 != null && !alts.contains(m0)) {
                    alts.add(m0);
                }
            }
            if (item.getHasSubtypes()) {
                try {
                    List<ItemStack> subs = new ArrayList<>();
                    item.getSubItems(item, null, subs);
                    for (ItemStack sub : subs) {
                        ItemKey sk = ItemKeyAdapter.fromStack(sub);
                        if (sk != null && !alts.contains(sk)) {
                            alts.add(sk);
                            if (alts.size() >= InGameRecipeSource.MAX_ORE_ALTERNATIVES) {
                                InGameRecipeSource.reportLimit("crafting subtypes", InGameRecipeSource.MAX_ORE_ALTERNATIVES, sk);
                                break;
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }
    }

    record CustomGrid(int width, int height, boolean shaped, List<Object> slots, Set<Integer> orbs) {}

    /** Accept only an explicit static layout. Never discard an unknown ingredient or infer a dynamic output. */
    static CustomGrid readCustomGrid(Object recipe) {
        try {
            Class<?> type = recipe.getClass();
            boolean shaped = !type.getSimpleName().toLowerCase(Locale.ROOT).contains("shapeless");
            int w = readIntField(recipe, "width", readIntField(recipe, "recipeWidth", -1));
            int h = readIntField(recipe, "height", readIntField(recipe, "recipeHeight", -1));
            if (shaped && (w < 1 || h < 1 || w > 3 || h > 3)) return null;
            Object input = type.getMethod("getInput").invoke(recipe);
            List<?> entries = input instanceof Object[] a ? Arrays.asList(a) : input instanceof List<?> l ? l : null;
            if (entries == null || entries.isEmpty() || entries.size() > 9 || (shaped && entries.size() != w * h)) return null;
            if (!shaped) w = h = entries.size() <= 4 ? 2 : 3;
            Set<Integer> orbs = new HashSet<>();
            List<Object> slots = new ArrayList<>(entries.size());
            for (Object entry : entries) {
                if (entry == null && shaped) {
                    slots.add(null);
                    continue;
                }
                if (entry instanceof Integer level && type.getName().startsWith("WayofTime.alchemicalWizardry.")
                        && type.getSimpleName().endsWith("BloodOrbRecipe")) {
                    Class<?> orb = Class.forName("WayofTime.alchemicalWizardry.api.items.interfaces.IBloodOrb",
                            false, type.getClassLoader());
                    Method tier = orb.getMethod("getOrbLevel");
                    List<ItemStack> eligible = new ArrayList<>();
                    for (Object item : Item.itemRegistry) {
                        if (orb.isInstance(item) && ((Number) tier.invoke(item)).intValue() >= level) {
                            eligible.add(new ItemStack((Item) item));
                        }
                    }
                    entry = eligible;
                    orbs.add(slots.size());
                }
                if (entry instanceof String ore && !ore.isEmpty()) entry = OreDictionary.getOres(ore, false);
                if (entry instanceof Object[] array) entry = Arrays.asList(array);
                if (entry instanceof List<?> list) {
                    if (list.isEmpty()) return null;
                    for (Object alt : list) if (!(alt instanceof ItemStack st) || st.getItem() == null) return null;
                } else if (!(entry instanceof ItemStack st) || st.getItem() == null) return null;
                slots.add(entry);
            }
            return slots.stream().allMatch(java.util.Objects::isNull) ? null : new CustomGrid(w, h, shaped, slots, orbs);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unsupported) {
            return null;
        }
    }

    // GT 的螺丝刀调档用通配输入，直接索引会被判为自循环。仅允许从 0 号编程，
    // 不能为了做出一种档位而拿走仓库里已配置好的其他档位。
    static void selectBlankCircuit(List<IngredientSpec> grid, ItemKey output) {
        if (!"gregtech:gt.integrated_circuit".equals(output.registryId) || output.meta < 1 || output.meta > 24) return;
        int source = -1;
        boolean screwdriver = false;
        ItemKey blank = null;
        for (int i = 0; i < grid.size(); i++) {
            var cell = grid.get(i);
            if (cell == null) continue;
            if (cell.nonConsumed) {
                screwdriver = cell.alternatives.stream().anyMatch(item -> GtCraftTools.role(item) == GtCraftTools.Role.SCREWDRIVER);
            } else if (cell.count == 1 && cell.alternatives.stream().anyMatch(item ->
                    output.registryId.equals(item.registryId) && item.meta == ItemKey.WILDCARD_META)) {
                source = i;
                blank = cell.alternatives.stream().filter(item -> output.registryId.equals(item.registryId) && item.meta == 0)
                        .findFirst().orElse(null);
            }
        }
        if (screwdriver && blank != null) grid.set(source, IngredientSpec.consumed(blank, 1));
    }

    private static IngredientSpec toCraftingIngredient(ItemStack stack) {
        ItemKey key = ItemKeyAdapter.fromStack(stack);
        if (key == null) return null;
        boolean tool = isNonConsumedCraftingTool(stack);
        if (stack.getItemDamage() == OreDictionary.WILDCARD_VALUE && !tool) {
            List<ItemKey> alts = new ArrayList<>();
            addExpandedCraftingAlternatives(stack, alts);
            if (!alts.isEmpty()) {
                return IngredientSpec.consumedAny(alts, 1, key.displayName);
            }
        }
        if (tool) {
            return IngredientSpec.tool(Collections.singletonList(key), key.displayName);
        }
        return IngredientSpec.consumed(key, 1);
    }

    private static IngredientSpec toOreCraftingIngredient(Object entry) {
        if (entry instanceof ItemStack) {
            return toCraftingIngredient((ItemStack) entry);
        }
        if (entry instanceof List) {
            List<?> list = (List<?>) entry;
            if (list.isEmpty()) return null;
            List<ItemKey> alts = new ArrayList<>();
            boolean anyTool = false;
            String label = null;
            for (Object o : list) {
                if (o instanceof ItemStack) {
                    ItemStack st = (ItemStack) o;
                    boolean tool = isNonConsumedCraftingTool(st);
                    if (tool) anyTool = true;
                    int before = alts.size();
                    addExpandedCraftingAlternatives(st, alts);
                    if (label == null && alts.size() > before) {
                        label = alts.get(before).displayName;
                    }
                    if (!anyTool && alts.size() >= InGameRecipeSource.MAX_ORE_ALTERNATIVES) {
                        InGameRecipeSource.reportLimit("crafting ore inputs", InGameRecipeSource.MAX_ORE_ALTERNATIVES, label);
                        break;
                    }
                }
            }
            if (alts.isEmpty()) return null;
            if (anyTool) {
                alts.sort((a, b) -> {
                    int pa = a.registryId.contains("metatool") ? 0 : SingleUseTools.isSingleUse(a) ? 2 : 1;
                    int pb = b.registryId.contains("metatool") ? 0 : SingleUseTools.isSingleUse(b) ? 2 : 1;
                    return Integer.compare(pa, pb);
                });
                return IngredientSpec.tool(alts, alts.get(0).displayName);
            }
            return IngredientSpec.consumedAny(alts, 1, label);
        }
        return null;
    }

    private static boolean isNonConsumedCraftingTool(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        Item item = stack.getItem();
        if (InGameRecipeSource.isGtMetaTool(item)) {
            return true;
        }
        try {
            int[] oreIds = OreDictionary.getOreIDs(stack);
            if (oreIds != null) {
                for (int id : oreIds) {
                    String name = OreDictionary.getOreName(id);
                    if (name != null && name.startsWith("craftingTool")) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        // 装满流体的容器（水桶、粘土水桶、牛奶桶、流体单元）以及采用损伤值计量液位/气压/电量的星系空罐、氧气罐与电池
        // 在工作台合成中属于消耗性组件（如 oilCanisterPartial@32767 若置 damage=0 探测会假装成满油罐返还空罐），绝非免消耗合成工具。
        if (item instanceof IFluidContainerItem
                || ItemKeyAdapter.getContainedFluid(stack) != null
                || ToolSet1710.isNonShatteringGaugeItem(stack)) {
            return false;
        }
        if (item.hasContainerItem(stack)) {
            try {
                // 配方原料常带有 OreDictionary.WILDCARD_VALUE (32767) 通配损伤值；
                // 像木砖模（WoodenBrickForm）这类可损耗合成模具在 damage >= maxDamage（32767 >= 300）时会返回 null，
                // 因此当配方物品带有通配损伤值时，必须统一使用 damage=0 进行容器返还探测。
                ItemStack probe = stack;
                if (stack.getItemDamage() == OreDictionary.WILDCARD_VALUE) {
                    probe = stack.copy();
                    probe.setItemDamage(0);
                    if (ItemKeyAdapter.getContainedFluid(probe) != null) {
                        return false;
                    }
                }
                ItemStack container = item.getContainerItem(probe);
                if (container != null && container.getItem() == item) {
                    if (item.isDamageable() || container.getItemDamage() == probe.getItemDamage()) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static List<IngredientSpec> aggregateGridIngredients(List<IngredientSpec> grid) {
        List<IngredientSpec> result = new ArrayList<>();
        Map<String, IngredientSpec> consumedByKey = new LinkedHashMap<>();
        Map<String, Integer> countsByKey = new LinkedHashMap<>();

        for (IngredientSpec spec : grid) {
            if (spec == null) continue;
            if (spec.nonConsumed) {
                result.add(spec);
            } else {
                String sig = InGameRecipeSource.ingredientSignature(spec);
                consumedByKey.putIfAbsent(sig, spec);
                countsByKey.merge(sig, Math.max(1, spec.count), Integer::sum);
            }
        }
        for (Map.Entry<String, IngredientSpec> e : consumedByKey.entrySet()) {
            IngredientSpec orig = e.getValue();
            int total = countsByKey.get(e.getKey());
            result.add(new IngredientSpec(orig.alternatives, total, false, false, -1, orig.label));
        }
        return result;
    }

    /** 为 GT MetaGeneratedTools 与铁路撬棍计算耐久/等级品质评分。 */
    private static int computeToolQualityScore(ItemStack output) {
        if (output == null || output.getItem() == null) return 0;
        if (InGameRecipeSource.isGtMetaTool(output.getItem()) && output.hasTagCompound() && output.getTagCompound().hasKey("GT.ToolStats")) {
            NBTTagCompound stats = output.getTagCompound().getCompoundTag("GT.ToolStats");
            long maxDmg = stats.getLong("MaxDamage");
            if (maxDmg <= 0) maxDmg = stats.getInteger("MaxDamage");
            int quality = stats.getInteger("HarvestLevel");
            if (quality <= 0) quality = stats.getInteger("ToolQuality");
            int base = (int) Math.min(500_000L, Math.max(1L, maxDmg / 100L));
            return base + quality * 80;
        }
        String reg = GameData.getItemRegistry().getNameForObject(output.getItem());
        if ("Railcraft:tool.crowbar".equals(reg)) return 250;
        if ("Railcraft:tool.crowbar.reinforced".equals(reg)) return 512;
        if ("Railcraft:tool.crowbar.magic".equals(reg)) return 600;
        if ("Railcraft:tool.crowbar.void".equals(reg)) return 700;
        return 0;
    }

    static List<int[]> reachabilityInputs(IRecipe rec, boolean has3x3,
                                                   GraphBuilder builder, Map<Item, String> itemRegCache) {
        List<Object> rawSlots = new ArrayList<>();
        int w = 3, h = 3;
        if (rec instanceof ShapedRecipes) {
            ShapedRecipes sr = (ShapedRecipes) rec;
            w = sr.recipeWidth; h = sr.recipeHeight;
            if (w > 3 || h > 3) return null;
            if (!has3x3 && (w > 2 || h > 2)) return null;
            if (sr.recipeItems != null) Collections.addAll(rawSlots, (Object[]) sr.recipeItems);
        } else if (rec instanceof ShapelessRecipes) {
            ShapelessRecipes sl = (ShapelessRecipes) rec;
            if (sl.recipeItems == null || sl.recipeItems.size() > 9) return null;
            if (!has3x3 && sl.recipeItems.size() > 4) return null;
            rawSlots.addAll(sl.recipeItems);
        } else if (rec instanceof ShapedOreRecipe) {
            ShapedOreRecipe sor = (ShapedOreRecipe) rec;
            w = readShapedOreWidth(sor); h = readShapedOreHeight(sor);
            Object[] arr = sor.getInput();
            if (arr == null) return null;
            if (!has3x3 && (w > 2 || h > 2)) {
                boolean isUniversal = "com.dreammaster.recipes.ShapedUniversalRecipe".equals(rec.getClass().getName());
                if (!isUniversal || !InGameRecipeSource.fitsTopLeft2x2Grid(w, h, arr)) {
                    return null;
                }
            }
            Collections.addAll(rawSlots, arr);
        } else if (rec instanceof ShapelessOreRecipe) {
            ShapelessOreRecipe slor = (ShapelessOreRecipe) rec;
            if (!has3x3 && slor.getInput().size() > 4) return null;
            rawSlots.addAll(slor.getInput());
        } else {
            String cls = rec.getClass().getName();
            if ("ic2.core.AdvRecipe".equals(cls) || "ic2.core.AdvShapelessRecipe".equals(cls)) {
                if ("ic2.core.AdvRecipe".equals(cls)) {
                    w = readIntField(rec, "inputWidth", 3); h = readIntField(rec, "inputHeight", 3);
                    if (!has3x3 && (w > 2 || h > 2)) return null;
                }
                Object[] arr = readObjectArrayField(rec, "input");
                if (arr != null) {
                    Method expand = getIc2AdvExpandMethod(rec.getClass().getClassLoader());
                    if (expand != null) {
                        for (Object o : arr) {
                            if (o != null) {
                                try {
                                    rawSlots.add(expand.invoke(null, o));
                                } catch (Throwable ignored) {}
                            }
                        }
                    }
                }
            } else if ("minetweaker.mc1710.recipes.ShapedRecipeAdvanced".equals(cls)) {
                Object mtRec = readObjectField(rec, "recipe");
                if (mtRec == null) return null;
                try {
                    Method[] mtMethods = getMineTweakerRecipeMethods(mtRec.getClass(), true);
                    if (mtMethods == null) return null;
                    w = ((Number) mtMethods[0].invoke(mtRec)).intValue();
                    h = ((Number) mtMethods[1].invoke(mtRec)).intValue();
                    if (!has3x3 && (w > 2 || h > 2)) return null;
                    Object[] ings = (Object[]) mtMethods[2].invoke(mtRec);
                    if (ings != null) {
                        for (Object ing : ings) {
                            if (ing != null) {
                                List<ItemStack> stks = expandMineTweakerStacks(ing);
                                if (stks.isEmpty()) return null;
                                rawSlots.add(stks);
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    return null;
                }
            } else if ("minetweaker.mc1710.recipes.ShapelessRecipeAdvanced".equals(cls)) {
                Object mtRec = readObjectField(rec, "recipe");
                if (mtRec == null) return null;
                try {
                    Method[] mtMethods = getMineTweakerRecipeMethods(mtRec.getClass(), false);
                    if (mtMethods == null) return null;
                    Object[] ings = (Object[]) mtMethods[0].invoke(mtRec);
                    if (ings == null) return null;
                    if (!has3x3 && ings.length > 4) return null;
                    for (Object ing : ings) {
                        if (ing != null) {
                            List<ItemStack> stks = expandMineTweakerStacks(ing);
                            if (stks.isEmpty()) return null;
                            rawSlots.add(stks);
                        }
                    }
                } catch (Throwable ignored) {
                    return null;
                }
            } else if ("appeng.recipes.game.ShapedRecipe".equals(cls)) {
                try {
                    ensureAe2RecipeReflectInit(rec.getClass().getClassLoader());
                    if (ae2ShapedIsEnabled == null || Boolean.FALSE.equals(ae2ShapedIsEnabled.invoke(rec))) return null;
                    w = ((Number) ae2ShapedGetWidth.invoke(rec)).intValue();
                    h = ((Number) ae2ShapedGetHeight.invoke(rec)).intValue();
                    if (!has3x3 && (w > 2 || h > 2)) return null;
                    Object[] ings = (Object[]) ae2ShapedGetIngredients.invoke(rec);
                    if (ings != null) {
                        for (Object ing : ings) {
                            if (ing != null) {
                                List<ItemStack> stks = expandAe2Stacks(ing);
                                if (stks.isEmpty()) return null;
                                rawSlots.add(stks);
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    return null;
                }
            } else if ("appeng.recipes.game.ShapelessRecipe".equals(cls)) {
                try {
                    ensureAe2RecipeReflectInit(rec.getClass().getClassLoader());
                    if (ae2ShapelessIsEnabled == null || Boolean.FALSE.equals(ae2ShapelessIsEnabled.invoke(rec))) return null;
                    List<?> ings = (List<?>) ae2ShapelessGetInput.invoke(rec);
                    if (ings == null) return null;
                    if (!has3x3 && ings.size() > 4) return null;
                    for (Object ing : ings) {
                        if (ing != null) {
                            List<ItemStack> stks = expandAe2Stacks(ing);
                            if (stks.isEmpty()) return null;
                            rawSlots.add(stks);
                        }
                    }
                } catch (Throwable ignored) {
                    return null;
                }
            } else {
                CustomGrid custom = readCustomGrid(rec);
                if (custom == null || (!has3x3 && (custom.width > 2 || custom.height > 2))) return null;
                rawSlots.addAll(custom.slots);
            }
        }

        List<int[]> groups = new ArrayList<>();
        Set<String> seenSlotSigs = new HashSet<>();
        for (Object slotObj : rawSlots) {
            if (slotObj == null) continue;
            if (slotObj instanceof ItemStack) {
                String ck = InGameRecipeSource.fastCanonicalKey((ItemStack) slotObj, itemRegCache);
                if (ck != null && seenSlotSigs.add(ck)) {
                    groups.add(new int[]{builder.intern(ck)});
                }
            } else if (slotObj instanceof List) {
                List<?> list = (List<?>) slotObj;
                if (list.isEmpty()) return null;
                Set<Integer> altToks = new LinkedHashSet<>();
                int cap = 0;
                for (Object o : list) {
                    if (o instanceof ItemStack) {
                        ItemStack st = (ItemStack) o;
                        String ck = InGameRecipeSource.fastCanonicalKey(st, itemRegCache);
                        if (ck != null && altToks.add(builder.intern(ck))) {
                            cap++;
                        }
                        if (st.getItemDamage() == OreDictionary.WILDCARD_VALUE && st.getItem() != null) {
                            String m0Ck = InGameRecipeSource.fastCanonicalKey(new ItemStack(st.getItem(), 1, 0), itemRegCache);
                            if (m0Ck != null) altToks.add(builder.intern(m0Ck));
                            if (st.getItem().getHasSubtypes() && cap < InGameRecipeSource.MAX_ORE_ALTERNATIVES) {
                                try {
                                    List<ItemStack> subs = new ArrayList<>();
                                    st.getItem().getSubItems(st.getItem(), null, subs);
                                    for (ItemStack sub : subs) {
                                        String sck = InGameRecipeSource.fastCanonicalKey(sub, itemRegCache);
                                        if (sck != null && altToks.add(builder.intern(sck))) {
                                            if (++cap >= InGameRecipeSource.MAX_ORE_ALTERNATIVES) break;
                                        }
                                    }
                                } catch (Throwable ignored) {}
                            }
                        }
                        if (cap >= InGameRecipeSource.MAX_ORE_ALTERNATIVES) {
                            InGameRecipeSource.reportLimit("crafting graph", InGameRecipeSource.MAX_ORE_ALTERNATIVES, st);
                            break;
                        }
                    }
                }
                if (altToks.isEmpty()) return null;
                int[] arr = new int[altToks.size()];
                long sigHash1 = 0xcbf29ce484222325L;
                long sigHash2 = 17L;
                int k = 0;
                for (int t : altToks) {
                    arr[k++] = t;
                    sigHash1 = (sigHash1 ^ t) * 0x100000001b3L;
                    sigHash2 = sigHash2 * 1315423911L + t;
                }
                String slotSig = arr.length + ":" + arr[0] + ":" + Long.toHexString(sigHash1) + ":" + Long.toHexString(sigHash2);
                if (seenSlotSigs.add(slotSig)) {
                    groups.add(arr);
                }
            }
        }
        return groups;
    }

    private static Method getIc2AdvExpandMethod(ClassLoader loader) {
        if (!ic2AdvReflectInit) {
            try {
                Class<?> advCls = Class.forName("ic2.core.AdvRecipe", false, loader);
                ic2AdvExpandMethod = advCls.getMethod("expand", Object.class);
            } catch (Throwable ignored) {
                ic2AdvExpandMethod = null;
            }
            ic2AdvReflectInit = true;
        }
        return ic2AdvExpandMethod;
    }

    private static void ensureShapedOreReflectInit(Class<?> cls) {
        if (shapedOreReflectInit) return;
        try {
            shapedOreWidthMethod = cls.getMethod("gt5u$getWidth");
            shapedOreHeightMethod = cls.getMethod("gt5u$getHeight");
        } catch (Throwable ignored) {
            shapedOreWidthMethod = null;
            shapedOreHeightMethod = null;
        }
        shapedOreReflectInit = true;
    }

    private static int readShapedOreWidth(ShapedOreRecipe sor) {
        if (GtMachineInspector.isGregTechLoaded()) {
            ensureShapedOreReflectInit(sor.getClass());
            Method m = shapedOreWidthMethod;
            if (m != null) {
                try {
                    Object v = m.invoke(sor);
                    if (v instanceof Integer && (Integer) v > 0) return (Integer) v;
                } catch (Throwable ignored) {}
            }
        }
        return readIntField(sor, "width", 3);
    }

    private static int readShapedOreHeight(ShapedOreRecipe sor) {
        if (GtMachineInspector.isGregTechLoaded()) {
            ensureShapedOreReflectInit(sor.getClass());
            Method m = shapedOreHeightMethod;
            if (m != null) {
                try {
                    Object v = m.invoke(sor);
                    if (v instanceof Integer && (Integer) v > 0) return (Integer) v;
                } catch (Throwable ignored) {}
            }
        }
        return readIntField(sor, "height", 3);
    }

    private static Field resolveCachedField(Class<?> rootClass, String fieldName) {
        if (rootClass == null || fieldName == null) return null;
        String cacheKey = rootClass.getName() + "#" + fieldName;
        Object cached = REFLECT_FIELD_CACHE.get(cacheKey);
        if (cached != null) {
            return cached == MISSING_REFLECT_FIELD ? null : (Field) cached;
        }
        Class<?> c = rootClass;
        while (c != null) {
            try {
                Field f = c.getDeclaredField(fieldName);
                f.setAccessible(true);
                REFLECT_FIELD_CACHE.putIfAbsent(cacheKey, f);
                return f;
            } catch (NoSuchFieldException ignored) {
                c = c.getSuperclass();
            } catch (Throwable t) {
                REFLECT_FIELD_CACHE.putIfAbsent(cacheKey, MISSING_REFLECT_FIELD);
                return null;
            }
        }
        REFLECT_FIELD_CACHE.putIfAbsent(cacheKey, MISSING_REFLECT_FIELD);
        return null;
    }

    private static int readIntField(Object target, String fieldName, int fallback) {
        if (target == null) return fallback;
        try {
            Field f = resolveCachedField(target.getClass(), fieldName);
            return f != null ? f.getInt(target) : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static Object readObjectField(Object target, String fieldName) {
        if (target == null) return null;
        try {
            Field f = resolveCachedField(target.getClass(), fieldName);
            return f != null ? f.get(target) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object[] readObjectArrayField(Object target, String fieldName) {
        Object v = readObjectField(target, fieldName);
        return v instanceof Object[] ? (Object[]) v : null;
    }
}
