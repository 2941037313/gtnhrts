package com.gtnhrts.compat.nei;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.GtOutputBatch;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.world.EnderIoMachine;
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
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.util.StatCollector;
import net.minecraftforge.fluids.FluidStack;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 星号预览或查看合成树，加号入队或开工。在合成树选配方模式下显示勾号。
 */
public final class RtsRecipeButton extends GuiRecipeButton {
    private static final int BUTTON_ID_OFFSET = 320;
    private final boolean resolveMode;
    final boolean preview;
    private final ItemKey resolveTarget;
    private boolean resolveMismatch;
    private RtsRecipeButtonHandler.Controls controls;
    private RecipeButtonLayout.Point local;

    RtsRecipeButton place(RtsRecipeButtonHandler.Controls controls) {
        this.controls = controls;
        local = controls.position(preview);
        xPosition = local.x();
        yPosition = local.y();
        return this;
    }

    public RtsRecipeButton(RecipeHandlerRef handlerRef, int x, int y, boolean resolveMode) {
        this(handlerRef, x, y, resolveMode, null, false);
    }

    RtsRecipeButton(RecipeHandlerRef handlerRef, int x, int y, ItemKey target) {
        this(handlerRef, x, y, true, target, false);
    }

    static RtsRecipeButton star(RecipeHandlerRef ref, int x, int y) {
        return new RtsRecipeButton(ref, x, y, false, null, true);
    }

    private RtsRecipeButton(RecipeHandlerRef handlerRef, int x, int y, boolean resolveMode, ItemKey target, boolean preview) {
        super(handlerRef, x, y, BUTTON_ID_OFFSET + 2 * handlerRef.recipeIndex + (preview ? 1 : 0), "");
        this.preview = preview;
        this.resolveMode = resolveMode;
        this.resolveTarget = target;
    }

    void markResolveMismatch() {
        resolveMismatch = true;
        enabled = false;
    }

    @Override
    public void drawButton(Minecraft mc, int mouseX, int mouseY) {
        if (resolveMismatch) enabled = false;
        updatePosition();
        displayString = "";
        super.drawButton(mc, mouseX, mouseY);
    }

    void updatePosition() {
        if (controls == null) return;
        // NEI adds the widget origin for drawing and subtracts it afterwards. Apply
        // only the local delta so subsequent hover and click tests see the same bounds.
        var next = controls.position(preview);
        visible = next != null;
        if (!visible) return;
        xPosition += next.x() - local.x();
        yPosition += next.y() - local.y();
        local = next;
    }

