package com.gtnhrts.compat.nei;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.gui.ClickReceipts;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.RecipeStep;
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
 * 在已打开的合成站/工作台 GUI 上直接调用 GTNH 2.9.0 NEI 原生配方填充处理器
 * （特别是匠魂的 {@code CraftingStationOverlayHandler} 或 NEI 默认的 {@code DefaultOverlayHandler}），
 * 一次调用可能发出多次点击，必须等整组回执并在调用处复查实际网格。
 */
public final class NeiCraftingOverlayHelper {
    private static final String DEFAULT_OVERLAY = "codechicken.nei.recipe.DefaultOverlayHandler";

    private NeiCraftingOverlayHelper() {}

    /**
     * 纯 Java 无头可测试的 NEI PositionedStack 一对一匹配、有序坐标加分
     * 以及类继承链 {@code offsetx}/{@code offsety} 快照恢复策略（零 Minecraft 导入）。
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
         * 使用严格的一对一 {@code boolean[] usedPs} 分配以及有序网格坐标 {@code (relx - 25) / 18, (rely - 6) / 18} 加分项，
         * 对 NEI 配方的 {@code PositionedStack} 列表与 {@code expectedGrid} 进行匹配打分。
         * 若槽位数量不一致或不存在完整的一对一匹配，则返回 {@code -1}。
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
            // 先匹配精确/窄范围的 IngredientSpec，再匹配宽泛的矿辞项，防止通配槽位抢走特定原料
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
     * 尝试通过 NEI 原生 {@code transferRecipe} 填充当前打开的工作台 GUI 合成格。
     *
     * @return 成功转移的配方批次数（成功时 &gt; 0）；若 NEI 填充不可用或未匹配到该配方则返回 0
     *         （调用方随后应回退到带校验的逐槽位手动填充）。
     */
    public static int tryFillViaNei(Minecraft mc, RecipeStep recipe, int desiredBatches) {
        if (mc == null || mc.thePlayer == null || recipe == null || desiredBatches <= 0) return 0;
        if (recipe.isMachineRecipe() || recipe.craftingGrid.isEmpty()) return 0;

        GuiContainer gui = HeadlessContainerHelper.getActiveHeadlessGui();
        if (gui == null && mc.currentScreen instanceof GuiContainer) {
            gui = (GuiContainer) mc.currentScreen;
        }
        if (gui == null || gui.inventorySlots == null || mc.thePlayer.openContainer != gui.inventorySlots
                || gui.inventorySlots.windowId <= 0 || mc.thePlayer.inventory.getItemStack() != null
                || HeadlessContainerHelper.isPlayerOwnedWindow(mc)) return 0;
        var window = gui.inventorySlots;
        int number = window.windowId;
        // 绝不将 0 槽位的虚拟占位容器 RtsGuiDummyContainer 传给 NEI！
        if (gui.inventorySlots.inventorySlots == null || gui.inventorySlots.inventorySlots.size() < 10) {
            return 0;
        }
        if (gui.mc == null) {
            gui.mc = mc;
        }
        ItemStack targetStack = ItemKeyAdapter.toStack(recipe.primaryOutput);
        if (targetStack == null) return 0;

        try {
            // 1. 获取适配当前 GUI 的最佳 NEI 覆盖填充处理器（打开匠魂合成站时优先选用 CraftingStationOverlayHandler！）
            Object overlayHandler = resolveOverlayHandler(gui);
            if (overlayHandler == null) return 0;

            // 后台打开的工作台可能未执行 initGui。NEI 默认处理器（包括匠魂子类）
            // 清空合成格时就要通过该 GUI 的管理器点击。发送前可安全改用逐格填料。
            if (Class.forName(DEFAULT_OVERLAY).isInstance(overlayHandler)) {
                Class<?> managerClass = Class.forName("codechicken.nei.guihook.GuiContainerManager");
                if (!hasClickManager(managerClass, GuiContainer.class, gui)) {
                    GtnhRtsMod.LOG.debug("[NeiCraftingOverlay] No click manager for {}, using slot clicks",
                            gui.getClass().getSimpleName());
                    return 0;
                }
            }

            // 2. 查询针对该产出物品的 NEI 实时合成处理器列表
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

            // Bug #11：根据当前实际合成格 0 号槽位的坐标动态反推 (offsetx, offsety)，
            // 使带有相邻箱子侧边栏（整体右移 +116px）的匠魂合成站也能精确映射槽位，
            // 并在 `finally` 块中无条件恢复原始偏移量，绝不污染全局共享的 RecipeInfo 处理器实例！
            OverlayMatchPolicy.OffsetSnapshot savedOffsets = syncOverlayOffsets(overlayHandler, gui);
            Boolean prevBogo = HeadlessContainerHelper.setBogoCanTakeStack(true);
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
                    // 仅限标准工作台有序/无序合成处理器
                    if (!hName.contains("Shaped") && !hName.contains("Shapeless") && !hName.contains("Crafting")) {
                        continue;
                    }
                    int count = ((Number) numRecipesM.invoke(h)).intValue();
                    for (int r = 0; r < count; r++) {
                        Object resPs = getResultM.invoke(h, r);
                        if (resPs == null) continue;
                        ItemStack resStack = (ItemStack) itemField.get(resPs);
                        if (resStack == null || resStack.stackSize != recipe.primaryOutputCount
                                || !ItemKeyAdapter.stackMatches(resStack, recipe.primaryOutput)) continue;

                        // 确认 NEI 自身能在玩家背包或相邻匠魂箱子中集齐该配方下标所需的全部原料！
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
                if (mc.thePlayer.openContainer != window || gui.inventorySlots != window || window.windowId != number
                        || mc.thePlayer.inventory.getItemStack() != null || !ClickReceipts.dispatching()) return 0;
                List<ItemStack> before = new ArrayList<>(window.inventorySlots.size());
                for (Object obj : window.inventorySlots) {
                    if (!(obj instanceof net.minecraft.inventory.Slot slot)) return 0;
                    before.add(ItemStack.copyItemStack(slot.getStack()));
                }
                var receipts = ClickReceipts.live();
                receipts.beginOverlay(mc.getNetHandler(), window, number);
                int transferred;
                boolean sent;
                try {
                    transferred = ((Number) transferM.invoke(overlayHandler, gui, bestHandler, bestIndex, mult)).intValue();
                } catch (Throwable failure) {
                    // The handler can throw *after* filling a slot, including via a custom packet.
                    GtnhRtsMod.LOG.warn("[NeiCraftingOverlay] Transfer failed for {}", recipe.recipeId, failure);
                    throw new ClickReceipts.Hold("NEI 填格发送状态不明，请核对背包和合成格");
                } finally {
                    sent = receipts.endOverlay();
                }
                if (mc.thePlayer.openContainer != window || gui.inventorySlots != window || window.windowId != number
                        || mc.thePlayer.inventory.getItemStack() != null || transferred < 0
                        || (sent && transferred == 0)) {
                    throw new ClickReceipts.Hold("NEI 填格后窗口、光标或移动数量异常，请核对合成格");
                }
                if (transferred == 0) {
                    // Even without a vanilla packet, a custom handler could have changed a slot.
                    if (window.inventorySlots.size() != before.size())
                        throw new ClickReceipts.Hold("NEI 填格后槽位发生变化，请核对合成格");
                    for (int i = 0; i < before.size(); i++) {
                        if (!ItemStack.areItemStacksEqual(before.get(i), window.getSlot(i).getStack()))
                            throw new ClickReceipts.Hold("NEI 未报告数量但物品已移动，请核对合成格");
                    }
                }
                // Native packets may not update the local grid immediately. Do not also enqueue manual filling.
                return transferred;
            } finally {
                if (savedOffsets != null) {
                    savedOffsets.restore();
                }
                if (swappedScreen) {
                    mc.currentScreen = prevScreen;
                }
                if (prevBogo != null && !prevBogo) {
                    HeadlessContainerHelper.setBogoCanTakeStack(false);
                }
            }
        } catch (ClickReceipts.Hold hold) {
            throw hold;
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
                // NEI 工作台配方 PositionedStack 左上角首格的相对坐标为 relx=25, rely=6
                return OverlayMatchPolicy.applyOffsets(overlayHandler, minX - 25, minY - 6);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    static <G> boolean hasClickManager(Class<?> managerClass, Class<G> guiClass, G gui) throws ReflectiveOperationException {
        // 必须与 FastTransferManager.clickSlot 一样按目标 GUI 查询。无参重载指向前台指挥官窗口。
        Object manager = managerClass.getMethod("getManager", guiClass).invoke(null, gui);
        return manager != null && managerClass.getField("window").get(manager) == gui;
    }

    private static Object resolveOverlayHandler(GuiContainer gui) {
        // 优先向 NEI 的 RecipeInfo 注册表查询当前 GUI 精确注册的专属填充器（兼容匠魂、无尽贪婪等）
        try {
            Class<?> recipeInfoCls = Class.forName("codechicken.nei.recipe.RecipeInfo");
            Method getOverlayM = recipeInfoCls.getMethod("getOverlayHandler", GuiContainer.class, String.class);
            Object reg = getOverlayM.invoke(null, gui, "crafting");
            if (reg != null) {
                return reg;
            }
        } catch (Throwable ignored) {}

        try {
            // 当打开的是 CraftingStationContainer 时，优先使用匠魂的 CraftingStationOverlayHandler！
            if (gui.inventorySlots != null
                    && gui.inventorySlots.getClass().getName().contains("CraftingStationContainer")) {
                Class<?> tcOverlayCls = Class.forName("tconstruct.plugins.nei.CraftingStationOverlayHandler");
                return tcOverlayCls.getDeclaredConstructor().newInstance();
            }
        } catch (Throwable ignored) {}

        try {
            Class<?> defCls = Class.forName(DEFAULT_OVERLAY);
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
