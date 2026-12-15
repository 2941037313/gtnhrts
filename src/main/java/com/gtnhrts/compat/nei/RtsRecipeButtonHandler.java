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
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.item.ItemStack;
import net.minecraftforge.client.event.GuiOpenEvent;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/**
 * 将 {@link RtsRecipeButton} 注入到每张 GTNH 2.9.0 NEI 配方卡片上，且绝不与
 * NEI 内置填充按钮 (+)、书签星标、GTNH Planner 的 PlanButton 或 NEI-RecipeTree 按钮重叠。
 *
 * <p>此外，每当玩家离开 {@link GuiRecipe}（按 Esc、返回世界或切到非配方界面），或在 NEI 内跳转到
 * 完全无关且所有标签页均不产出待解析目标的物品时，自动清理过期的 {@link ProductionQueue#getPendingResolutionKey()}。</p>
 */
public final class RtsRecipeButtonHandler {
    private static final int MAX_RECIPES_TO_PROBE = 128;
    private static final int MAX_HANDLERS_TO_PROBE = 24;

    /** 纯 Java 无头可测试的按钮坐标布局与快捷合成策略（零 MC/LWJGL/NEI 类引用）。 */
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

        /**
         * 判断点击 NEI 配方按钮时是否应当钉选当前页面配方：
         * 仅当玩家从 RTS「合成配方树」点击节点进入配方选择模式（{@code [S]} 按钮）且队列正处于待解析状态时才执行钉选；
         * 普通浏览 NEI 点击 {@code [R]} 下单一律以目标产物为准（绝不自动锁死当前页面配方或机器，保证规划器可全局择优）。
         */
        public static boolean shouldPinClickedNeiRecipe(boolean resolveMode, boolean resolvingInQueue) {
            return resolveMode && resolvingInQueue;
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
        // 绝不在 BlockRenderer6343 的 3D 多方块结构预览标签页上注入 [R]/[S] 按钮
        // （MultiblockHandler.onPostOverlay 会清空配方按钮，且其 getResultStack() 返回 DUMMY_STACK）。
        if (RtsRecipeButton.isBlockRendererMultiblockHandler(ref.handler)) {
            return;
        }

        int x = Math.min(166, card.width) - GuiRecipeButton.BUTTON_WIDTH;
        int y = card.height - GuiRecipeButton.BUTTON_HEIGHT - 5;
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
