package com.gtnhrts.nei;

import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.recipe.ProductionQueue;
import codechicken.nei.recipe.GuiRecipe;
import codechicken.nei.recipe.GuiRecipeButton;
import codechicken.nei.recipe.GuiRecipeButton.UpdateRecipeButtonsEvent;
import codechicken.nei.recipe.GuiUsageRecipe;
import codechicken.nei.recipe.IRecipeHandler;
import codechicken.nei.recipe.RecipeHandlerRef;
import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.item.ItemStack;
import net.minecraftforge.client.event.GuiOpenEvent;

import java.util.List;

/**
 * Injects {@link RtsRecipeButton} onto every GTNH 2.9.0 NEI recipe card without overlapping
 * NEI's built-in overlay (+), bookmark star, GTNH Planner's PlanButton, or NEI-RecipeTree buttons.
 *
 * <p>Also automatically clears stale {@link ProductionQueue#getPendingResolutionKey()} whenever the
 * player leaves {@link GuiRecipe} (Esc / world / non-recipe screen) or navigates inside NEI to a
 * completely unrelated item whose tabs produce zero copies of the pending resolution target.</p>
 */
public final class RtsRecipeButtonHandler {
    private static final int MAX_RECIPES_TO_PROBE = 128;
    private static final int MAX_HANDLERS_TO_PROBE = 24;

    /** Pure-Java headless-testable bounds &amp; quick-craft policy (zero MC/LWJGL/NEI class references). */
    public static final class ButtonPolicy {
        public static final String TOOLTIP_HINT_ZH =
                "左键: 选数进配方树 | Shift+左键: 立即合成1个 | Ctrl+左键: 立即合成1组";
        public static final String TOOLTIP_HINT_EN =
                "L-Click: Pick Qty & Tree | Shift+L: Craft 1 (1000L) | Ctrl+L: Craft Stack";

        private ButtonPolicy() {}

        public static boolean isInsideBounds(int mouseX, int mouseY, int btnX, int btnY, int btnW, int btnH) {
            return btnW > 0 && btnH > 0
                    && mouseX >= btnX && mouseY >= btnY
                    && mouseX < btnX + btnW && mouseY < btnY + btnH;
        }

        public static int quickCraftCount(boolean shiftDown, boolean ctrlDown, int maxStackSize, boolean isFluid) {
            if (isFluid) {
                if (ctrlDown) return 16000;
                if (shiftDown) return 1000;
                return 0;
            }
            if (ctrlDown) {
                return maxStackSize > 1 ? maxStackSize : 64;
            }
            if (shiftDown) {
                return 1;
            }
            return 0;
        }

        public static int quickCraftCount(boolean shiftDown, boolean ctrlDown, int maxStackSize) {
            return quickCraftCount(shiftDown, ctrlDown, maxStackSize, false);
        }

        public static int quickCraftCount(boolean shiftDown, boolean ctrlDown) {
            return quickCraftCount(shiftDown, ctrlDown, 64, false);
        }
    }

