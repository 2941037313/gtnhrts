package com.gtnhrts.nei;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.recipe.IngredientSpec;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.recipe.RecipeStep;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.item.ItemStack;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Invokes GTNH 2.9.0 NEI's native crafting overlay transfer (specifically Tinkers' Construct
 * {@code CraftingStationOverlayHandler} or NEI's {@code DefaultOverlayHandler}) directly on an open
 * Crafting Station / Workbench GUI so ingredients are pulled from both player inventory AND any
 * adjacent chest in a single atomic NEI call.
 */
public final class NeiCraftingOverlayHelper {
    private NeiCraftingOverlayHelper() {}

    /**
     * Pure-Java headless-testable NEI PositionedStack 1-to-1 matching + shaped coordinate scoring
     * and class-hierarchy {@code offsetx}/{@code offsety} snapshot/restore policy (zero Minecraft imports).
     */
    public static final class OverlayMatchPolicy {
        private OverlayMatchPolicy() {}

        public static final class OffsetSnapshot {
            private final Object target;
            private final Field oxField;
            private final Field oyField;
            private final int prevOx;
            private final int prevOy;

            OffsetSnapshot(Object target, Field oxField, Field oyField, int prevOx, int prevOy) {
                this.target = target;
                this.oxField = oxField;
                this.oyField = oyField;
                this.prevOx = prevOx;
                this.prevOy = prevOy;
            }

            public void restore() {
                if (target == null) return;
                if (oxField != null) {
                    try {
                        oxField.setInt(target, prevOx);
                    } catch (Throwable ignored) {}
                }
                if (oyField != null) {
                    try {
                        oyField.setInt(target, prevOy);
                    } catch (Throwable ignored) {}
                }
            }
        }

        public static Field findFieldInHierarchy(Class<?> cls, String name) {
            if (cls == null || name == null) return null;
            try {
                Field pub = cls.getField(name);
                pub.setAccessible(true);
                return pub;
            } catch (Throwable ignored) {}
            for (Class<?> cur = cls; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
                try {
                    Field f = cur.getDeclaredField(name);
                    f.setAccessible(true);
                    return f;
                } catch (Throwable ignored) {}
            }
            return null;
        }

        public static OffsetSnapshot applyOffsets(Object overlayHandler, int computedOx, int computedOy) {
            if (overlayHandler == null) return null;
            Class<?> cls = overlayHandler.getClass();
            Field oxField = findFieldInHierarchy(cls, "offsetx");
            Field oyField = findFieldInHierarchy(cls, "offsety");
            if (oxField == null && oyField == null) return null;
            int prevOx = 0;
            int prevOy = 0;
            try {
                if (oxField != null) {
                    prevOx = oxField.getInt(overlayHandler);
                    oxField.setInt(overlayHandler, computedOx);
                }
            } catch (Throwable ignored) {
                oxField = null;
            }
            try {
                if (oyField != null) {
                    prevOy = oyField.getInt(overlayHandler);
                    oyField.setInt(overlayHandler, computedOy);
                }
            } catch (Throwable ignored) {
                oyField = null;
            }
            if (oxField == null && oyField == null) return null;
            return new OffsetSnapshot(overlayHandler, oxField, oyField, prevOx, prevOy);
        }

        private static final class IndexedSpec {
            final int gridIndex;
            final IngredientSpec spec;

            IndexedSpec(int gridIndex, IngredientSpec spec) {
                this.gridIndex = gridIndex;
                this.spec = spec;
            }
        }

