package com.gtnhrts.compat.nei;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionQueue;
import codechicken.nei.Widget;
import codechicken.nei.recipe.GuiRecipe;
import codechicken.nei.recipe.GuiRecipeButton;
import codechicken.nei.recipe.GuiRecipeButton.UpdateRecipeButtonsEvent;
import codechicken.nei.recipe.GuiUsageRecipe;
import codechicken.nei.recipe.IRecipeHandler;
import codechicken.nei.recipe.RecipeHandlerRef;
import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.item.ItemStack;
import net.minecraftforge.client.event.GuiOpenEvent;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/**
 * 在 NEI 配方卡片旁加入预览星标和下单加号。从合成树进入选方时改为勾选当前做法。
 *
 * <p>此外，每当玩家离开 {@link GuiRecipe}（按 Esc、返回世界或切到非配方界面），或在 NEI 内跳转到
 * 完全无关且所有标签页均不产出待解析目标的物品时，自动清理过期的 {@link ProductionQueue#getPendingResolutionKey()}。</p>
 */
public final class RtsRecipeButtonHandler {
    private static final int MAX_RECIPES_TO_PROBE = 128;
    private static final int MAX_HANDLERS_TO_PROBE = 24;

    record ButtonPosition(int x, int y) {
        static ButtonPosition forCard(int width, int height, List<? extends GuiButton> buttons) {
            GuiButton top = null;
            for (GuiButton button : buttons) {
                if (button == null) continue;
                // NEI 2.8.178 在事件结束后统一排列 (0, 0) 的按钮，绘制和点击都使用排好后的位置。
                // 提前减去一行会把 R 放到 (0, -13)，盖在上一张配方上。
                if (button.xPosition == 0 && button.yPosition == 0) return new ButtonPosition(0, 0);
                // 旧版 NEI 已经排好了按钮。找最右列的顶端，避免混用不同列的坐标。
                if (top == null || button.xPosition > top.xPosition
                        || (button.xPosition == top.xPosition && button.yPosition < top.yPosition)) {
                    top = button;
                }
            }

            int w = GuiRecipeButton.BUTTON_WIDTH;
            int h = GuiRecipeButton.BUTTON_HEIGHT;
            int bottom = Math.max(0, height - h - 6);
            if (top == null) return new ButtonPosition(Math.max(0, Math.min(166, width) - w), bottom);
            if (top.yPosition >= h + 1) return new ButtonPosition(top.xPosition, top.yPosition - h - 1);
            for (int x = top.xPosition - w - 1; x >= 0; x -= w + 1) {
                int y = bottom;
                for (var button : buttons) {
                    if (button != null && Math.abs(button.xPosition - x) < w)
                        y = Math.min(y, button.yPosition - h - 1);
                }
                if (y >= 0) return new ButtonPosition(x, y);
            }
            return new ButtonPosition(0, 0);
        }
    }

    /** 按钮点击范围与快捷合成数量。 */
    public static final class ButtonPolicy {
        public static final String TOOLTIP_HINT_ZH = "左键加入队列 · 右键立即下单 · 每次 1 个 / 1,000 L";
        public static final String TOOLTIP_HINT_EN = "Left-click to queue · Right-click to start · 1 item / 1,000 L";
        public static final String PREVIEW_HINT_EN =
                "Left-click for preview · Ctrl + left-click for 1 stack / 16 buckets · Right-click for crafting tree";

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
                return maxStackSize > 0 ? maxStackSize : 64;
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

        public static int dragCount(boolean shift, boolean ctrl, int maxStackSize, boolean fluid) {
            if (fluid) return ctrl ? 64000 : shift ? 16000 : 1000;
            int stack = maxStackSize > 0 ? maxStackSize : 64;
            return ctrl ? stack : shift ? Math.min(stack, 16) : 1;
        }
    }

    static void addControls(List<GuiRecipeButton> buttons, RecipeHandlerRef ref, int width, int height, ButtonPosition plus) {
        buttons.add(new RtsRecipeButton(ref, plus.x(), plus.y(), false));
        var star = ButtonPosition.forCard(width, height, buttons);
        buttons.add(RtsRecipeButton.star(ref, star.x(), star.y()));
    }

