package com.gtnhrts.compat;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.RecipeStep;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 针对 GTNH Chisel 2（凿子模组，{@code chisel-2.x-GTNH.jar}）的零编译期依赖反射桥接层。
 *
 * <p>将凿子雕琢分组（例如用于任务 <i>A Clear View</i> 的 {@code TConstruct:GlassBlock -> minecraft:glass}、
 * 各类装饰性石头/金属/工厂/实验室方块等）暴露给 {@link com.gtnhrts.production.recipe.InGameRecipeSource} 与 Horn-SAT 可达性分析，
 * 使规划器能够在 100% 合规的生存模式下自动合成铁凿子并雕琢等价方块。</p>
 */
public final class ChiselRecipeBridge {
    private static final int MAX_SOURCES_PER_TARGET = 32;

    private static volatile boolean checked;
    private static volatile boolean available;
    private static Object carvingRegistry;
    private static Method mGetGroupByBlock;
    private static Method mGetSortedGroupNames;
    private static Method mGetGroupByName;
    private static Method mGroupGetVariations;
    private static Method mGroupGetName;
    private static Method mVarGetBlock;
    private static Method mVarGetBlockMeta;
    private static volatile List<ItemKey> chiselToolKeys = Collections.emptyList();
    private static volatile List<List<ItemKey>> cachedCarvingGroups;

    private ChiselRecipeBridge() {}

    public static boolean isAvailable() {
        ensureInit();
        return available;
    }

    public static void clearCache() {
        synchronized (ChiselRecipeBridge.class) {
            cachedCarvingGroups = null;
            if (!available) {
                checked = false;
            }
        }
    }

    private static void ensureInit() {
        if (checked) return;
        synchronized (ChiselRecipeBridge.class) {
            if (checked) return;
            try {
                Class<?> clsCarving = Class.forName("team.chisel.carving.Carving");
                Field fChisel = clsCarving.getField("chisel");
                carvingRegistry = fChisel.get(null);
                if (carvingRegistry == null) {
                    checked = true;
                    return;
                }

                Class<?> clsReg = Class.forName("com.cricketcraft.chisel.api.carving.ICarvingRegistry");
                Class<?> clsGrp = Class.forName("com.cricketcraft.chisel.api.carving.ICarvingGroup");
                Class<?> clsVar = Class.forName("com.cricketcraft.chisel.api.carving.ICarvingVariation");

                mGetGroupByBlock = clsReg.getMethod("getGroup", Block.class, int.class);
                mGetSortedGroupNames = clsReg.getMethod("getSortedGroupNames");
                mGetGroupByName = clsReg.getMethod("getGroup", String.class);
                mGroupGetVariations = clsGrp.getMethod("getVariations");
                mGroupGetName = clsGrp.getMethod("getName");
                mVarGetBlock = clsVar.getMethod("getBlock");
                mVarGetBlockMeta = clsVar.getMethod("getBlockMeta");

                List<ItemKey> tools = new ArrayList<>();
                try {
                    Class<?> clsItems = Class.forName("team.chisel.init.ChiselItems");
                    for (String fieldName : new String[]{"chisel", "diamondChisel", "obsidianChisel", "netherStarChisel"}) {
                        try {
                            Object obj = clsItems.getField(fieldName).get(null);
                            if (obj instanceof Item) {
                                ItemKey k = ItemKeyAdapter.fromStack(new ItemStack((Item) obj, 1, 0));
                                if (k != null) tools.add(k);
                            }
                        } catch (Throwable ignored) {}
                    }
                } catch (Throwable ignored) {}
                if (tools.isEmpty()) {
                    Item fallback = GameData.getItemRegistry().getObject("chisel:chisel");
                    if (fallback != null) {
                        ItemKey k = ItemKeyAdapter.fromStack(new ItemStack(fallback, 1, 0));
                        if (k != null) tools.add(k);
                    }
                }
                if (tools.isEmpty()) {
                    checked = true;
                    return;
                }
                chiselToolKeys = Collections.unmodifiableList(tools);
                available = true;
                GtnhRtsMod.LOG.info("Chisel 2 carving bridge initialized ({} chisel tools registered).", chiselToolKeys.size());
            } catch (Throwable t) {
                available = false;
            } finally {
                checked = true;
            }
        }
    }

    public static boolean isChiselItem(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        for (Class<?> type = stack.getItem().getClass(); type != null; type = type.getSuperclass()) {
            if ("team.chisel.item.chisel.ItemChisel".equals(type.getName())) return true;
            for (Class<?> api : type.getInterfaces())
                if ("com.cricketcraft.chisel.api.IChiselItem".equals(api.getName())) return true;
        }
        return false;
    }

    public static List<ItemKey> getChiselToolKeys() {
        ensureInit();
        return chiselToolKeys;
    }

    public static IngredientSpec getChiselToolSpec() {
        ensureInit();
        if (chiselToolKeys.isEmpty()) return null;
        return IngredientSpec.tool(chiselToolKeys, chiselToolKeys.get(0).displayName);
    }