        /**
         * Scores an NEI recipe's {@code PositionedStack}s against {@code expectedGrid} using strict 1-to-1
         * {@code boolean[] usedPs} assignment plus shaped {@code (relx - 25) / 18, (rely - 6) / 18} coordinate bonus.
         * Returns {@code -1} if counts differ or no 1-to-1 matching exists.
         */
        public static int scorePositionedIngredients(List<IngredientSpec> expectedGrid,
                                                     List<List<ItemKey>> psAlternatives,
                                                     int[] psRelX,
                                                     int[] psRelY,
                                                     boolean shaped) {
            if (expectedGrid == null || psAlternatives == null) return -1;
            List<IndexedSpec> nonNull = new ArrayList<>();
            for (int i = 0; i < expectedGrid.size(); i++) {
                IngredientSpec sp = expectedGrid.get(i);
                if (sp != null) {
                    nonNull.add(new IndexedSpec(i, sp));
                }
            }
            if (psAlternatives.size() != nonNull.size()) {
                return -1;
            }
            // Match narrower/exact IngredientSpecs before broad OreDict specs so wildcards never steal a specific slot
            nonNull.sort(Comparator
                    .comparingInt((IndexedSpec s) -> s.spec.alternatives.size())
                    .thenComparingInt(s -> s.gridIndex));

            boolean[] usedPs = new boolean[psAlternatives.size()];
            int coordBonusWeight = shaped ? 25 : 15;
            int totalScore = 0;

            for (IndexedSpec entry : nonNull) {
                int expRow = entry.gridIndex / 3;
                int expCol = entry.gridIndex % 3;
                int bestP = -1;
                int bestSlotScore = -1;

                for (int p = 0; p < psAlternatives.size(); p++) {
                    if (usedPs[p]) continue;
                    List<ItemKey> alts = psAlternatives.get(p);
                    if (alts == null || alts.isEmpty()) continue;
                    boolean acceptsAny = false;
                    for (ItemKey k : alts) {
                        if (k != null && entry.spec.accepts(k)) {
                            acceptsAny = true;
                            break;
                        }
                    }
                    if (!acceptsAny) continue;

                    int slotScore = 10;
                    if (psRelX != null && psRelY != null && p < psRelX.length && p < psRelY.length) {
                        int rx = psRelX[p] - 25;
                        int ry = psRelY[p] - 6;
                        if (rx >= 0 && ry >= 0 && (rx / 18) == expCol && (ry / 18) == expRow) {
                            slotScore += coordBonusWeight;
                        }
                    }
                    if (slotScore > bestSlotScore) {
                        bestSlotScore = slotScore;
                        bestP = p;
                    }
                }

                if (bestP < 0) {
                    return -1;
                }
                usedPs[bestP] = true;
                totalScore += bestSlotScore;
            }
            return totalScore;
        }
    }

