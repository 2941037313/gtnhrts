package com.rtsbuilding.rtsbuilding.client.screen.standalone;


import com.rtsbuilding.rtsbuilding.client.record.CraftableEntry;
import com.rtsbuilding.rtsbuilding.client.record.StorageEntry;
import com.rtsbuilding.rtsbuilding.client.record.RecentEntry;
import com.rtsbuilding.rtsbuilding.client.record.FluidEntry;
import com.rtsbuilding.rtsbuilding.client.record.FunnelBufferEntry;
import com.rtsbuilding.rtsbuilding.client.util.RtsCreativeItemCatalog;
import com.rtsbuilding.rtsbuilding.client.screen.blueprint.*;
import com.rtsbuilding.rtsbuilding.client.screen.layout.BottomPanelLayoutTypes;
import com.rtsbuilding.rtsbuilding.client.screen.topbar.TopBarTypes;
import com.rtsbuilding.rtsbuilding.uikit.theme.BottomPanelCraftDockStyle;
import com.rtsbuilding.rtsbuilding.uikit.theme.RtsMainlineTheme;
import com.rtsbuilding.rtsbuilding.uikit.theme.TooltipStyle;
import com.rtsbuilding.rtsbuilding.client.screen.canvas.MinecraftUiCanvas;
import com.rtsbuilding.rtsbuilding.uicore.geometry.UiRect;
import com.rtsbuilding.rtsbuilding.uikit.canvas.UiChromeRenderer;
import com.rtsbuilding.rtsbuilding.client.input.overlay.LegacyGuiGraphics;
import com.rtsbuilding.rtsbuilding.client.rendering.util.RtsGuiRenderState;
import net.minecraft.item.ItemStack;
import com.rtsbuilding.rtsbuilding.platform.math.RayTraceResult;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.ChatComponentTranslation;

import java.util.List;

import static com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreenConstants.*;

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
         * Main render entry point. Uses fixed RTS GUI scaling when enabled.
         * Resets hover states, draws the top bar background, renders all panels and overlays
         * in priority order: top bar, bottom panel, quick-build, ultimine, funnel buffer,
         * quest/storage scan popups, blueprint capture/placement HUD,
         * tooltips, cursor preview, damage flash, and modal layers (wheel, gear, guide, dialogs).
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
                // Modern Hi-DPI TRM-UI 3D Spatial Builder HUD (1:1 Builder3DWorkspace, replaces legacy TopBar/Dock!)
                screen.builder3dHud.render(screen.getMinecraft(), screen.font(), mouseX, mouseY);

                // Keep Blueprint save/name dialogs functional when triggered during 3D Blueprint Capture
                screen.blueprintNameWindowPanel.syncWithBlueprintState();
                if (screen.blueprintNameWindowPanel.isOpen()) {
                    screen.blueprintNameWindowPanel.render(guiGraphics, mouseX, mouseY);
                }
                screen.overlayRenderer.renderDamageFlash(guiGraphics);

                // Smooth 210ms TRM-UI ease-out entry veil when entering 3D spatial builder mode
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
         * Renders foreground overlays (dock tooltips, floating window overlays, cursor preview, radial wheels)
         * from {@code GuiContainer.drawGuiContainerForegroundLayer} after NEI panels draw, while keeping
         * NEI's own hover tooltips on top.
         */
        public void renderForegroundOverlays(LegacyGuiGraphics guiGraphics, int mouseX, int mouseY) {
            org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_LIGHTING);
            org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_DEPTH_TEST);
            org.lwjgl.opengl.GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
            // Embedded dock tooltips expect coordinates relative to (guiLeft, guiTop) because foreground layer is translated
            screen.unifiedDock.renderTooltips(mouseX - screen.centerLeftX(), mouseY - TOP_H);

            // Switch back to screen coordinates for cursor preview and radial wheels (guiTop == 0)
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
                    if (!com.rtsbuilding.rtsbuilding.platform.storage.StackCompat.isEmpty(entry.preview())) {
                        screen.leftDockedTooltipRenderer.render(g, entry.preview());
                    } else {
                        screen.leftDockedTooltipRenderer.render(g, new ChatComponentText(entry.label()));
                    }
                }
                if (!placementSelectionActive
                        && screen.bottomPanel.hoveredFluidEntry >= 0
                        && screen.bottomPanel.hoveredFluidEntry < screen.controller.getFluidEntries().size()) {
                    FluidEntry fluid = screen.controller.getFluidEntries().get(screen.bottomPanel.hoveredFluidEntry);
                    if (!com.rtsbuilding.rtsbuilding.platform.storage.StackCompat.isEmpty(fluid.preview())) {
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
                if (!com.rtsbuilding.rtsbuilding.platform.storage.StackCompat.isEmpty(cursorPreview)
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