    @Override
    protected void drawContent(Minecraft mc, int mouseX, int mouseY, boolean mouseOver) {
        // Keep NEI's 12px hit target. An extra, subpixel copy blurs the pixel outline.
        var icon = resolveMode ? RtsIcons.Icon.CHECK : preview ? RtsIcons.Icon.STAR : RtsIcons.Icon.PLUS;
        int ink = !enabled ? 0x88999999 : resolveMode ? (mouseOver ? 0xff9bffb0 : 0xff39d766)
                : preview ? (mouseOver ? 0xffffed99 : 0xffffc43d) : (mouseOver ? 0xff9ceaff : 0xff409cff);
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_TEXTURE_BIT | GL11.GL_CURRENT_BIT);
        try {
            double cx = xPosition + width * .5, cy = yPosition + height * .5;
            int size = Math.max(1, Math.min(width, height));
            RtsIcons.draw(icon, cx, cy, size, ink);
        } finally {
            GL11.glPopAttrib();
        }
    }

    @Override
    public boolean mousePressed(Minecraft mc, int mouseX, int mouseY) {
        if (resolveMismatch) enabled = false;
        return super.mousePressed(mc, mouseX, mouseY);
    }

    public boolean rightClick(int x, int y) {
        return rightClick(x, y, handlerRef);
    }

    public boolean rightClick(int x, int y, RecipeHandlerRef visibleCard) {
        if (resolveMode || !visible || !enabled || !RtsRecipeButtonHandler.ButtonPolicy.isInsideBounds(
                x, y, xPosition, yPosition, width, height)) return false;
        // Use the recipe owning the clicked widget, even if NEI reused a button from another tab.
        activate(true, visibleCard != null && visibleCard.handler != null ? visibleCard : handlerRef);
        return true;
    }

    @Override
    public void mouseReleased(int mouseX, int mouseY) {
        if (resolveMismatch) enabled = false;
        if (!this.enabled || !this.visible || handlerRef == null || handlerRef.handler == null) return;
        if (!RtsRecipeButtonHandler.ButtonPolicy.isInsideBounds(
                mouseX, mouseY, this.xPosition, this.yPosition, this.width, this.height)) {
            return;
        }

        activate(false, handlerRef);
    }

    private void activate(boolean right, RecipeHandlerRef handlerRef) {
        String machineId = resolveMachineId(handlerRef.handler);
        Minecraft mc = Minecraft.getMinecraft();

        ItemKey cardOutKey = resolveMode ? null : queriedProduct(mc.currentScreen, handlerRef);
        ItemStack outStack = cardOutKey == null ? extractPrimaryOutput(handlerRef) : ItemKeyAdapter.toStack(cardOutKey);
        if (cardOutKey == null && outStack != null) cardOutKey = ItemKeyAdapter.fromRecipeOrNeiStack(outStack);
        if (cardOutKey == null) {
            List<ItemKey> flOuts = extractAllOutputFluidKeys(handlerRef);
            if (!flOuts.isEmpty()) {
                cardOutKey = flOuts.get(0);
            }
        }
        if ("tconstruct:smeltery".equals(machineId) && cardOutKey != null && cardOutKey.isFluid()) {
            cardOutKey = ItemKey.smelteryFluid(cardOutKey.getFluidName(), cardOutKey.displayName);
        }

        if (resolveMode) {
            ItemKey pending = resolveTarget != null ? resolveTarget : ProductionQueue.get().getPendingResolutionKey();
            if (!ProductionQueue.get().canResolve(pending)) {
                MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("这次选择已结束", "Selection ended"),
                        RtsI18n.zhEn("请回到合成树重新选择。", "Select a step in the crafting tree again."), "warn");
                return;
            }
            // NEI 把同名流体放在同一页，但普通储罐和匠魂炉缸不能相互供料。
            if ((pending.isFluid() || pending.isSmelteryFluid())
                    && pending.isSmelteryFluid() != "tconstruct:smeltery".equals(machineId)) {
                MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("流体来源不匹配", "Wrong fluid source"),
                        pending.isSmelteryFluid()
                                ? RtsI18n.zhEn("请选匠魂冶炼炉的熔化或合金配方", "Choose a smeltery melting or alloy recipe")
                                : RtsI18n.zhEn("这一步需要能从储罐取用的流体", "This step requires fluid from storage"), "warn");
                return;
            }
            String pinForPending = selectPin(handlerRef, machineId, pending, cardOutKey, true);
            if (pinForPending == null) return;
            String pinForCard = (cardOutKey != null && !cardOutKey.equals(pending)
                    && ItemKeyAdapter.MatchLogic.matchesRecipeOutput(cardOutKey, pending))
                    ? resolvePinSpec(handlerRef, machineId, cardOutKey, pending)
                    : null;
            var order = ProductionQueue.get().pendingOrder();
            var draft = ProductionQueue.get().pendingDraft();
            var original = mc.currentScreen instanceof codechicken.nei.recipe.GuiRecipe<?> gui
                    && gui.getFirstScreen() instanceof LiquidCommanderScreen screen ? screen : null;
            if (order != null && TaskManager.get().isExecutingEntry(order)) {
                ProductionQueue.get().clearPendingResolution();
                MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("订单已开工", "Order started"),
                        RtsI18n.zhEn("本次选择未改变正在执行的做法", "Kept the recipe already running"), "warn");
                return;
            }
            var result = ProductionQueue.get().pinRecipeResolution(pending, cardOutKey, pinForPending, pinForCard);
            if (result == ProductionQueue.TreeSelection.SAVE_FAILED)
                MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("样板保存失败", "Pattern not saved"),
                        RtsI18n.zhEn("已换做法，请检查存档", "Method changed. Check world storage."), "warn");
            ProductionQueue.get().clearPendingResolution();
            returnToTree(mc, original, order, draft, pending);
            return;
        }

        if (cardOutKey == null) return;
        if (outStack == null) {
            outStack = ItemKeyAdapter.toStack(cardOutKey);
        }
        String pin = selectPin(handlerRef, machineId, cardOutKey, null, preview && right);
        if (pin == null) return;
        if (!preview) RecipeButtonOrder.order(cardOutKey, outStack, pin, right);
        else if (right) RecipeButtonOrder.showTree(cardOutKey, outStack, pin);
        else RecipeButtonOrder.preview(cardOutKey, outStack, pin);
    }

    static void returnToTree(Minecraft mc, LiquidCommanderScreen original, ProductionQueue.QueueEntry order,
                             ProductionQueue.QueueEntry draft, ItemKey pending) {
        if (original != null) {
            mc.displayGuiScreen(original);
            original.resumeRecipeChoice(order, pending);
            return;
        }
        var screen = openRtsRecipeTreeScreen(mc);
        if (draft != null) screen.openPatternTree(draft);
        else if (order != null) {
            int index = ProductionQueue.get().indexOfEntryId(order.entryId);
            if (index >= 0) {
                ProductionQueue.get().setSelectedIndex(index);
                screen.openSelectedOrderTree();
            } else screen.showTreeDiagnosis();
        }
        screen.resumeRecipeChoice(order, pending);
    }

    private static ItemKey queriedProduct(GuiScreen screen, RecipeHandlerRef handlerRef) {
        ItemKey item = NeiBridge.queriedProduct(screen);
        return item != null && RtsRecipeButtonHandler.recipeProduces(handlerRef, item) ? item : null;
    }

    /** 快捷键只认鼠标下的产物，不能把侧栏、原料或同页另一张配方误锁到本单。 */
    static boolean orderHoveredOutput(GuiScreen screen, ItemKey key, ItemStack stack) {
        if (!(screen instanceof codechicken.nei.recipe.GuiRecipe<?> gui)) return false;
        RecipeHandlerRef card = null;
        try {
            if (gui.getFocusedRecipe() == null) return false;
            // NEI 的 isMouseOver 只比较槽位相对坐标。用当前页各行的原始索引，避免按 RecipeId 重新搜索。
            IRecipeHandler handler = gui.getHandler();
            for (int index : gui.getRecipeIndices()) {
                var mouse = gui.getRecipeMousePosition(index);
                PositionedStack result = handler.getResultStack(index);
                boolean over = result != null && result.contains(mouse.x, mouse.y);
                if (!over) {
                    var others = handler.getOtherStacks(index);
                    over = others != null && others.stream().anyMatch(slot -> slot != null && slot.contains(mouse.x, mouse.y));
                }
                if (over) {
                    var hovered = RecipeHandlerRef.of(handler, index);
                    if (RtsRecipeButtonHandler.recipeProduces(hovered, key)) card = hovered;
                    break;
                }
            }
        } catch (RuntimeException | LinkageError e) {
            com.gtnhrts.GtnhRtsMod.LOG.debug("Could not read hovered NEI recipe for {}", key, e);
        }
        String machine = card == null ? "" : resolveMachineId(card.handler);
        if ("tconstruct:smeltery".equals(machine) && key.isFluid()) {
            key = ItemKey.smelteryFluid(key.getFluidName(), key.displayName);
        }
        String pin = selectPin(card, machine, key, null, false);
        if (pin != null) {
            int count = RecipeButtonOrder.quickCount(key, stack);
            if (count > 0) RecipeButtonOrder.quickCraft(key, stack, count, pin);
            else RecipeButtonOrder.preview(key, stack, pin);
        }
        return true;
    }

    public static void showOrderFailure(Minecraft mc) {
        var screen = openRtsRecipeTreeScreen(mc);
        if (screen != null) screen.showTreeDiagnosis();
    }

    public static LiquidCommanderScreen openRtsRecipeTreeScreen(Minecraft mc) {
        if (mc == null) return null;
        if (com.gtnhrts.building.topdown.client.controller.ClientRtsController.get().isEnabled()) {
            com.gtnhrts.building.topdown.client.controller.ClientRtsController.get().setLocalCameraEnabled(false, false);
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
                if (resolveTarget != null) {
                    boolean parent = resolveTarget.equals(ProductionQueue.get().pendingParent());
                    currenttip.add("\u00a7f" + (parent ? RtsI18n.zhEn("上一级 · ", "Parent · ")
                            : RtsI18n.zhEn("当前步骤 · ", "Step · ")) + resolveTarget.displayName);
                }
                currenttip.add("\u00a77" + tr("gui.gtnhrts.nei_btn.select_desc", "Click to use this recipe & return to RTS"));
            }
        } else {
            String title = preview ? tr("gui.gtnhrts.nei_btn.preview_title", "Crafting preview")
                    : tr("gui.gtnhrts.nei_btn.add_title", "Quick order");
            currenttip.add("\u00a7b" + title);
            String hint = preview ? tr("gui.gtnhrts.nei_btn.preview_desc", RtsRecipeButtonHandler.ButtonPolicy.PREVIEW_HINT_EN)
                    : tr("gui.gtnhrts.nei_btn.add_desc", RtsRecipeButtonHandler.ButtonPolicy.TOOLTIP_HINT_EN);
            for (String line : hint.split(" · ")) currenttip.add("\u00a77" + line);
        }
        if (resolveMode && resolveMachineId(handlerRef.handler).startsWith("unsupported:")) {
            currenttip.add("§c" + RtsI18n.zhEn("此炉型没有自动化执行器，请选原版熔炉或 GT 高炉。",
                    "No executor for this furnace. Choose a vanilla furnace or GT blast furnace."));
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
        String overlay = null;
        try {
            overlay = handler.getOverlayIdentifier();
            if (overlay != null && overlay.contains("blockrenderer6343")) {
                return true;
            }
        } catch (Throwable ignored) {}
        String mapName = null;
        try {
            if (handler instanceof GTNEIDefaultHandler) {
                RecipeMap<?> map = ((GTNEIDefaultHandler) handler).getRecipeMap();
                if (map != null) mapName = map.unlocalizedName;
            }
        } catch (LinkageError | RuntimeException ignored) {}
        String handlerId = null;
        try { handlerId = handler.getHandlerId(); } catch (Throwable ignored) {}
        String effMid = (mapName != null && !mapName.isEmpty()) ? mapName : handlerId;
        return PinnedRecipeSpec.isUnsupportedNonCraftingHandler(handler.getClass().getName(), overlay, effMid);
    }

    private static boolean isDummyBlockRendererStack(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return true;
        return stack.hasTagCompound() && stack.getTagCompound().hasKey("BlockRenderer6343Recipe");
    }

    public static ItemStack extractPrimaryOutput(RecipeHandlerRef ref) {
        if (ref == null || ref.handler == null || isBlockRendererMultiblockHandler(ref.handler)) return null;
        try {
            // Bug #2：凿子（Chisel）的 NEI RecipeHandlerChisel 会在 getOtherStacks() 中展示整个雕琢组，
            // 而把玩家当前查询的具体变体槽位坐标保存在 CachedChiselRecipe.focus 中！
            ItemStack chiselFocused = tryExtractFocusedChiselOutput(ref);
            if (chiselFocused != null) {
                return chiselFocused;
            }
            GTRecipe gtRecipe = tryExtractGtRecipe(ref);
            boolean gtHasFluidOut = hasNonEmptyFluidOutput(gtRecipe);
            PositionedStack res = ref.handler.getResultStack(ref.recipeIndex);
            FluidStack tankRes = extractFluidFromPositionedStack(res);
            if (tankRes != null && tankRes.getFluid() != null) {
                try {
                    ItemStack disp = GTUtility.getFluidDisplayStack(tankRes, false);
                    if (disp != null) return disp.copy();
                } catch (Throwable ignored) {}
            }
            if (res != null && res.items != null) {
                for (ItemStack st : res.items) {
                    if (st != null && !isDummyBlockRendererStack(st)
                            && !(gtHasFluidOut && ItemKeyAdapter.isEmptyFluidContainer(st))) {
                        return st.copy();
                    }
                }
            }
            List<PositionedStack> others = otherOutputs(ref);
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
            FluidStack tankRes = extractFluidFromPositionedStack(res);
            if (tankRes != null && tankRes.getFluid() != null) {
                try {
                    ItemStack disp = GTUtility.getFluidDisplayStack(tankRes, false);
                    if (disp != null) list.add(disp.copy());
                } catch (Throwable ignored) {}
            }
            if (res != null && res.items != null) {
                for (ItemStack st : res.items) {
                    if (st != null && !isDummyBlockRendererStack(st)) list.add(st);
                }
            }
            List<PositionedStack> others = otherOutputs(ref);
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
            // 直接提取格雷科技 NEI 配方数据：从 GTRecipe 中完整读取全部固体产出 mOutputs 与流体产出 mFluidOutputs！
            extractGtDefaultOutputs(ref, list, null);
        } catch (Throwable ignored) {}
        return list;
    }

    public static List<ItemKey> extractAllOutputFluidKeys(RecipeHandlerRef ref) {
        List<ItemKey> fluids = new ArrayList<>();
        if (ref == null || ref.handler == null || isBlockRendererMultiblockHandler(ref.handler)) return fluids;
        try {
            extractGtDefaultOutputs(ref, null, fluids);
            PositionedStack res = ref.handler.getResultStack(ref.recipeIndex);
            appendFluidKeysFromPositionedStack(res, fluids);
            if (!(ref.handler instanceof GTNEIDefaultHandler)) {
                List<PositionedStack> others = otherOutputs(ref);
                if (others != null) {
                    for (PositionedStack ps : others) {
                        appendFluidKeysFromPositionedStack(ps, fluids);
                    }
                }
            }
        } catch (Throwable ignored) {}
        return fluids;
    }

    private static java.lang.reflect.Method mPositionedTankGetFluid;
    private static java.lang.reflect.Field fPositionedTankCachedFluid;
    private static boolean positionedTankReflectInit;

    private static FluidStack extractFluidFromPositionedStack(PositionedStack ps) {
        if (ps == null) return null;
        String clsName = ps.getClass().getName();
        if (clsName.contains("PositionedStack$Tank") || clsName.endsWith("$Tank")) {
            if (!positionedTankReflectInit) {
                positionedTankReflectInit = true;
                try {
                    Class<?> tankCls = Class.forName("codechicken.nei.PositionedStack$Tank");
                    mPositionedTankGetFluid = tankCls.getDeclaredMethod("getFluidStack");
                    mPositionedTankGetFluid.setAccessible(true);
                } catch (Throwable ignored) {}
                try {
                    Class<?> tankCls = Class.forName("codechicken.nei.PositionedStack$Tank");
                    fPositionedTankCachedFluid = tankCls.getDeclaredField("cachedFluidStack");
                    fPositionedTankCachedFluid.setAccessible(true);
                } catch (Throwable ignored) {}
            }
            try {
                if (mPositionedTankGetFluid != null) {
                    Object fs = mPositionedTankGetFluid.invoke(ps);
                    if (fs instanceof FluidStack && ((FluidStack) fs).getFluid() != null) {
                        return (FluidStack) fs;
                    }
                }
            } catch (Throwable ignored) {}
            try {
                if (fPositionedTankCachedFluid != null) {
                    Object fs = fPositionedTankCachedFluid.get(ps);
                    if (fs instanceof FluidStack && ((FluidStack) fs).getFluid() != null) {
                        return (FluidStack) fs;
                    }
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static void appendFluidKeysFromPositionedStack(PositionedStack ps, List<ItemKey> outFluids) {
        if (ps == null || outFluids == null) return;
        FluidStack tankFs = extractFluidFromPositionedStack(ps);
        if (tankFs != null && tankFs.getFluid() != null) {
            ItemKey fk = ItemKeyAdapter.fromFluid(tankFs);
            if (fk != null && !outFluids.contains(fk)) {
                outFluids.add(fk);
            }
        }
        if (ps.items != null) {
            for (ItemStack st : ps.items) {
                if (st == null || isDummyBlockRendererStack(st)) continue;
                FluidStack disp = ItemKeyAdapter.getDisplayFluid(st);
                if (disp != null && disp.getFluid() != null) {
                    ItemKey fk = ItemKeyAdapter.fromFluid(disp);
                    if (fk != null && !outFluids.contains(fk)) {
                        outFluids.add(fk);
                    }
                }
            }
        }
    }

    /**
     * 为玩家点击的具体 NEI 配方卡片解析精确的 {@link PinnedRecipeSpec}（machineId + recipeId + summaryHint + 聚焦具体输入签名），
     * 区分同一机器上的多张配方卡片并保留矿辞槽位中玩家当前选定的具体物品变体（FIX-068）。
     */
    public static String resolvePinSpec(RecipeHandlerRef ref,
                                        String machineId,
                                        ItemKey primaryTarget,
                                        ItemKey fallbackTarget) {
        // 收藏同步保留原选择，恢复配方后可继续使用。
        var match = matchCard(ref, machineId, primaryTarget, fallbackTarget);
        return match == null ? null : match.focusedPin();
    }

    record CardMatch(RecipeStep step, List<PinnedRecipeSpec.SlotInput> inputs) {
        String focusedPin() { return PinnedRecipeSpec.encodeWithFocusedInputs(step, inputs); }
    }

    private static String selectPin(RecipeHandlerRef ref, String machineId, ItemKey target, ItemKey fallback,
                                    boolean lockMaterials) {
        if (machineId.startsWith("unsupported:")) {
            MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("此炉型尚不支持自动合成", "Unsupported furnace"),
                    RtsI18n.zhEn("没有对应的执行器，请选原版熔炉、GT 砖高炉或工业高炉的配方。",
                            "No executor for this furnace. Choose a vanilla furnace or GT blast furnace card."), "warn");
            return null;
        }
        var match = matchCard(ref, machineId, target, fallback);
        if (match == null) {
            MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("无法使用这张配方", "Recipe unavailable"),
                    RtsI18n.zhEn("没有找到对应的配方，请换一张。", "No matching recipe found. Choose another card."), "warn");
            return null;
        }
        if (ProductionQueue.get().disabledRecipes().contains(match.step())) {
            MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("这张配方已停用", "Recipe disabled"),
                    RtsI18n.zhEn("可在合成树的“已停用的配方”中恢复。", "Restore it under Disabled recipes in the crafting tree."), "warn");
            return null;
        }
        String pin = lockMaterials ? match.focusedPin() : PinnedRecipeSpec.encodeIndexedChoice(match.step());
        if (pin == null) MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("无法固定这组选材", "Cannot pin these inputs"),
                RtsI18n.zhEn("请核对轮播原料和电路后重试。", "Check cycling ingredients and circuit settings."), "warn");
        return pin;
    }

    private static CardMatch matchCard(RecipeHandlerRef ref, String machineId, ItemKey primaryTarget, ItemKey fallbackTarget) {
        return matchCard(ref, machineId, primaryTarget, fallbackTarget, tryExtractGtRecipe(ref));
    }

    static CardMatch matchCard(RecipeHandlerRef ref, String machineId, ItemKey primaryTarget, ItemKey fallbackTarget,
                               GTRecipe gt) {
        if (ref == null || ref.handler == null || primaryTarget == null || machineId == null || machineId.isEmpty()) return null;
        try {
            if (!RtsRecipeButtonHandler.recipeProduces(ref, primaryTarget)) return null;
            if (gt != null && !gt.mEnabled) return null;
            int[] circuitHolder = new int[] { -1 };
            List<PinnedRecipeSpec.SlotInput> slotInputs = extractCardSlotInputs(ref, machineId, circuitHolder, gt);
            List<RecipeStep> candidates = collectCandidatesForPin(primaryTarget, fallbackTarget, machineId);
            // 对照卡片的实际产量。同一种原料和机器在换包后可能只剩下另一条收率不同的配方。
            java.util.Set<Integer> yields = new java.util.HashSet<>();
            if (gt != null) {
                var chances = GtOutputBatch.Chances.forRecipe(machineId, gt);
                if (gt.mOutputs != null) {
                    for (int i = 0; i < gt.mOutputs.length; i++) {
                        ItemStack stack = gt.mOutputs[i];
                        if (primaryTarget.isFluid() || primaryTarget.isSmelteryFluid()) {
                            addMatchingYield(yields, stack, primaryTarget);
                        } else if (ItemKeyAdapter.stackMatchesRecipeOutput(stack, primaryTarget)) {
                            var batch = GtOutputBatch.of(gt.mOutputs, chances.items(), i);
                            if (batch.first() == i && batch.amount() > 0) yields.add(batch.amount());
                        }
                    }
                }
                if (gt.mFluidOutputs != null) {
                    for (int i = 0; i < gt.mFluidOutputs.length; i++) {
                        FluidStack fluid = gt.mFluidOutputs[i];
                        if (fluid != null && ItemKeyAdapter.MatchLogic.matchesKey(ItemKeyAdapter.fromFluid(fluid), primaryTarget)) {
                            var batch = GtOutputBatch.ofFluid(gt.mFluidOutputs, chances.fluids(), i);
                            if (batch.first() == i && batch.amount() > 0) yields.add(batch.amount());
                        }
                    }
                }
                if (yields.isEmpty()) return null;
            } else {
                PositionedStack result = ref.handler.getResultStack(ref.recipeIndex);
                FluidStack tank = extractFluidFromPositionedStack(result);
                if (tank != null && (primaryTarget.isSmelteryFluid() || primaryTarget.isFluid())
                        && ItemKeyAdapter.MatchLogic.matchesKey(ItemKeyAdapter.fromFluid(tank), primaryTarget)) {
                    yields.add(tank.amount);
                } else if (result != null) {
                    addMatchingYield(yields, result.item, primaryTarget);
                    if ("vanilla:furnace".equals(machineId)) {
                        ItemKey actual = ItemKeyAdapter.fromStack(result.item);
                        candidates.removeIf(step -> !step.primaryOutput.equals(actual));
                    }
                }
            }
            if (!yields.isEmpty()) candidates.removeIf(step -> !yields.contains(step.primaryOutputCount));
            if (gt != null) {
                // 一张 GT 卡可能在多个槽位给出同名产物。先定位原卡和收取槽，保留该槽的各组可选输入。
                RecipeStep preferred = null;
                for (RecipeStep step : candidates) {
                    if (step.isProductOf(gt) && (step.primaryOutput.equals(primaryTarget)
                            || isBlast(machineId) && step.primaryOutput.equals(fallbackTarget))
                            && step.preferredOutputTo(preferred)) preferred = step;
                }
                if (preferred != null) {
                    RecipeStep output = preferred;
                    candidates.removeIf(step -> !step.isProductOf(gt) || !step.primaryOutput.equals(output.primaryOutput)
                            || step.primaryOutputSlotIndex != output.primaryOutputSlotIndex
                            || step.primaryOutputCount != output.primaryOutputCount || step.outputChance != output.outputChance);
                }
            }
            if (!candidates.isEmpty()) {
                RecipeStep best = PinnedRecipeSpec.findBestMatchingStep(
                        candidates, machineId, circuitHolder[0], slotInputs);
                if (best != null) return new CardMatch(best, slotInputs);
                // GT sometimes shows an extra heat/special slot. Only the exact underlying recipe
                // may supply missing material slots. Never guess between different fuels or circuits.
                if (gt != null && isBlast(machineId) && gt.mInputs != null) {
                    var actual = new ArrayList<PinnedRecipeSpec.SlotInput>();
                    for (var input : gt.mInputs) {
                        if (input == null || isIntegratedCircuitStack(input)) continue;
                        var key = ItemKeyAdapter.fromStack(input);
                        if (key == null) return null;
                        actual.add(PinnedRecipeSpec.SlotInput.single(key, Math.max(1, input.stackSize)));
                    }
                    if (gt.mFluidInputs != null) for (var fluid : gt.mFluidInputs) {
                        if (fluid != null) actual.add(PinnedRecipeSpec.SlotInput.single(ItemKeyAdapter.fromFluid(fluid), fluid.amount));
                    }
                    if (actual.size() == slotInputs.size()) return null;
                    best = PinnedRecipeSpec.findBestMatchingStep(candidates.stream().filter(step -> step.isProductOf(gt)).toList(),
                            machineId, circuitHolder[0], actual);
                    if (best != null) return new CardMatch(best, actual);
                }
            }
        } catch (RuntimeException | LinkageError e) {
            com.gtnhrts.GtnhRtsMod.LOG.debug("Could not resolve NEI recipe card for {}", primaryTarget, e);
        }
        return null;
    }

    private static void addMatchingYield(java.util.Set<Integer> yields, ItemStack stack, ItemKey target) {
        if (!ItemKeyAdapter.stackMatchesRecipeOutput(stack, target)) return;
        if (target.isFluid() || target.isSmelteryFluid()) {
            FluidStack display = ItemKeyAdapter.getDisplayFluid(stack);
            if (display != null) yields.add(display.amount);
            else {
                FluidStack contained = ItemKeyAdapter.getContainedFluid(stack);
                if (contained != null) yields.add(contained.amount * stack.stackSize);
            }
        } else {
            yields.add(stack.stackSize);
        }
    }

    private static List<RecipeStep> collectCandidatesForPin(ItemKey primaryTarget,
                                                            ItemKey fallbackTarget,
                                                            String machineId) {
        List<RecipeStep> combined = new ArrayList<>();
        ItemKey[] probes = {primaryTarget,
                !primaryTarget.equals(fallbackTarget) && ItemKeyAdapter.MatchLogic.matchesRecipeOutput(fallbackTarget, primaryTarget)
                        && fallbackTarget.isSmelteryFluid() == primaryTarget.isSmelteryFluid() ? fallbackTarget : null};
        for (ItemKey probe : probes) {
            if (probe == null) continue;
            List<RecipeStep> found = InGameRecipeSource.get().findRecipesProducing(probe);
            if (found == null || found.isEmpty()) continue;
            // 同一张工作台配方会展开为可重复用的工具和一次性工具等变体，recipeId 相同。
            // 必须让实际槽位和产量决定是哪种做法，不能只留下第一种。
            for (RecipeStep step : found) {
                if (step != null && machineId.equals(step.machineId)) combined.add(step);
            }
            if (!combined.isEmpty() && !isBlast(machineId) && !"vanilla:furnace".equals(machineId)) return combined;
        }
        return combined;
    }

    private static boolean isBlast(String machine) {
        return "gt.recipe.blastfurnace".equals(machine) || "gt.recipe.primitiveblastfurnace".equals(machine);
    }

    private static boolean isIntegratedCircuitStack(ItemStack st) {
        if (st == null || st.getItem() == null) return false;
        try {
            if (GTUtility.isAnyIntegratedCircuit(st)) return true;
        } catch (LinkageError | RuntimeException ignored) {}
        String reg = ItemKeyAdapter.getCachedRegistryId(st.getItem());
        return reg != null && reg.contains("integrated_circuit");
    }

    /** 部分机器会在实际原料后展示设备要求，不能把这些图标当作投料槽。 */
    private static List<PositionedStack> materialSlots(String machineId, List<PositionedStack> shown, GTRecipe gt) {
        if (shown == null || shown.isEmpty()) return List.of();
        if (gt != null && gt.mInputs != null) {
            // GT 的 neiItemInputsGetter 在 mInputs 后追加粒子束或专用仓的催化剂。
            // 这两个配方表的流体都从 mFluidInputs 单独读取，物品仍沿用玩家锁定的 NEI 选项。
            int extra = switch (machineId) {
                case "gt.recipe.beamcrafter" -> 2;
                case "gt.recipe.quantumforcesmelter" -> 1;
                default -> 0;
            };
            if (extra > 0) {
                int materials = 0;
                // 可选模组未加载时，mInputs 中可能留有空位，NEI 不绘制这些槽。
                for (ItemStack input : gt.mInputs) {
                    if (input != null && input.getItem() != null) materials++;
                }
                if (shown.size() >= materials + extra) return shown.subList(0, materials);
            }
        }
        if (EnderIoMachine.SAG.id.equals(machineId)) {
            // SAG 只有一个进料槽，后面轮播的是可选研磨球。
            return shown.subList(0, 1);
        }
        int n = shown.size();
        if (EnderIoMachine.SLICE.id.equals(machineId) && n > 2) {
            var axe = shown.get(n - 2);
            var shears = shown.get(n - 1);
            if (axe != null && axe.item != null && axe.item.getItem() == Items.iron_axe
                    && shears != null && shears.item != null && shears.item.getItem() == Items.shears) {
                return shown.subList(0, n - 2);
            }
        }
        return shown;
    }

    private static List<PinnedRecipeSpec.SlotInput> extractCardSlotInputs(RecipeHandlerRef ref,
                                                                          String machineId,
                                                                          int[] circuitOut,
                                                                          GTRecipe gtRecipe) {
        List<PinnedRecipeSpec.SlotInput> slots = new ArrayList<>();
        boolean isTinkers = machineId != null && machineId.startsWith("tconstruct:");
        // 工作台配方实际消耗电路。只有机器上的电路才指定模式。
        boolean workbench = "vanilla:crafting_table".equals(machineId);
        boolean cutter = "gt.recipe.cuttingsaw".equals(machineId);
        FluidStack cuttingFluid = null;
        List<FluidPortion> shownFluids = new ArrayList<>();

        if (gtRecipe != null) {
            if (gtRecipe.mInputs != null) {
                for (ItemStack st : gtRecipe.mInputs) {
                    if (st != null && isIntegratedCircuitStack(st)) {
                        circuitOut[0] = st.getItemDamage();
                    }
                }
            }
            for (ItemStack sp : extractGtSpecialStacks(gtRecipe.mSpecialItems)) {
                if (isIntegratedCircuitStack(sp)) {
                    circuitOut[0] = sp.getItemDamage();
                }
            }
        }

        List<PositionedStack> ingStacks = ref.handler.getIngredientStacks(ref.recipeIndex);
        if ("vanilla:furnace".equals(machineId)) {
            // SmeltingPair has one consumed input. Its other stack is rotating fuel.
            if (ingStacks == null || ingStacks.size() != 1) return List.of();
            ItemKey input = ItemKeyAdapter.fromStack(ingStacks.get(0).item);
            return input == null ? List.of() : List.of(PinnedRecipeSpec.SlotInput.single(input, 1));
        }
        if (ingStacks != null) {
            for (PositionedStack ps : materialSlots(machineId, ingStacks, gtRecipe)) {
                if (ps == null) continue;
                FluidStack tankFs = extractFluidFromPositionedStack(ps);
                if (gtRecipe != null && (cutter || gtRecipe.mAltFluidInputs != null)) {
                    // 只读当前的流体图标或槽，装了水的单元仍是物品输入。
                    FluidStack shown = ItemKeyAdapter.getDisplayFluid(ps.item);
                    if (shown == null) shown = tankFs;
                    if (shown != null && shown.getFluid() != null && shown.amount > 0) {
                        if (cutter) {
                            // 切割机单独合并切削液，变体的用量可能不同，也不一定在 mAltFluidInputs 中。
                            cuttingFluid = shown;
                        } else {
                            addFluidPortion(shownFluids, shown);
                        }
                        continue;
                    }
                }
                if (tankFs != null && tankFs.getFluid() != null && gtRecipe == null) {
                    ItemKey fk = isTinkers
                            ? ItemKeyAdapter.fromSmelteryFluid(tankFs)
                            : ItemKeyAdapter.fromFluid(tankFs);
                    if (fk != null) {
                        slots.add(PinnedRecipeSpec.SlotInput.single(fk, Math.max(1, tankFs.amount)));
                        continue;
                    }
                }
                if (ps.items == null || ps.items.length == 0) continue;
                List<ItemKey> alts = new ArrayList<>(ps.items.length + 1);
                int slotCount = 1;
                boolean sawCount = false;
                // [FIX-068]：优先置入 NEI 卡片当前实际展示/锁定的焦点物品 ps.item（如玩家按 U 查询 GT 铁粉用途时锁定的 GT 铁粉），
                // 防止被矿辞数组首项（如 EIO 铁粉）覆盖！
                if (ps.item != null && ps.item.getItem() != null
                        && !isDummyBlockRendererStack(ps.item)
                        && (workbench || !isIntegratedCircuitStack(ps.item))
                        && ItemKeyAdapter.getDisplayFluid(ps.item) == null) {
                    ItemKey focusedKey = ItemKeyAdapter.fromStack(ps.item);
                    if (focusedKey != null) {
                        // 匠魂会把多种等产量的矿石合成一张轮播卡。按当前显示的那一种选，避免多条路线同分。
                        if ("tconstruct:smeltery".equals(machineId) && ps.items.length > 1) {
                            slots.add(PinnedRecipeSpec.SlotInput.single(focusedKey, Math.max(1, ps.item.stackSize)));
                            continue;
                        }
                        alts.add(focusedKey);
                        if (ps.item.stackSize > 0) {
                            slotCount = ps.item.stackSize;
                            sawCount = true;
                        }
                    }
                }
                for (ItemStack st : ps.items) {
                    if (st == null || st.getItem() == null || isDummyBlockRendererStack(st)) continue;
                    if (!workbench && isIntegratedCircuitStack(st)) {
                        if (circuitOut[0] < 0) circuitOut[0] = st.getItemDamage();
                        continue;
                    }
                    FluidStack dispFl = ItemKeyAdapter.getDisplayFluid(st);
                    if (dispFl != null && dispFl.getFluid() != null) {
                        if (gtRecipe != null && gtRecipe.mFluidInputs != null && gtRecipe.mFluidInputs.length > 0) {
                            // GT 流体输入在下方按精确 mFluidInputs 毫桶数统一追加
                            continue;
                        }
                        ItemKey fk = isTinkers
                                ? ItemKeyAdapter.fromSmelteryFluid(dispFl)
                                : ItemKeyAdapter.fromFluid(dispFl);
                        if (fk != null && !alts.contains(fk)) {
                            alts.add(fk);
                            if (!sawCount && dispFl.amount > 0) {
                                slotCount = dispFl.amount;
                                sawCount = true;
                            }
                        }
                        continue;
                    }
                    ItemKey ik = ItemKeyAdapter.fromStack(st);
                    if (ik != null && !alts.contains(ik)) {
                        alts.add(ik);
                        if (!sawCount && st.stackSize > 0) {
                            slotCount = st.stackSize;
                            sawCount = true;
                        }
                    }
                }
                if (!alts.isEmpty()) {
                    slots.add(new PinnedRecipeSpec.SlotInput(alts, slotCount));
                }
            }
        }

        if (gtRecipe != null) {
            if (slots.isEmpty() && gtRecipe.mInputs != null) {
                for (ItemStack st : gtRecipe.mInputs) {
                    if (st == null || st.getItem() == null || isIntegratedCircuitStack(st)) continue;
                    ItemKey ik = ItemKeyAdapter.fromRecipeOrNeiStack(st);
                    if (ik != null) {
                        slots.add(PinnedRecipeSpec.SlotInput.single(ik, Math.max(1, st.stackSize)));
                    }
                }
            }
            for (ItemStack sp : extractGtSpecialStacks(gtRecipe.mSpecialItems)) {
                if (isIntegratedCircuitStack(sp)) continue;
                ItemKey ik = ItemKeyAdapter.fromRecipeOrNeiStack(sp);
                if (ik == null) continue;
                boolean already = false;
                for (PinnedRecipeSpec.SlotInput existing : slots) {
                    if (existing.alternatives.contains(ik)) {
                        already = true;
                        break;
                    }
                }
                if (!already) {
                    slots.add(PinnedRecipeSpec.SlotInput.single(ik, 1));
                }
            }
            if (cuttingFluid != null) {
                slots.add(PinnedRecipeSpec.SlotInput.single(ItemKeyAdapter.fromFluid(cuttingFluid), cuttingFluid.amount));
            } else if (gtRecipe.mFluidInputs != null) {
                List<List<FluidPortion>> inputs = new ArrayList<>();
                for (int i = 0; i < gtRecipe.mFluidInputs.length; i++) {
                    List<FluidPortion> choices = new ArrayList<>();
                    addFluidPortion(choices, gtRecipe.mFluidInputs[i]);
                    if (choices.isEmpty()) continue;
                    FluidStack[][] alts = gtRecipe.mAltFluidInputs;
                    if (!shownFluids.isEmpty() && alts != null && i < alts.length && alts[i] != null) {
                        for (FluidStack alt : alts[i]) addFluidPortion(choices, alt);
                    }
                    inputs.add(choices);
                }
                for (FluidPortion fluid : FluidPortion.resolve(inputs, shownFluids)) {
                    slots.add(PinnedRecipeSpec.SlotInput.single(fluid.key(), fluid.amount()));
                }
            }
        } else if (!workbench && circuitOut[0] < 0) {
            List<PositionedStack> others = otherOutputs(ref);
            if (others != null) {
                for (PositionedStack ps : others) {
                    if (ps == null || ps.items == null) continue;
                    for (ItemStack st : ps.items) {
                        if (st != null && isIntegratedCircuitStack(st)) {
                            circuitOut[0] = st.getItemDamage();
                            break;
                        }
                    }
                }
            }
        }
        return slots;
    }

    private static void addFluidPortion(List<FluidPortion> out, FluidStack fs) {
        if (fs == null || fs.amount <= 0) return;
        ItemKey key = ItemKeyAdapter.fromFluid(fs);
        if (key != null) out.add(new FluidPortion(key, fs.amount));
    }

    record FluidPortion(ItemKey key, int amount) {
        // NEI 的显示顺序可能不同。只接受流体、毫桶数都匹配且能唯一定位的槽。
        static List<FluidPortion> resolve(List<List<FluidPortion>> inputs, List<FluidPortion> shown) {
            List<FluidPortion> defaults = new ArrayList<>();
            for (List<FluidPortion> choices : inputs) defaults.add(choices.get(0));
            if (shown.size() != inputs.size()) return defaults;
            FluidPortion[] selected = new FluidPortion[inputs.size()];
            for (FluidPortion fluid : shown) {
                if (!fluid.key.isFluid() || fluid.amount <= 0) return defaults;
                int slot = -1;
                for (int i = 0; i < inputs.size(); i++) {
                    if (!inputs.get(i).contains(fluid)) continue;
                    if (slot >= 0) return defaults;
                    slot = i;
                }
                if (slot < 0 || selected[slot] != null) return defaults;
                selected[slot] = fluid;
            }
            return List.of(selected);
        }
    }

    private static List<ItemStack> extractGtSpecialStacks(Object special) {
        if (special == null) return java.util.Collections.emptyList();
        if (special instanceof ItemStack) {
            ItemStack st = (ItemStack) special;
            return st.getItem() != null
                    ? java.util.Collections.singletonList(st)
                    : java.util.Collections.emptyList();
        }
        if (special instanceof ItemStack[]) {
            List<ItemStack> out = new ArrayList<>();
            for (ItemStack st : (ItemStack[]) special) {
                if (st != null && st.getItem() != null) out.add(st);
            }
            return out;
        }
        if (special instanceof Iterable) {
            List<ItemStack> out = new ArrayList<>();
            for (Object o : (Iterable<?>) special) {
                if (o instanceof ItemStack && ((ItemStack) o).getItem() != null) {
                    out.add((ItemStack) o);
                }
            }
            return out;
        }
        return java.util.Collections.emptyList();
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

    private static List<PositionedStack> otherOutputs(RecipeHandlerRef ref) {
        return ref.handler instanceof FurnaceRecipeHandler ? List.of() : ref.handler.getOtherStacks(ref.recipeIndex);
    }

    public static String resolveMachineId(IRecipeHandler handler) {
        if (handler == null || isBlockRendererMultiblockHandler(handler)) return "";
        if (handler instanceof FurnaceRecipeHandler && !handler.getClass().getName().contains("BlastFurnace")) {
            return "vanilla:furnace";
        }
        if (handler instanceof ShapedRecipeHandler || handler instanceof ShapelessRecipeHandler) {
            return "vanilla:crafting_table";
        }
        try {
            if (handler instanceof GTNEIDefaultHandler) {
                RecipeMap<?> map = ((GTNEIDefaultHandler) handler).getRecipeMap();
                if (map != null && map.unlocalizedName != null && !map.unlocalizedName.isEmpty()) {
                    return PinnedRecipeSpec.executableMap(map.unlocalizedName);
                }
            }
        } catch (LinkageError | RuntimeException ignored) {}
        String overlay = null;
        try { overlay = handler.getOverlayIdentifier(); } catch (Throwable ignored) {}
        String handlerId = null;
        try { handlerId = handler.getHandlerId(); } catch (Throwable ignored) {}
        return PinnedRecipeSpec.resolveMachineIdFromNames(handler.getClass().getName(), overlay, handlerId);
    }

    private static String tr(String key, String fallback) {
        return StatCollector.canTranslate(key) ? StatCollector.translateToLocal(key) : fallback;
    }
}