    /**
     * 查找可由同一雕琢组内其他方块凿出 {@code target} 的凿子转换配方。
     * 非凿子模组本体的源方块（例如 {@code TConstruct:GlassBlock}、{@code minecraft:*}）将优先排序。
     */
    public static List<RecipeStep> findRecipesProducing(ItemKey target) {
        ensureInit();
        if (!available || target == null || target.isFluid() || target.isSmelteryFluid()
                || target.meta == ItemKey.WILDCARD_META) {
            return Collections.emptyList();
        }
        String reg = target.registryId;
        int hashIdx = reg.indexOf('#');
        if (hashIdx > 0) reg = reg.substring(0, hashIdx);
        Item item = GameData.getItemRegistry().getObject(reg);
        if (item == null) return Collections.emptyList();
        Block block = Block.getBlockFromItem(item);
        if (block == null || block == Blocks.air) return Collections.emptyList();

        try {
            Object group = mGetGroupByBlock.invoke(carvingRegistry, block, target.meta);
            if (group == null) return Collections.emptyList();
            String groupName = String.valueOf(mGroupGetName.invoke(group));
            List<?> variations = (List<?>) mGroupGetVariations.invoke(group);
            if (variations == null || variations.size() < 2) return Collections.emptyList();

            Set<String> seen = new LinkedHashSet<>();
            List<ItemKey> sources = new ArrayList<>();
            for (Object v : variations) {
                if (v == null) continue;
                Block vb = (Block) mVarGetBlock.invoke(v);
                int vm = ((Number) mVarGetBlockMeta.invoke(v)).intValue();
                if (vb == null || vb == Blocks.air) continue;
                Item vi = Item.getItemFromBlock(vb);
                if (vi == null) continue;
                ItemKey vk = ItemKeyAdapter.fromStack(new ItemStack(vi, 1, vm));
                if (vk == null || vk.matches(target)) continue;
                if (seen.add(vk.canonicalKey())) {
                    sources.add(vk);
                }
            }
            if (sources.isEmpty()) return Collections.emptyList();

            sources.sort(Comparator
                    .comparingInt((ItemKey k) -> isChiselModBlock(k) ? 2 : (isPrimarySourceMod(k) ? 0 : 1))
                    .thenComparingInt(k -> k.registryId.startsWith("minecraft:") ? 0 : 1)
                    .thenComparingInt(k -> k.registryId.length())
                    .thenComparing(ItemKey::canonicalKey));

            IngredientSpec toolSpec = getChiselToolSpec();
            if (toolSpec == null) return Collections.emptyList();

            List<RecipeStep> out = new ArrayList<>();
            int limit = Math.min(MAX_SOURCES_PER_TARGET, sources.size());
            for (int i = 0; i < limit; i++) {
                ItemKey src = sources.get(i);
                out.add(new RecipeStep(
                        "chisel:" + groupName + ":" + src.canonicalKey() + "->" + target.canonicalKey(),
                        RecipeStep.Kind.CHISEL,
                        "chisel:chisel",
                        0,
                        -1,
                        10,
                        Arrays.asList(IngredientSpec.consumed(src, 1), toolSpec),
                        null,
                        false,
                        target,
                        1,
                        null
                ));
            }
            return out;
        } catch (Throwable t) {
            return Collections.emptyList();
        }
    }

    /**
     * 返回所有雕琢分组（每组包含 >= 2 个不同方块 ItemKey），供 O(N) 枢纽节点 Horn-SAT 可达性传播使用。
     */
    public static List<List<ItemKey>> getAllCarvingGroups() {
        ensureInit();
        if (!available) return Collections.emptyList();
        List<List<ItemKey>> cached = cachedCarvingGroups;
        if (cached != null) return cached;
        synchronized (ChiselRecipeBridge.class) {
            if (cachedCarvingGroups != null) return cachedCarvingGroups;
            List<List<ItemKey>> result = new ArrayList<>();
            try {
                List<?> names = (List<?>) mGetSortedGroupNames.invoke(carvingRegistry);
                if (names == null) return Collections.emptyList();
                for (Object nameObj : names) {
                    if (nameObj == null) continue;
                    Object grp = mGetGroupByName.invoke(carvingRegistry, String.valueOf(nameObj));
                    if (grp == null) continue;
                    List<?> vars = (List<?>) mGroupGetVariations.invoke(grp);
                    if (vars == null || vars.size() < 2) continue;
                    Set<String> seen = new LinkedHashSet<>();
                    List<ItemKey> keys = new ArrayList<>(vars.size());
                    for (Object v : vars) {
                        if (v == null) continue;
                        Block vb = (Block) mVarGetBlock.invoke(v);
                        int vm = ((Number) mVarGetBlockMeta.invoke(v)).intValue();
                        if (vb == null || vb == Blocks.air) continue;
                        Item vi = Item.getItemFromBlock(vb);
                        if (vi == null) continue;
                        ItemKey vk = ItemKeyAdapter.fromStack(new ItemStack(vi, 1, vm));
                        if (vk != null && seen.add(vk.canonicalKey())) {
                            keys.add(vk);
                        }
                    }
                    if (keys.size() >= 2) {
                        result.add(Collections.unmodifiableList(keys));
                    }
                }
            } catch (Throwable ignored) {}
            List<List<ItemKey>> unmod = Collections.unmodifiableList(result);
            cachedCarvingGroups = unmod;
            return unmod;
        }
    }

    private static boolean isChiselModBlock(ItemKey key) {
        return key != null && key.registryId != null
                && (key.registryId.startsWith("chisel:") || key.registryId.startsWith("chiseltones:"));
    }

    private static boolean isPrimarySourceMod(ItemKey key) {
        if (key == null || key.registryId == null) return false;
        String r = key.registryId;
        return r.startsWith("minecraft:") || r.startsWith("TConstruct:")
                || r.startsWith("gregtech:") || r.startsWith("appliedenergistics2:");
    }
}
