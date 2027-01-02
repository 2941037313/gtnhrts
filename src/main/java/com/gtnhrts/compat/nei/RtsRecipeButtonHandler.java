package com.gtnhrts.compat.nei;

import com.gtnhrts.compat.nei.RecipeButtonLayout.Rect;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionQueue;
import codechicken.nei.PositionedStack;
import codechicken.nei.Widget;
import codechicken.nei.recipe.GuiRecipe;
import codechicken.nei.recipe.GuiRecipeButton;
import codechicken.nei.recipe.GuiRecipeButton.UpdateRecipeButtonsEvent;
import codechicken.nei.recipe.GuiRecipeTab;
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
import java.util.ArrayList;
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

    /** 按钮点击范围与快捷合成数量。 */
    public static final class ButtonPolicy {
        public static final String TOOLTIP_HINT_ZH = "左键加入任务列表 · 右键立即下单";
        public static final String TOOLTIP_HINT_EN = "Left-click to add to tasks · Right-click to start";
        public static final String PREVIEW_HINT_EN =
                "Left-click for preview · Right-click for crafting tree";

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

    // RecipeWidget (2.8.178) only reflows buttons created at (0,0). Its right margin can
    // change after Post. Observe the native column after layout, without moving native buttons.
    static final class Controls {
        private final int width, height;
        private final List<GuiRecipeButton> nativeButtons;
        private final List<Rect> slots = new ArrayList<>();
        private final boolean single;
        private final GuiRecipeButton anchor;
        private int lastX, lastY;
        private List<RecipeButtonLayout.Point> positions;

        Controls(RecipeHandlerRef ref, int width, int height, List<GuiRecipeButton> buttons, boolean single) {
            this.width = width;
            this.height = height;
            this.single = single;
            nativeButtons = buttons.stream().filter(java.util.Objects::nonNull).toList();
            anchor = nativeButtons.stream().filter(b -> b.xPosition == 0 && b.yPosition == 0).findFirst().orElse(null);
            try {
                int shift = GuiRecipeTab.getHandlerInfo(ref.handler).getYShift();
                reserve(ref.handler.getResultStack(ref.recipeIndex), shift);
                var others = ref.handler.getOtherStacks(ref.recipeIndex);
                if (others != null) for (var slot : others) reserve(slot, shift);
                var inputs = ref.handler.getIngredientStacks(ref.recipeIndex);
                if (inputs != null) for (var slot : inputs) reserve(slot, shift);
            } catch (RuntimeException | LinkageError ignored) {
                // Some optional handlers do not expose stacks outside their own render pass.
            }
            layout();
        }

        private void reserve(PositionedStack stack, int shift) {
            if (stack != null) slots.add(new Rect(stack.relx - 1, stack.rely + shift - 1,
                    stack.width + 2, stack.height + 2));
        }

        private void layout() {
            if (anchor != null) {
                lastX = anchor.xPosition;
                lastY = anchor.yPosition;
            }
            var rects = nativeButtons.stream().map(b -> new Rect(b.xPosition, b.yPosition, b.width, b.height)).toList();
            // RecipePageManager can resize an overflowing widget after Post. The first
            // auto-placed button always starts six pixels above the new bottom edge.
            int cardHeight = anchor != null && lastY > 0 ? lastY + anchor.height + 6 : height;
            positions = RecipeButtonLayout.place(width, cardHeight, rects, slots, single);
        }

        RecipeButtonLayout.Point position(boolean star) {
            if (anchor != null && (anchor.xPosition != lastX || anchor.yPosition != lastY)) layout();
            return positions.isEmpty() ? null : positions.get(star ? 1 : 0);
        }
    }

    static void addControls(List<GuiRecipeButton> buttons, RecipeHandlerRef ref, int width, int height,
                            RtsRecipeButton selection) {
        var controls = new Controls(ref, width, height, buttons, selection != null);
        if (controls.position(false) == null) return;
        if (selection != null) buttons.add(selection.place(controls));
        else {
            buttons.add(new RtsRecipeButton(ref, 0, 0, false).place(controls));
            buttons.add(RtsRecipeButton.star(ref, 0, 0).place(controls));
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
        // 绝不在 BlockRenderer6343 的 3D 多方块结构预览标签页上注入按钮
        // （MultiblockHandler.onPostOverlay 会清空配方按钮，且其 getResultStack() 返回 DUMMY_STACK）。
        if (RtsRecipeButton.isBlockRendererMultiblockHandler(ref.handler)) {
            return;
        }

        boolean resolving = ProductionQueue.get().isResolvingRecipe();
        if (!resolving) {
            addControls(event.buttonList, ref, card.width, card.height, null);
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
                addControls(event.buttonList, ref, card.width, card.height, new RtsRecipeButton(ref, 0, 0, output));
                break;
            }
            case FALLBACK_TO_ADD_KEEP_PENDING:
            case KEEP_RESOLVE_DISABLED: {
                RtsRecipeButton btn = new RtsRecipeButton(ref, 0, 0, true);
                btn.markResolveMismatch();
                addControls(event.buttonList, ref, card.width, card.height, btn);
                break;
            }
            case CLEAR_AND_FALLBACK_TO_ADD: {
                ProductionQueue.get().clearPendingResolution();
                addControls(event.buttonList, ref, card.width, card.height, null);
                break;
            }
            case NORMAL_ADD:
            default: {
                addControls(event.buttonList, ref, card.width, card.height, null);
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