    @SubscribeEvent
    public void onGuiOpen(GuiOpenEvent event) {
        if (event == null) return;
        boolean isRecipeGui = event.gui instanceof GuiRecipe;
        ProductionQueue.get().onGuiChanged(isRecipeGui);
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    public void onRecipeButtons(UpdateRecipeButtonsEvent.Post event) {
        RecipeHandlerRef ref = resolveHandlerRef(event);
        if (ref == null || ref.handler == null) return;
        // Never inject [R]/[S] onto BlockRenderer6343 3D multiblock structure preview tabs
        // (MultiblockHandler.onPostOverlay clears recipe buttons and getResultStack() returns DUMMY_STACK).
        if (RtsRecipeButton.isBlockRendererMultiblockHandler(ref.handler)) {
            return;
        }

        int x = Math.min(166, event.width) - GuiRecipeButton.BUTTON_WIDTH;
        int y = event.height - GuiRecipeButton.BUTTON_HEIGHT - 5;
        if (!event.buttonList.isEmpty()) {
            int minY = Integer.MAX_VALUE;
            for (GuiRecipeButton b : event.buttonList) {
                x = b.xPosition;
                if (b.yPosition < minY) {
                    minY = b.yPosition;
                }
            }
            y = minY - GuiRecipeButton.BUTTON_HEIGHT - 1;
        }

        boolean resolving = ProductionQueue.get().isResolvingRecipe();
        if (!resolving) {
            event.buttonList.add(new RtsRecipeButton(ref, x, y, false));
            return;
        }

        ProductionQueue.get().markResolutionGuiOpened();
        ItemKey target = ProductionQueue.get().getPendingResolutionKey();
        boolean isUsageGui = event.gui instanceof GuiUsageRecipe;
        boolean thisMatches = recipeProduces(ref, target);
        boolean handlerMatches = thisMatches || (!isUsageGui && handlerProducesTarget(ref.handler, target));
        boolean anyGuiMatches = handlerMatches || (!isUsageGui && anyHandlerInGuiProducesTarget(event.gui, ref.handler, target));

        ProductionQueue.ResolutionPolicy.ButtonDecision decision =
                ProductionQueue.ResolutionPolicy.decideButtonMode(
                        true, isUsageGui, thisMatches, handlerMatches, anyGuiMatches);

        switch (decision) {
            case KEEP_RESOLVE_ENABLED: {
                event.buttonList.add(new RtsRecipeButton(ref, x, y, true));
                break;
            }
            case KEEP_RESOLVE_DISABLED: {
                RtsRecipeButton btn = new RtsRecipeButton(ref, x, y, true);
                btn.enabled = false;
                event.buttonList.add(btn);
                break;
            }
            case CLEAR_AND_FALLBACK_TO_ADD: {
                ProductionQueue.get().clearPendingResolution();
                event.buttonList.add(new RtsRecipeButton(ref, x, y, false));
                break;
            }
            case FALLBACK_TO_ADD_KEEP_PENDING:
            case NORMAL_ADD:
            default: {
                event.buttonList.add(new RtsRecipeButton(ref, x, y, false));
                break;
            }
        }
    }

    private static RecipeHandlerRef resolveHandlerRef(UpdateRecipeButtonsEvent.Post event) {
        try {
            if (event.handlerRef != null) return event.handlerRef;
        } catch (Throwable ignored) {}
        for (GuiRecipeButton b : event.buttonList) {
            if (b != null && b.handlerRef != null) return b.handlerRef;
        }
        return null;
    }

    private static boolean handlerProducesTarget(IRecipeHandler handler, ItemKey target) {
        if (handler == null || target == null || RtsRecipeButton.isBlockRendererMultiblockHandler(handler)) {
            return false;
        }
        try {
            int count = Math.min(handler.numRecipes(), MAX_RECIPES_TO_PROBE);
            for (int i = 0; i < count; i++) {
                if (recipeProduces(RecipeHandlerRef.of(handler, i), target)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean anyHandlerInGuiProducesTarget(GuiScreen gui, IRecipeHandler alreadyChecked, ItemKey target) {
        if (!(gui instanceof GuiRecipe) || target == null) return false;
        try {
            GuiRecipe<?> recipeGui = (GuiRecipe<?>) gui;
            if (recipeGui.currenthandlers == null || recipeGui.currenthandlers.isEmpty()) {
                return false;
            }
            int probed = 0;
            for (Object obj : recipeGui.currenthandlers) {
                if (!(obj instanceof IRecipeHandler)) continue;
                IRecipeHandler h = (IRecipeHandler) obj;
                if (h == alreadyChecked) continue;
                if (RtsRecipeButton.isBlockRendererMultiblockHandler(h)) continue;
                if (handlerProducesTarget(h, target)) {
                    return true;
                }
                if (++probed >= MAX_HANDLERS_TO_PROBE) break;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    public static boolean recipeProduces(RecipeHandlerRef ref, ItemKey target) {
        if (ref == null || target == null) return false;
        List<ItemStack> outputs = RtsRecipeButton.extractAllOutputs(ref);
        for (ItemStack st : outputs) {
            if (ItemKeyAdapter.stackMatchesRecipeOutput(st, target)) {
                return true;
            }
        }
        if (target.isFluid() || target.isSmelteryFluid()) {
            List<ItemKey> fluidKeys = RtsRecipeButton.extractAllOutputFluidKeys(ref);
            for (ItemKey fk : fluidKeys) {
                if (ItemKeyAdapter.MatchLogic.matchesKey(fk, target)) {
                    return true;
                }
            }
        }
        return false;
    }
}
