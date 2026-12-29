package com.rtsforeman.legacy.building.topdown.client.screen.standalone;


import com.rtsforeman.legacy.building.topdown.client.record.CraftableEntry;
import com.rtsforeman.legacy.building.topdown.client.record.StorageEntry;
import com.rtsforeman.legacy.building.topdown.client.record.RecentEntry;
import com.rtsforeman.legacy.building.topdown.client.record.FluidEntry;
import com.rtsforeman.legacy.building.topdown.client.record.FunnelBufferEntry;
import com.rtsforeman.legacy.building.topdown.client.util.RtsCreativeItemCatalog;
import com.rtsforeman.legacy.building.topdown.client.screen.blueprint.*;
import com.rtsforeman.legacy.building.topdown.client.screen.layout.BottomPanelLayoutTypes;
import com.rtsforeman.legacy.building.topdown.client.screen.topbar.TopBarTypes;
import com.rtsforeman.legacy.ui.kit.theme.BottomPanelCraftDockStyle;
import com.rtsforeman.legacy.ui.kit.theme.RtsMainlineTheme;
import com.rtsforeman.legacy.ui.kit.theme.TooltipStyle;
import com.rtsforeman.legacy.building.topdown.client.screen.canvas.MinecraftUiCanvas;
import com.rtsforeman.legacy.ui.core.geometry.UiRect;
import com.rtsforeman.legacy.ui.kit.canvas.UiChromeRenderer;
import com.rtsforeman.legacy.building.topdown.client.input.overlay.LegacyGuiGraphics;
import com.rtsforeman.legacy.building.topdown.client.rendering.util.RtsGuiRenderState;
import net.minecraft.item.ItemStack;
import com.rtsforeman.legacy.building.topdown.platform.math.RayTraceResult;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.ChatComponentTranslation;

import java.util.List;

import static com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreenConstants.*;

/**
 * BuilderScreen 的RenderOwner职责所有者。
 *
 * <p>它只处理这一类完整职责，不拥有 Screen 生命周期，也不复制面板状态。</p>
 */
final class BuilderScreenRenderOwner {
    private static final long ENTER_ANIM_MS = 210L;
    private final BuilderScreen screen;
    private final long openedAtMs = System.currentTimeMillis();

    BuilderScreenRenderOwner(BuilderScreen screen) {
        this.screen = screen;
    }

    /**
         * 主渲染入口。在启用时应用固定 RTS GUI 缩放；
         * 重置悬停状态、绘制顶部栏背景，并按优先级顺序渲染所有面板与覆盖层：
         * 顶部栏、底部面板、快速建造、连锁提示、漏斗缓冲、任务/存储扫描弹窗、蓝图捕获/放置 HUD、
         * 悬浮提示、光标预览、受伤红屏闪烁及模态层（轮盘、设置菜单、指南、对话框）。
         */
        public void render(LegacyGuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
            try (RtsGuiRenderState.Scope ignored = RtsGuiRenderState.beginFrame()) {
                screen.lastMouseX = mouseX;
                screen.lastMouseY = mouseY;
                screen.guiScaleCoordinator.recordViewport();
                screen.resetHoverStates();
                if (screen.controller.isHomeSelectionMode()) {
                    screen.overlayRenderer.renderHomeSelectionOverlay(guiGraphics, mouseX, mouseY);
                    screen.overlayRenderer.renderDamageFlash(guiGraphics);
                    return;
                }
                screen.updateRangeCullingHover(mouseX, mouseY);
                if (BlueprintPanel.isCaptureModeActive()) {
                    RayTraceResult hit = screen.isWorldArea(mouseX, mouseY) ? screen.cursorPicker.pickBlockHit() : null;
                    BlueprintPanel.updateCaptureHover(
                            screen.isWorldArea(mouseX, mouseY) ? screen.cursorPicker.currentRayOrigin() : null,
                            screen.isWorldArea(mouseX, mouseY) ? screen.cursorPicker.computeCursorRayDirection() : null,
                            hit == null ? null : hit.getBlockPos());
                }
                // 现代高分屏 TRM-UI 3D 空间建造 HUD（1:1 对齐 Builder3DWorkspace，替代旧版 TopBar/Dock！）
                screen.builder3dHud.render(screen.getMinecraft(), screen.font(), mouseX, mouseY);

                // 在 3D 蓝图捕获期间触发保存/重命名时，保持蓝图命名弹窗正常可用
                screen.blueprintNameWindowPanel.syncWithBlueprintState();
                if (screen.blueprintNameWindowPanel.isOpen()) {
                    screen.blueprintNameWindowPanel.render(guiGraphics, mouseX, mouseY);
                }
                screen.overlayRenderer.renderDamageFlash(guiGraphics);

                // 进入 3D 空间建造模式时平滑播放 210ms TRM-UI 缓出（ease-out）过渡遮罩
                long elapsed = System.currentTimeMillis() - openedAtMs;
                if (elapsed >= 0L && elapsed < ENTER_ANIM_MS) {
                    float t = elapsed / (float) ENTER_ANIM_MS;
                    float inv = 1.0f - t;
                    int alpha = Math.max(0, Math.min(110, Math.round(inv * inv * 110.0f)));
                    if (alpha > 1) {
                        guiGraphics.fill(0, 0, screen.width, screen.height, (alpha << 24) | 0x0B1018);
                    }
                }
            }
        }