    /**
     * Attempts to fill the currently open crafting GUI grid via NEI's native {@code transferRecipe}.
     *
     * @return number of recipe batches transferred (&gt; 0 on success), or 0 if NEI overlay is unavailable
     *         or did not match this recipe (caller should then fall back to verified slot-by-slot fill).
     */
    public static int tryFillViaNei(Minecraft mc, RecipeStep recipe, int desiredBatches) {
        if (mc == null || recipe == null || desiredBatches <= 0) return 0;
        if (recipe.isMachineRecipe() || recipe.craftingGrid.isEmpty()) return 0;

        GuiContainer gui = com.gtnhrts.execution.HeadlessContainerHelper.getActiveHeadlessGui();
        if (gui == null && mc.currentScreen instanceof GuiContainer) {
            gui = (GuiContainer) mc.currentScreen;
        }
        if (gui == null || gui.inventorySlots == null) return 0;
        // Never pass dummy RtsGuiDummyContainer (0 slots) into NEI!
        if (gui.inventorySlots.inventorySlots == null || gui.inventorySlots.inventorySlots.size() < 10) {
            return 0;
        }
        if (gui.mc == null) {
            gui.mc = mc;
        }
        ItemStack targetStack = ItemKeyAdapter.toStack(recipe.primaryOutput);
        if (targetStack == null) return 0;

        try {
            // 1. Obtain the best NEI overlay handler for this GUI (TConstruct's CraftingStationOverlayHandler when open!)
            Object overlayHandler = resolveOverlayHandler(gui);
            if (overlayHandler == null) return 0;

            // 2. Query NEI's live crafting handlers for this output item
            Class<?> guiCraftingCls = Class.forName("codechicken.nei.recipe.GuiCraftingRecipe");
            Method getHandlers = guiCraftingCls.getMethod("getCraftingHandlers", String.class, Object[].class);
            @SuppressWarnings("unchecked")
            List<Object> handlers = (List<Object>) getHandlers.invoke(null, "item", new Object[]{targetStack});
            if (handlers == null || handlers.isEmpty()) return 0;

            Class<?> iRecipeHandlerCls = Class.forName("codechicken.nei.recipe.IRecipeHandler");
            Method numRecipesM = iRecipeHandlerCls.getMethod("numRecipes");
            Method getResultM = iRecipeHandlerCls.getMethod("getResultStack", int.class);
            Method getIngredsM = iRecipeHandlerCls.getMethod("getIngredientStacks", int.class);
            Class<?> posStackCls = Class.forName("codechicken.nei.PositionedStack");
            Field itemsField = posStackCls.getField("items");
            Field itemField = posStackCls.getField("item");
            Field relxField = posStackCls.getField("relx");
            Field relyField = posStackCls.getField("rely");

            Method canCraftM = null;
            try {
                canCraftM = overlayHandler.getClass().getMethod("canCraft", GuiContainer.class, iRecipeHandlerCls, int.class);
            } catch (Throwable ignored) {}

            // Bug #11: Resolve dynamic (offsetx, offsety) from the ACTUAL crafting grid slot 0 coordinates
            // so Tinkers' Crafting Station with an adjacent chest sidebar (+116px) maps slots accurately,
            // AND always restore original offsets in `finally` so shared RecipeInfo handlers are never left mutated!
            OverlayMatchPolicy.OffsetSnapshot savedOffsets = syncOverlayOffsets(overlayHandler, gui);
            Boolean prevBogo = com.gtnhrts.execution.HeadlessContainerHelper.setBogoCanTakeStack(true);
            net.minecraft.client.gui.GuiScreen prevScreen = mc.currentScreen;
            boolean swappedScreen = (prevScreen != gui);
            if (swappedScreen) {
                mc.currentScreen = gui;
            }
            try {
                Object bestHandler = null;
                int bestIndex = -1;
                int bestScore = -1;

                for (Object h : handlers) {
                    if (h == null) continue;
                    String hName = h.getClass().getName();
                    // Restrict to standard crafting table handlers (shaped / shapeless)
                    if (!hName.contains("Shaped") && !hName.contains("Shapeless") && !hName.contains("Crafting")) {
                        continue;
                    }
                    int count = ((Number) numRecipesM.invoke(h)).intValue();
                    for (int r = 0; r < count; r++) {
                        Object resPs = getResultM.invoke(h, r);
                        if (resPs == null) continue;
                        ItemStack resStack = (ItemStack) itemField.get(resPs);
                        if (resStack == null || !ItemKeyAdapter.stackMatches(resStack, recipe.primaryOutput)) continue;

                        // Verify NEI itself sees ALL ingredients for this exact recipe index in player inventory / adjacent Tinkers' chest!
                        if (canCraftM != null) {
                            boolean craftable = Boolean.TRUE.equals(canCraftM.invoke(overlayHandler, gui, h, r));
                            if (!craftable) continue;
                        }

                        @SuppressWarnings("unchecked")
                        List<Object> ingList = (List<Object>) getIngredsM.invoke(h, r);
                        if (ingList == null || ingList.isEmpty()) continue;

                        int score = scoreIngredientMatch(
                                recipe.craftingGrid, ingList, itemsField, relxField, relyField, recipe.shaped);
                        if (score > bestScore) {
                            bestScore = score;
                            bestHandler = h;
                            bestIndex = r;
                        }
                    }
                }

                if (bestHandler == null || bestIndex < 0 || bestScore <= 0) {
                    return 0;
                }

                int mult = Math.max(1, Math.min(64, desiredBatches));
                Method transferM = overlayHandler.getClass().getMethod(
                        "transferRecipe", GuiContainer.class, iRecipeHandlerCls, int.class, int.class);
                int transferred = ((Number) transferM.invoke(overlayHandler, gui, bestHandler, bestIndex, mult)).intValue();
                if (transferred > 0 && hasAnyCraftingGridItem(gui)) {
                    GtnhRtsMod.LOG.info("[NeiCraftingOverlay] NEI {} transferred {}x {} into {}",
                            overlayHandler.getClass().getSimpleName(), transferred,
                            recipe.primaryOutput.displayName, gui.getClass().getSimpleName());
                    return transferred;
                }
                return 0;
            } finally {
                if (savedOffsets != null) {
                    savedOffsets.restore();
                }
                if (swappedScreen) {
                    mc.currentScreen = prevScreen;
                }
                if (prevBogo != null && !prevBogo) {
                    com.gtnhrts.execution.HeadlessContainerHelper.setBogoCanTakeStack(false);
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.debug("[NeiCraftingOverlay] Native NEI overlay fallback for {}: {}",
                    recipe.primaryOutput.displayName, t.getMessage());
            return 0;
        }
    }

    private static OverlayMatchPolicy.OffsetSnapshot syncOverlayOffsets(Object overlayHandler, GuiContainer gui) {
        if (overlayHandler == null || gui == null || gui.inventorySlots == null) return null;
        try {
            int minX = Integer.MAX_VALUE;
            int minY = Integer.MAX_VALUE;
            for (Object obj : gui.inventorySlots.inventorySlots) {
                if (!(obj instanceof net.minecraft.inventory.Slot)) continue;
                net.minecraft.inventory.Slot s = (net.minecraft.inventory.Slot) obj;
                if (s.inventory instanceof net.minecraft.inventory.InventoryCrafting) {
                    if (s.xDisplayPosition < minX) minX = s.xDisplayPosition;
                    if (s.yDisplayPosition < minY) minY = s.yDisplayPosition;
                }
            }
            if (minX < Integer.MAX_VALUE && minY < Integer.MAX_VALUE) {
                // NEI crafting PositionedStack top-left slot is at relx=25, rely=6
                return OverlayMatchPolicy.applyOffsets(overlayHandler, minX - 25, minY - 6);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean hasAnyCraftingGridItem(GuiContainer gui) {
        if (gui == null || gui.inventorySlots == null) return false;
        for (Object obj : gui.inventorySlots.inventorySlots) {
            if (!(obj instanceof net.minecraft.inventory.Slot)) continue;
            net.minecraft.inventory.Slot s = (net.minecraft.inventory.Slot) obj;
            if (s.inventory instanceof net.minecraft.inventory.InventoryCrafting && s.getHasStack()) {
                return true;
            }
        }
        return false;
    }

    private static Object resolveOverlayHandler(GuiContainer gui) {
        // First ask NEI's RecipeInfo registry for the exact registered handler of this GUI (handles Tinkers, Avaritia, etc.)
        try {
            Class<?> recipeInfoCls = Class.forName("codechicken.nei.recipe.RecipeInfo");
            Method getOverlayM = recipeInfoCls.getMethod("getOverlayHandler", GuiContainer.class, String.class);
            Object reg = getOverlayM.invoke(null, gui, "crafting");
            if (reg != null) {
                return reg;
            }
        } catch (Throwable ignored) {}

        try {
            // Prefer Tinkers' Construct CraftingStationOverlayHandler when CraftingStationContainer is open!
            if (gui.inventorySlots != null
                    && gui.inventorySlots.getClass().getName().contains("CraftingStationContainer")) {
                Class<?> tcOverlayCls = Class.forName("tconstruct.plugins.nei.CraftingStationOverlayHandler");
                return tcOverlayCls.getDeclaredConstructor().newInstance();
            }
        } catch (Throwable ignored) {}

        try {
            Class<?> defCls = Class.forName("codechicken.nei.recipe.DefaultOverlayHandler");
            return defCls.getDeclaredConstructor().newInstance();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int scoreIngredientMatch(List<IngredientSpec> expectedGrid, List<Object> neiPositionedStacks,
                                            Field itemsField, Field relxField, Field relyField,
                                            boolean shaped) throws IllegalAccessException {
        int n = neiPositionedStacks.size();
        List<List<ItemKey>> psAlts = new ArrayList<>(n);
        int[] psRelX = new int[n];
        int[] psRelY = new int[n];
        for (int i = 0; i < n; i++) {
            Object ps = neiPositionedStacks.get(i);
            ItemStack[] alts = (ItemStack[]) itemsField.get(ps);
            psRelX[i] = relxField.getInt(ps);
            psRelY[i] = relyField.getInt(ps);
            if (alts == null || alts.length == 0) {
                psAlts.add(Collections.emptyList());
            } else {
                List<ItemKey> keys = new ArrayList<>(alts.length);
                for (ItemStack alt : alts) {
                    ItemKey k = ItemKeyAdapter.fromStack(alt);
                    if (k != null) {
                        keys.add(k);
                    }
                }
                psAlts.add(keys);
            }
        }
        return OverlayMatchPolicy.scorePositionedIngredients(expectedGrid, psAlts, psRelX, psRelY, shaped);
    }
}
