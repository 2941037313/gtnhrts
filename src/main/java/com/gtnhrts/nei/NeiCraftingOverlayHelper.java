package com.gtnhrts.nei;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.recipe.IngredientSpec;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.recipe.RecipeStep;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.item.ItemStack;

import java.lang.reflect.Method;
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
     * Attempts to fill the currently open crafting GUI grid via NEI's native {@code transferRecipe}.
     *
     * @return number of recipe batches transferred (&gt; 0 on success), or 0 if NEI overlay is unavailable
     *         or did not match this recipe (caller should then fall back to verified slot-by-slot fill).
     */
    public static int tryFillViaNei(Minecraft mc, RecipeStep recipe, int desiredBatches) {
        if (mc == null || recipe == null) return 0;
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
            java.lang.reflect.Field itemsField = posStackCls.getField("items");
            java.lang.reflect.Field itemField = posStackCls.getField("item");

            // Bug #11: Resolve dynamic (offsetx, offsety) from the ACTUAL crafting grid slot 0 coordinates
            // so Tinkers' Crafting Station with an adjacent chest sidebar (+116px) maps slots accurately!
            syncOverlayOffsets(overlayHandler, gui);

            Method canCraftM = null;
            try {
                canCraftM = overlayHandler.getClass().getMethod("canCraft", GuiContainer.class, iRecipeHandlerCls, int.class);
            } catch (Throwable ignored) {}

            // Bug #11 KILLER FIXES:
            // (1) Enable BogoSorter's SetCanTakeStack BEFORE calling canCraft() (previously only set before transferRecipe(),
            //     causing NEI's presenceOverlay() -> slot.canTakeStack() to return false for EVERY slot!).
            // (2) Temporarily bind mc.currentScreen = gui during canCraft()/transferRecipe() when running headlessly
            //     inside BuilderScreen/LiquidCommanderScreen/Quest/NEI, because NEI DefaultOverlayHandler.clearIngredients()
            //     and moveIngredients() abort immediately if (gui.mc.currentScreen != gui)!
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

                        int score = scoreIngredientMatch(recipe.craftingGrid, ingList, itemsField);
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

    private static void syncOverlayOffsets(Object overlayHandler, GuiContainer gui) {
        if (overlayHandler == null || gui == null || gui.inventorySlots == null) return;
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
                int computedOx = minX - 25;
                int computedOy = minY - 6;
                try {
                    java.lang.reflect.Field ox = overlayHandler.getClass().getField("offsetx");
                    ox.setInt(overlayHandler, computedOx);
                } catch (Throwable ignored) {}
                try {
                    java.lang.reflect.Field oy = overlayHandler.getClass().getField("offsety");
                    oy.setInt(overlayHandler, computedOy);
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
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
                                            java.lang.reflect.Field itemsField) throws IllegalAccessException {
        int expectedNonNull = 0;
        for (IngredientSpec sp : expectedGrid) {
            if (sp != null) expectedNonNull++;
        }
        if (neiPositionedStacks.size() != expectedNonNull) {
            return -1;
        }
        int matched = 0;
        for (IngredientSpec sp : expectedGrid) {
            if (sp == null) continue;
            boolean found = false;
            for (Object ps : neiPositionedStacks) {
                ItemStack[] alts = (ItemStack[]) itemsField.get(ps);
                if (alts == null) continue;
                for (ItemStack alt : alts) {
                    ItemKey k = ItemKeyAdapter.fromStack(alt);
                    if (k != null && sp.accepts(k)) {
                        found = true;
                        break;
                    }
                }
                if (found) break;
            }
            if (!found) return -1;
            matched++;
        }
        return matched;
    }
}