    @SubscribeEvent
    public void onGuiOpen(GuiOpenEvent event) {
        if (event == null) return;
        boolean isRecipeGui = event.gui instanceof GuiRecipe;
        ProductionQueue.get().onGuiChanged(isRecipeGui);
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    public void onRecipeButtons(UpdateRecipeButtonsEvent.Post event) {
        RecipeCard card = CARD_READER.read(event);
        if (card == null) return;
        RecipeHandlerRef ref = card.handlerRef;
        if (ref == null) {
            for (GuiRecipeButton button : event.buttonList) {
                if (button != null && button.handlerRef != null) {
                    ref = button.handlerRef;
                    break;
                }
            }
        }
        if (ref == null || ref.handler == null) return;
        // 绝不在 BlockRenderer6343 的 3D 多方块结构预览标签页上注入按钮
        // （MultiblockHandler.onPostOverlay 会清空配方按钮，且其 getResultStack() 返回 DUMMY_STACK）。
        if (RtsRecipeButton.isBlockRendererMultiblockHandler(ref.handler)) {
            return;
        }

        ButtonPosition position = ButtonPosition.forCard(card.width, card.height, event.buttonList);
        int x = position.x();
        int y = position.y();

        boolean resolving = ProductionQueue.get().isResolvingRecipe();
        if (!resolving) {
            addControls(event.buttonList, ref, card.width, card.height, position);
            return;
        }

        ProductionQueue.get().markResolutionGuiOpened();
        ItemKey target = ProductionQueue.get().getPendingResolutionKey();
        ItemKey parent = ProductionQueue.get().pendingParent();
        boolean isUsageGui = event.gui instanceof GuiUsageRecipe;
        ItemKey output = recipeProduces(ref, target) ? target : recipeProduces(ref, parent) ? parent : null;
        boolean thisMatches = output != null;
        boolean handlerMatches = thisMatches || !isUsageGui
                && (handlerProducesTarget(ref.handler, target) || handlerProducesTarget(ref.handler, parent));
        boolean anyGuiMatches = handlerMatches || !isUsageGui
                && (anyHandlerInGuiProducesTarget(event.gui, ref.handler, target)
                    || anyHandlerInGuiProducesTarget(event.gui, ref.handler, parent));

        ProductionQueue.ResolutionPolicy.ButtonDecision decision =
                ProductionQueue.ResolutionPolicy.decideButtonMode(
                        true, isUsageGui, thisMatches, handlerMatches, anyGuiMatches);

        switch (decision) {
            case KEEP_RESOLVE_ENABLED: {
                event.buttonList.add(new RtsRecipeButton(ref, x, y, output));
                break;
            }
            case FALLBACK_TO_ADD_KEEP_PENDING:
            case KEEP_RESOLVE_DISABLED: {
                RtsRecipeButton btn = new RtsRecipeButton(ref, x, y, true);
                btn.markResolveMismatch();
                event.buttonList.add(btn);
                break;
            }
            case CLEAR_AND_FALLBACK_TO_ADD: {
                ProductionQueue.get().clearPendingResolution();
                addControls(event.buttonList, ref, card.width, card.height, position);
                break;
            }
            case NORMAL_ADD:
            default: {
                addControls(event.buttonList, ref, card.width, card.height, position);
                break;
            }
        }
    }

    private record RecipeCard(RecipeHandlerRef handlerRef, int width, int height) {}

    private interface CardReader {
        RecipeCard read(UpdateRecipeButtonsEvent.Post event);
    }

    private static final CardReader CARD_READER = createCardReader();

    private static CardReader createCardReader() {
        // NEI 2.8.101 把尺寸和配方引用放在 recipeWidget，2.8.171 直接放在事件上。
        final Field widgetField;
        try {
            widgetField = UpdateRecipeButtonsEvent.class.getField("recipeWidget");
        } catch (NoSuchFieldException newerNei) {
            return event -> new RecipeCard(event.handlerRef, event.width, event.height);
        }

        try {
            Method getHandlerRef = widgetField.getType().getMethod("getRecipeHandlerRef");
            return event -> {
                try {
                    Widget widget = (Widget) widgetField.get(event);
                    if (widget == null) return null;
                    return new RecipeCard((RecipeHandlerRef) getHandlerRef.invoke(widget), widget.w, widget.h);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("Cannot read NEI recipe widget", e);
                }
            };
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException("Cannot locate NEI recipe widget handler", e);
        }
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