        /**
         * 在 NEI 面板绘制完毕后，通过 {@code GuiContainer.drawGuiContainerForegroundLayer} 渲染前景覆盖层
         * （停靠栏提示、浮动窗口浮层、光标预览、环形轮盘），同时保持 NEI 自身的物品悬停提示位于最顶层。
         */
        public void renderForegroundOverlays(LegacyGuiGraphics guiGraphics, int mouseX, int mouseY) {
            org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_LIGHTING);
            org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_DEPTH_TEST);
            org.lwjgl.opengl.GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
            // 由于前景层已平移至 (guiLeft, guiTop)，嵌入式停靠栏提示需传入相对该原点的局部坐标
            screen.unifiedDock.renderTooltips(mouseX - screen.centerLeftX(), mouseY - TOP_H);

            // 为光标预览和环形轮盘切回屏幕绝对坐标（此时 guiTop == 0）
            org.lwjgl.opengl.GL11.glPushMatrix();
            org.lwjgl.opengl.GL11.glTranslatef(-screen.centerLeftX(), 0.0F, 0.0F);
            try {
                if (screen.blueprintNameWindowPanel.isOpen()) {
                    screen.floatingWindowLayer.renderFloatingWindowOverlays(guiGraphics, mouseX, mouseY);
                }
                screen.renderHoveredItemTooltips(guiGraphics, mouseX, mouseY);
                if (screen.placementStateWheel.isOpen()) {
                    screen.overlayRenderer.updateNativeCursorVisibility(false);
                    screen.placementStateWheel.render(guiGraphics, screen.font(), mouseX, mouseY);
                } else if (screen.modeWheel.isOpen()) {
                    screen.overlayRenderer.updateNativeCursorVisibility(false);
                    screen.modeWheel.render(guiGraphics, screen.font(), mouseX, mouseY, screen.controller.getMode());
                }
            } finally {
                org.lwjgl.opengl.GL11.glPopMatrix();
            }
        }

    void resetHoverStates() {
            screen.shapeController.setShapeCursorY(screen.lastMouseY);
            screen.funnelBufferPanel.resetHoveredEntry();
            screen.bottomPanel.hoveredEntry = -1;
            screen.bottomPanel.hoveredRecentEntry = -1;
            screen.bottomPanel.hoveredFluidEntry = -1;
            screen.bottomPanel.hoveredCreativeEntry = -1;
            screen.bottomPanel.hoveredCraftableEntry = -1;
            screen.bottomPanel.hoveredToolSlot = -1;
            screen.bottomPanel.hoveredEmptyHandSlot = false;
            screen.bottomPanel.hoveredPinIndex = -1;
            screen.bottomPanel.hoveredGuiBindingSlot = -1;
            screen.bottomPanel.hoveredPinPageButton = false;
        }

    void renderHoveredItemTooltips(LegacyGuiGraphics g, int mouseX, int mouseY) {
            boolean modalOpen = screen.isMouseOverFloatingWindow(mouseX, mouseY);
            boolean placementSelectionActive = screen.controller.hasSelectedItem() || screen.controller.hasSelectedFluid();
            if (!modalOpen) {
                if (!placementSelectionActive
                        && screen.bottomPanel.hoveredCreativeEntry >= 0) {
                    RtsCreativeItemCatalog.CreativeEntry entry = screen.bottomPanel.getCreativeEntryForTooltip(screen.bottomPanel.hoveredCreativeEntry);
                    if (entry != null) {
                        screen.leftDockedTooltipRenderer.render(g, entry.stack());
                    }
                }
                if (!placementSelectionActive
                        && screen.bottomPanel.hoveredEntry >= 0
                        && screen.bottomPanel.hoveredEntry < screen.controller.getStorageEntries().size()) {
                    StorageEntry entry = screen.controller.getStorageEntries().get(screen.bottomPanel.hoveredEntry);
                    screen.leftDockedTooltipRenderer.render(g, entry.stack());
                }
                if (!placementSelectionActive
                        && screen.bottomPanel.hoveredRecentEntry >= 0
                        && screen.bottomPanel.hoveredRecentEntry < screen.controller.getRecentEntries().size()) {
                    RecentEntry entry = screen.controller.getRecentEntries().get(screen.bottomPanel.hoveredRecentEntry);
                    if (!com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(entry.preview())) {
                        screen.leftDockedTooltipRenderer.render(g, entry.preview());
                    } else {
                        screen.leftDockedTooltipRenderer.render(g, new ChatComponentText(entry.label()));
                    }
                }
                if (!placementSelectionActive
                        && screen.bottomPanel.hoveredFluidEntry >= 0
                        && screen.bottomPanel.hoveredFluidEntry < screen.controller.getFluidEntries().size()) {
                    FluidEntry fluid = screen.controller.getFluidEntries().get(screen.bottomPanel.hoveredFluidEntry);
                    if (!com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(fluid.preview())) {
                        screen.leftDockedTooltipRenderer.render(g, fluid.preview());
                    } else {
                        screen.leftDockedTooltipRenderer.render(g, new ChatComponentText(fluid.label()));
                    }
                }
                if (screen.bottomPanel.hoveredCraftableEntry >= 0 && screen.bottomPanel.hoveredCraftableEntry < screen.controller.getCraftableEntries().size()) {
                    CraftableEntry entry = screen.controller.getCraftableEntries().get(screen.bottomPanel.hoveredCraftableEntry);
                    screen.leftDockedTooltipRenderer.render(g, entry.stack());
                    String detail = entry.craftable()
                            ? screen.text("screen.rtsbuilding.tooltip.craft_choose")
                            : entry.missingSummary();
                    if (detail != null && !detail.trim().isEmpty()) {
                        screen.leftDockedTooltipRenderer.renderDetail(
                                g, detail, TooltipStyle.craftChoice(entry.craftable()));
                    }
                }
                if (screen.funnelBufferPanel.getHoveredEntry() >= 0 && screen.funnelBufferPanel.getHoveredEntry() < screen.controller.getFunnelBufferEntries().size()) {
                    FunnelBufferEntry entry = screen.controller.getFunnelBufferEntries().get(screen.funnelBufferPanel.getHoveredEntry());
                    screen.leftDockedTooltipRenderer.render(g, entry.stack());
                    screen.leftDockedTooltipRenderer.renderDetail(
                            g, screen.text("screen.rtsbuilding.tooltip.buffered", entry.count()),
                            TooltipStyle.COUNT);
                }
                if (screen.bottomPanel.hoveredGuiBindingSlot >= 0 && screen.bottomPanel.hoveredGuiBindingSlot < screen.controller.getGuiBindingCount()) {
                    String detail = screen.controller.hasGuiBinding(screen.bottomPanel.hoveredGuiBindingSlot)
                            ? screen.controller.getGuiBindingLabel(screen.bottomPanel.hoveredGuiBindingSlot)
                            : screen.text("screen.rtsbuilding.tooltip.gui_empty");
                    screen.leftDockedTooltipRenderer.render(g, new ChatComponentText(detail));
                    screen.leftDockedTooltipRenderer.renderDetail(
                            g,
                            screen.pendingGuiBindSlot == screen.bottomPanel.hoveredGuiBindingSlot
                                    ? screen.text("screen.rtsbuilding.tooltip.gui_cancel_bind")
                                    : (screen.controller.hasGuiBinding(screen.bottomPanel.hoveredGuiBindingSlot)
                                            ? screen.text("screen.rtsbuilding.tooltip.gui_bound")
                                            : screen.text("screen.rtsbuilding.tooltip.gui_unbound")),
                            TooltipStyle.DETAIL);
                }
                if (screen.bottomPanel.hoveredEmptyHandSlot) {
                    screen.leftDockedTooltipRenderer.render(
                            g, new ChatComponentTranslation("screen.rtsbuilding.tooltip.empty_hand"));
                    screen.leftDockedTooltipRenderer.renderDetail(
                            g, screen.text("screen.rtsbuilding.tooltip.empty_hand_detail"),
                            TooltipStyle.COUNT);
                }
                screen.overlayRenderer.updateNativeCursorVisibility(false);
                ItemStack cursorPreview = (screen.builder3dHud != null && screen.builder3dHud.isPlacementPreviewAllowed())
                        ? screen.resolveCursorPreview()
                        : null;
                if (!com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(cursorPreview)
                        && !screen.isSearchFocused()
                        && screen.isWorldArea(mouseX, mouseY)
                        && !screen.isMouseOverFloatingWindow(mouseX, mouseY)) {
                    g.renderItem(cursorPreview, mouseX + 10, mouseY + 10);
                }
            } else {
                screen.overlayRenderer.updateNativeCursorVisibility(false);
            }
        }

    void renderTopGuideHint(LegacyGuiGraphics g, List<TopBarTypes.TopBarButtonLayout> topButtons) {
            screen.guidePanel.renderTopHint(g, topButtons);
        }

    void drawGuiBindCursor(LegacyGuiGraphics g, int mouseX, int mouseY) {
            int x = mouseX + 8;
            int y = mouseY + 8;
            UiChromeRenderer.frame(
                    new MinecraftUiCanvas(g, screen.font(), screen),
                    new UiRect(x, y, CRAFT_DOCK_SLOT_SIZE, CRAFT_DOCK_SLOT_SIZE),
                    1.0D,
                    BottomPanelCraftDockStyle.SLOT_PENDING,
                    BottomPanelCraftDockStyle.BIND_CURSOR_BORDER_LIGHT,
                    BottomPanelCraftDockStyle.SLOT_BORDER_DARK);
            int textX = x + (CRAFT_DOCK_SLOT_SIZE - screen.font().getStringWidth("+")) / 2;
            g.drawString(screen.font(), "+", textX, y + 1,
                    BottomPanelCraftDockStyle.TEXT.toArgb(), false);
        }

}
