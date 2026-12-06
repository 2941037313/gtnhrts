package com.gtnhrts.nei;

import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.recipe.ProductionQueue;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import codechicken.nei.PositionedStack;
import codechicken.nei.recipe.FurnaceRecipeHandler;
import codechicken.nei.recipe.GuiRecipeButton;
import codechicken.nei.recipe.IRecipeHandler;
import codechicken.nei.recipe.RecipeHandlerRef;
import codechicken.nei.recipe.ShapedRecipeHandler;
import codechicken.nei.recipe.ShapelessRecipeHandler;
import gregtech.api.recipe.RecipeMap;
import gregtech.api.util.GTRecipe;
import gregtech.api.util.GTUtility;
import gregtech.nei.GTNEIDefaultHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.item.ItemStack;
import net.minecraft.util.StatCollector;
import net.minecraftforge.fluids.FluidStack;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Clickable button injected directly onto every GTNH 2.9.0 NEI recipe page (inspired by NEI-RecipeTree):
 * <ul>
 *   <li>Normal mode ("R"): adds this recipe's output to the RTS Production Queue with this machine pinned,
 *       and opens the RTS Recipe Tree screen.</li>
 *   <li>Resolution mode ("S"): pins this recipe for the pending node clicked in the RTS Recipe Tree
 *       and returns straight back to the RTS Recipe Tree.</li>
 * </ul>
 */
public final class RtsRecipeButton extends GuiRecipeButton {
    private static final int BUTTON_ID_OFFSET = 320;
    private final boolean resolveMode;

    public RtsRecipeButton(RecipeHandlerRef handlerRef, int x, int y, boolean resolveMode) {
        super(handlerRef, x, y, BUTTON_ID_OFFSET + handlerRef.recipeIndex, resolveMode ? "S" : "R");
        this.resolveMode = resolveMode;
    }

    @Override
    protected void drawContent(Minecraft mc, int y, int x, boolean mouseOver) {
        GL11.glColor4f(1.0F, 1.0F, 1.0F, this.enabled ? 1.0F : 0.45F);
        String glyph = resolveMode ? "S" : "R";
        int color;
        if (!this.enabled) {
            color = 0xFF777777;
        } else if (resolveMode) {
            color = mouseOver ? 0xFF66FF88 : 0xFF44CC66;
        } else {
            color = mouseOver ? 0xFF66EEFF : 0xFF33C8F0;
        }
        mc.fontRenderer.drawStringWithShadow(glyph, this.xPosition + 3, this.yPosition + 2, color);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
    }

    @Override
    public void mouseReleased(int mouseX, int mouseY) {
        if (!this.enabled || !this.visible || handlerRef == null || handlerRef.handler == null) return;
        if (!RtsRecipeButtonHandler.ButtonPolicy.isInsideBounds(
                mouseX, mouseY, this.xPosition, this.yPosition, this.width, this.height)) {
            return;
        }

        String machineId = resolveMachineId(handlerRef.handler);
        Minecraft mc = Minecraft.getMinecraft();

        if (resolveMode && ProductionQueue.get().isResolvingRecipe()) {
            ItemKey pending = ProductionQueue.get().getPendingResolutionKey();
            ProductionQueue.get().pinRecipe(pending, machineId);
            ProductionQueue.get().clearPendingResolution();
            try { com.gtnhrts.api.ui.RtsUiApi.crafting().scanAndReplanQueue(); } catch (Throwable ignored) {}
            openRtsRecipeTreeScreen(mc);
            return;
        }

        ItemStack outStack = extractPrimaryOutput(handlerRef);
        if (outStack == null) return;
        ItemKey key = ItemKeyAdapter.fromRecipeOrNeiStack(outStack);
        if (key == null) return;

        boolean isFluid = key.isFluid() || key.isSmelteryFluid();
        int quickCount = RtsRecipeButtonHandler.ButtonPolicy.quickCraftCount(
                GuiScreen.isShiftKeyDown(), GuiScreen.isCtrlKeyDown(), outStack.getMaxStackSize(), isFluid);
        if (quickCount > 0) {
            com.gtnhrts.execution.TaskManager.get().enqueueOrStart(key, outStack, quickCount, machineId);
            String qtyLbl = isFluid ? (" " + quickCount + " mB") : (" x" + quickCount);
            MuoniumIslandBridge.publishNotice(
                    com.gtnhrts.execution.TaskManager.get().isAutoControlActive()
                            ? com.gtnhrts.client.RtsI18n.zhEn("已追加排队", "Queued")
                            : com.gtnhrts.client.RtsI18n.zhEn("立即合成", "Craft Now"),
                    outStack.getDisplayName() + qtyLbl, "ok");
            return;
        }

        com.gtnhrts.ui.screen.StandaloneQuantityPickerOverlay.get().open(key, outStack, machineId);
    }

    public static LiquidCommanderScreen openRtsRecipeTreeScreen(Minecraft mc) {
        if (mc == null) return null;
        if (com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController.get().isEnabled()) {
            com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController.get().setLocalCameraEnabled(false, false);
        }
        if (mc.currentScreen instanceof LiquidCommanderScreen) {
            LiquidCommanderScreen existing = (LiquidCommanderScreen) mc.currentScreen;
            existing.openCraftingSubTab("tree");
            return existing;
        }
        LiquidCommanderScreen screen = new LiquidCommanderScreen(LiquidCommanderScreen.Route.CRAFTING);
        screen.openCraftingSubTab("tree");
        mc.displayGuiScreen(screen);
        return screen;
    }

    @Override
    public List<String> handleTooltip(List<String> currenttip) {
        if (resolveMode) {
            currenttip.add("\u00a7a" + tr("gui.gtnhrts.nei_btn.select_title", "Select Recipe for RTS Tree"));
            if (!this.enabled) {
                currenttip.add("\u00a7c" + tr("gui.gtnhrts.nei_btn.select_mismatch", "Does not produce target item"));
            } else {
                currenttip.add("\u00a77" + tr("gui.gtnhrts.nei_btn.select_desc", "Click to use this recipe & return to RTS"));
            }
        } else {
            currenttip.add("\u00a7b" + tr("gui.gtnhrts.nei_btn.add_title", "Add to RTS Production Queue"));
            currenttip.add("\u00a77" + tr("gui.gtnhrts.nei_btn.add_desc",
                    com.gtnhrts.client.RtsI18n.zhEn(
                            RtsRecipeButtonHandler.ButtonPolicy.TOOLTIP_HINT_ZH,
                            RtsRecipeButtonHandler.ButtonPolicy.TOOLTIP_HINT_EN)));
        }
        return currenttip;
    }

    @Override
    public Map<String, String> handleHotkeys(int mousex, int mousey, Map<String, String> hotkeys) {
        return hotkeys;
    }

    @Override
    public void lastKeyTyped(char keyChar, int keyID) {}

    @Override
    public void drawItemOverlay() {}

    public static boolean isBlockRendererMultiblockHandler(IRecipeHandler handler) {
        if (handler == null) return false;
        Class<?> c = handler.getClass();
        while (c != null && c != Object.class) {
            String name = c.getName();
            if (name.contains("blockrenderer6343") && name.contains("MultiblockHandler")) {
                return true;
            }
            c = c.getSuperclass();
        }
        try {
            String overlay = handler.getOverlayIdentifier();
            if (overlay != null && overlay.contains("blockrenderer6343")) {
                return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean isDummyBlockRendererStack(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return true;
        return stack.hasTagCompound() && stack.getTagCompound().hasKey("BlockRenderer6343Recipe");
    }

    public static ItemStack extractPrimaryOutput(RecipeHandlerRef ref) {
        if (ref == null || ref.handler == null || isBlockRendererMultiblockHandler(ref.handler)) return null;
        try {
            // Bug #2: Chisel NEI RecipeHandlerChisel displays the whole carving group in getOtherStacks()
            // and stores the specifically looked-up variant's slot coordinates in CachedChiselRecipe.focus!
            ItemStack chiselFocused = tryExtractFocusedChiselOutput(ref);
            if (chiselFocused != null) {
                return chiselFocused;
            }
            GTRecipe gtRecipe = tryExtractGtRecipe(ref);
            boolean gtHasFluidOut = hasNonEmptyFluidOutput(gtRecipe);
            PositionedStack res = ref.handler.getResultStack(ref.recipeIndex);
            if (res != null && res.items != null) {
                for (ItemStack st : res.items) {
                    if (st != null && !isDummyBlockRendererStack(st)
                            && !(gtHasFluidOut && ItemKeyAdapter.isEmptyFluidContainer(st))) {
                        return st.copy();
                    }
                }
            }
            List<PositionedStack> others = ref.handler.getOtherStacks(ref.recipeIndex);
            if (others != null) {
                for (PositionedStack ps : others) {
                    if (ps != null && ps.items != null) {
                        for (ItemStack st : ps.items) {
                            if (st != null && !isDummyBlockRendererStack(st)
                                    && !(gtHasFluidOut && ItemKeyAdapter.isEmptyFluidContainer(st))) {
                                return st.copy();
                            }
                        }
                    }
                }
            }
            if (gtRecipe != null) {
                if (gtRecipe.mOutputs != null) {
                    for (ItemStack st : gtRecipe.mOutputs) {
                        if (st != null && !isDummyBlockRendererStack(st)
                                && !(gtHasFluidOut && ItemKeyAdapter.isEmptyFluidContainer(st))) {
                            return st.copy();
                        }
                    }
                }
                if (gtRecipe.mFluidOutputs != null) {
                    for (FluidStack fs : gtRecipe.mFluidOutputs) {
                        if (fs != null && fs.getFluid() != null) {
                            ItemStack disp = GTUtility.getFluidDisplayStack(fs, false);
                            if (disp != null) return disp.copy();
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean hasNonEmptyFluidOutput(GTRecipe gtRecipe) {
        if (gtRecipe == null || gtRecipe.mFluidOutputs == null) return false;
        for (FluidStack fs : gtRecipe.mFluidOutputs) {
            if (fs != null && fs.getFluid() != null && fs.amount > 0) return true;
        }
        return false;
    }

    public static List<ItemStack> extractAllOutputs(RecipeHandlerRef ref) {
        List<ItemStack> list = new ArrayList<>();
        if (ref == null || ref.handler == null || isBlockRendererMultiblockHandler(ref.handler)) return list;
        try {
            PositionedStack res = ref.handler.getResultStack(ref.recipeIndex);
            if (res != null && res.items != null) {
                for (ItemStack st : res.items) {
                    if (st != null && !isDummyBlockRendererStack(st)) list.add(st);
                }
            }
            List<PositionedStack> others = ref.handler.getOtherStacks(ref.recipeIndex);
            if (others != null) {
                for (PositionedStack ps : others) {
                    if (ps != null && ps.items != null) {
                        for (ItemStack st : ps.items) {
                            if (st != null && !isDummyBlockRendererStack(st)) {
                                list.add(st);
                            }
                        }
                    }
                }
            }
            // Direct GregTech NEI extraction: pull ALL solid mOutputs + fluid mFluidOutputs from GTRecipe!
            extractGtDefaultOutputs(ref, list, null);
        } catch (Throwable ignored) {}
        return list;
    }

    public static List<ItemKey> extractAllOutputFluidKeys(RecipeHandlerRef ref) {
        List<ItemKey> fluids = new ArrayList<>();
        if (ref == null || ref.handler == null || isBlockRendererMultiblockHandler(ref.handler)) return fluids;
        try {
            extractGtDefaultOutputs(ref, null, fluids);
        } catch (Throwable ignored) {}
        return fluids;
    }

    private static GTRecipe tryExtractGtRecipe(RecipeHandlerRef ref) {
        try {
            if (ref != null && ref.handler instanceof GTNEIDefaultHandler) {
                GTNEIDefaultHandler gtHandler = (GTNEIDefaultHandler) ref.handler;
                if (gtHandler.arecipes != null && ref.recipeIndex >= 0 && ref.recipeIndex < gtHandler.arecipes.size()) {
                    Object cached = gtHandler.arecipes.get(ref.recipeIndex);
                    if (cached instanceof GTNEIDefaultHandler.CachedDefaultRecipe) {
                        return ((GTNEIDefaultHandler.CachedDefaultRecipe) cached).mRecipe;
                    }
                }
            }
        } catch (LinkageError | RuntimeException ignored) {}
        return null;
    }

    private static void extractGtDefaultOutputs(RecipeHandlerRef ref,
                                                List<ItemStack> outStacks,
                                                List<ItemKey> outFluidKeys) {
        try {
            if (!(ref.handler instanceof GTNEIDefaultHandler)) return;
            GTNEIDefaultHandler gtHandler = (GTNEIDefaultHandler) ref.handler;
            if (gtHandler.arecipes == null || ref.recipeIndex < 0 || ref.recipeIndex >= gtHandler.arecipes.size()) {
                return;
            }
            Object cached = gtHandler.arecipes.get(ref.recipeIndex);
            if (!(cached instanceof GTNEIDefaultHandler.CachedDefaultRecipe)) return;
            GTNEIDefaultHandler.CachedDefaultRecipe cdr = (GTNEIDefaultHandler.CachedDefaultRecipe) cached;
            if (outStacks != null && cdr.mOutputs != null) {
                for (PositionedStack ps : cdr.mOutputs) {
                    if (ps != null && ps.items != null) {
                        for (ItemStack st : ps.items) {
                            if (st != null && !isDummyBlockRendererStack(st)) {
                                outStacks.add(st);
                            }
                        }
                    }
                }
            }
            GTRecipe gtRecipe = cdr.mRecipe;
            if (gtRecipe == null) return;
            if (outStacks != null && gtRecipe.mOutputs != null) {
                for (ItemStack st : gtRecipe.mOutputs) {
                    if (st != null && !isDummyBlockRendererStack(st)) {
                        outStacks.add(st);
                    }
                }
            }
            if (gtRecipe.mFluidOutputs != null) {
                for (FluidStack fs : gtRecipe.mFluidOutputs) {
                    if (fs == null || fs.getFluid() == null) continue;
                    if (outFluidKeys != null) {
                        ItemKey fk = ItemKeyAdapter.fromFluid(fs);
                        if (fk != null) outFluidKeys.add(fk);
                    }
                    if (outStacks != null) {
                        ItemStack disp = GTUtility.getFluidDisplayStack(fs, false);
                        if (disp != null) outStacks.add(disp);
                    }
                }
            }
        } catch (LinkageError | RuntimeException ignored) {}
    }

    private static ItemStack tryExtractFocusedChiselOutput(RecipeHandlerRef ref) {
        if (ref == null || ref.handler == null) return null;
        String cls = ref.handler.getClass().getName();
        if (!cls.contains("RecipeHandlerChisel")) return null;
        try {
            if (!(ref.handler instanceof codechicken.nei.recipe.TemplateRecipeHandler)) return null;
            codechicken.nei.recipe.TemplateRecipeHandler trh = (codechicken.nei.recipe.TemplateRecipeHandler) ref.handler;
            if (trh.arecipes == null || ref.recipeIndex < 0 || ref.recipeIndex >= trh.arecipes.size()) return null;
            Object cached = trh.arecipes.get(ref.recipeIndex);
            if (cached == null) return null;
            java.lang.reflect.Field fFocus = cached.getClass().getField("focus");
            Object focusObj = fFocus.get(cached);
            if (focusObj instanceof java.awt.Point) {
                java.awt.Point pt = (java.awt.Point) focusObj;
                List<PositionedStack> others = ref.handler.getOtherStacks(ref.recipeIndex);
                if (others != null) {
                    for (PositionedStack ps : others) {
                        if (ps == null || ps.items == null || ps.items.length == 0) continue;
                        if (Math.abs(ps.relx - (pt.x + 1)) <= 2 && Math.abs(ps.rely - (pt.y + 1)) <= 2) {
                            ItemStack st = ps.item != null ? ps.item : ps.items[0];
                            if (st != null && !isDummyBlockRendererStack(st)) {
                                return st.copy();
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    public static String resolveMachineId(IRecipeHandler handler) {
        if (handler == null || isBlockRendererMultiblockHandler(handler)) return "";
        String handlerCls = handler.getClass().getName();
        if (handlerCls.contains("RecipeHandlerChisel")
                || handlerCls.toLowerCase(java.util.Locale.ROOT).contains(".chisel.")) {
            return "chisel:chisel";
        }
        if (handler instanceof FurnaceRecipeHandler) {
            return "vanilla:furnace";
        }
        if (handler instanceof ShapedRecipeHandler || handler instanceof ShapelessRecipeHandler) {
            return "vanilla:crafting_table";
        }
        try {
            if (handler instanceof GTNEIDefaultHandler) {
                RecipeMap<?> map = ((GTNEIDefaultHandler) handler).getRecipeMap();
                if (map != null && map.unlocalizedName != null && !map.unlocalizedName.isEmpty()) {
                    return map.unlocalizedName;
                }
            }
        } catch (LinkageError | RuntimeException ignored) {}
        String overlay = handler.getOverlayIdentifier();
        if ("crafting".equals(overlay)) return "vanilla:crafting_table";
        if ("smelting".equals(overlay)) return "vanilla:furnace";
        if ("cokeoven".equalsIgnoreCase(overlay)
                || handler.getClass().getName().toLowerCase(java.util.Locale.ROOT).contains("cokeoven")) {
            return "railcraft:coke_oven";
        }
        return handler.getHandlerId();
    }

    private static String tr(String key, String fallback) {
        return StatCollector.canTranslate(key) ? StatCollector.translateToLocal(key) : fallback;
    }
}
