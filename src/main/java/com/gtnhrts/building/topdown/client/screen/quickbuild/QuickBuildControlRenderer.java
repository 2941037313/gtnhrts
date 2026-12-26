package com.gtnhrts.building.topdown.client.screen.quickbuild;

import com.gtnhrts.building.topdown.Config;
import com.gtnhrts.building.topdown.client.input.overlay.LegacyGuiGraphics;
import com.gtnhrts.building.topdown.client.screen.canvas.MinecraftUiCanvas;
import com.gtnhrts.building.topdown.client.screen.standalone.BuilderScreen;
import com.gtnhrts.building.topdown.client.util.RtsTextureRenderer;
import com.gtnhrts.building.topdown.client.widget.WindowButton;
import com.gtnhrts.ui.core.geometry.UiRect;
import com.gtnhrts.ui.core.quickbuild.QuickBuildUiControl;
import com.gtnhrts.ui.core.quickbuild.QuickBuildUiMode;
import com.gtnhrts.ui.core.quickbuild.QuickBuildUiShape;
import com.gtnhrts.ui.core.quickbuild.QuickBuildUiShapeOption;
import com.gtnhrts.ui.core.quickbuild.QuickBuildUiState;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.kit.animation.SystemUiClock;
import com.gtnhrts.ui.kit.animation.UiEasing;
import com.gtnhrts.ui.kit.animation.UiSelectionAnimationSet;
import com.gtnhrts.ui.kit.canvas.QuickBuildChromeRenderer;
import com.gtnhrts.ui.kit.layout.QuickBuildWindowLayout;
import com.gtnhrts.ui.kit.theme.QuickBuildStyle;
import net.minecraft.client.resources.I18n;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Quick Build 控件表面的 Minecraft 绘制适配器。
 *
 * <p>负责模式动画、形状/填充/连接控件、连锁滑杆文字和 Tooltip。控件实例、位置和输入
 * 捕获仍归 {@link QuickBuildControlSurface}；业务状态只读自 Core 快照。本类不创建控件、
 * 不提交 action，也不执行任何形状或世界副作用。</p>
 */
final class QuickBuildControlRenderer {
    private static final int TOOLTIP_CURSOR_OFFSET = 12;
    private final UiSelectionAnimationSet<QuickBuildUiMode> modeAnimations =
            new UiSelectionAnimationSet<>(SystemUiClock.INSTANCE,
                    Arrays.asList(QuickBuildUiMode.values()), 100L, UiEasing.EASE_OUT_CUBIC);

    void render(
            QuickBuildControlSurface controls,
            LegacyGuiGraphics graphics,
            MinecraftUiCanvas canvas,
            BuilderScreen screen,
            QuickBuildUiState state,
            QuickBuildWindowLayout.Geometry layout,
            int mouseX,
            int mouseY,
            float partialTick) {
        renderModeToggles(graphics, canvas, screen, state, layout, mouseX, mouseY);

        graphics.drawString(screen.font(),
                I18n.format("screen.rtsbuilding.quick_build.shape"),
                layout.sectionLabelX, layout.sectionTitleY,
                QuickBuildStyle.SECTION_TEXT.toArgb(), false);
        renderShapes(controls, graphics, state, layout, mouseX, mouseY, partialTick);

        graphics.drawString(screen.font(),
                I18n.format("screen.rtsbuilding.quick_build.fill"),
                layout.rightX, layout.sectionTitleY,
                QuickBuildStyle.SECTION_TEXT.toArgb(), false);
        if (state.chainMode()) {
            renderChainLimit(controls, graphics, screen, state, layout,
                    mouseX, mouseY, partialTick);
        } else {
            renderControls(controls, graphics, state, layout,
                    mouseX, mouseY, partialTick);
        }
    }

    void renderTooltip(
            QuickBuildControlSurface controls,
            LegacyGuiGraphics graphics,
            BuilderScreen screen,
            QuickBuildUiState state,
            int mouseX,
            int mouseY) {
        for (int i = 0; i < controls.shapeButtonCount() && i < state.shapes.size(); i++) {
            WindowButton button = controls.shapeButton(i);
            if (contains(button, QuickBuildWindowLayout.SHAPE_SLOT,
                    QuickBuildWindowLayout.SHAPE_SLOT, mouseX, mouseY)) {
                String label = I18n.format(
                        QuickBuildIconCatalog.tooltipKey(state.shapes.get(i).shape));
                int tooltipWidth = screen.font().getStringWidth(label) + 8;
                int tooltipHeight = screen.font().FONT_HEIGHT + 6;
                int tooltipX = Math.min(mouseX + TOOLTIP_CURSOR_OFFSET,
                        Math.max(0, screen.width - tooltipWidth - 2));
                int tooltipY = Math.min(mouseY - TOOLTIP_CURSOR_OFFSET,
                        Math.max(0, screen.height - tooltipHeight - 2));
                graphics.fill(tooltipX, tooltipY,
                        tooltipX + tooltipWidth, tooltipY + tooltipHeight,
                        QuickBuildStyle.TOOLTIP_BACKGROUND.toArgb());
                graphics.fill(tooltipX, tooltipY,
                        tooltipX + tooltipWidth, tooltipY + 1,
                        QuickBuildStyle.TOOLTIP_BORDER.toArgb());
                graphics.drawString(screen.font(), label,
                        tooltipX + 4, tooltipY + 3, QuickBuildStyle.TOOLTIP_TEXT.toArgb(), false);
                return;
            }
        }
    }

    private void renderModeToggles(
            LegacyGuiGraphics graphics,
            MinecraftUiCanvas canvas,
            BuilderScreen screen,
            QuickBuildUiState state,
            QuickBuildWindowLayout.Geometry layout,
            int mouseX,
            int mouseY) {
        renderModeToggle(graphics, canvas, screen, state,
                layout.buildMode, QuickBuildUiMode.BUILD,
                I18n.format("screen.rtsbuilding.quick_build.mode_build"),
                mouseX, mouseY);
        renderModeToggle(graphics, canvas, screen, state,
                layout.destroyMode, QuickBuildUiMode.DESTROY,
                I18n.format("screen.rtsbuilding.quick_build.mode_destroy"),
                mouseX, mouseY);
    }

    private void renderModeToggle(
            LegacyGuiGraphics graphics,
            MinecraftUiCanvas canvas,
            BuilderScreen screen,
            QuickBuildUiState state,
            UiRect area,
            QuickBuildUiMode mode,
            String label,
            int mouseX,
            int mouseY) {
        boolean enabled = mode != QuickBuildUiMode.DESTROY || state.destroyEnabled;
        boolean active = state.mode == mode && enabled;
        boolean hovered = area.contains(mouseX, mouseY);
        double strength = this.modeAnimations.value(
                mode, active, Config.isUiAnimationsEnabled());
        QuickBuildStyle.ModeVisual visual =
                QuickBuildStyle.mode(enabled, active, hovered);
        QuickBuildChromeRenderer.renderMode(canvas, area, visual, strength);
        int x = (int) area.getX();
        int y = (int) area.getY();
        int width = (int) area.getWidth();
        int height = (int) area.getHeight();
        int labelX = x + Math.max(
                QuickBuildWindowLayout.MODE_LABEL_MIN_INSET,
                (width - screen.font().getStringWidth(label)) / 2);
        int labelY = y + (height - screen.font().FONT_HEIGHT) / 2;
        graphics.drawString(screen.font(), label, labelX, labelY,
                visual.text.toArgb(), false);
    }

    private static void renderShapes(
            QuickBuildControlSurface controls,
            LegacyGuiGraphics graphics,
            QuickBuildUiState state,
            QuickBuildWindowLayout.Geometry layout,
            int mouseX,
            int mouseY,
            float partialTick) {
        var pal = CommanderSkin.palette();
        int sz = QuickBuildWindowLayout.SHAPE_SLOT;
        for (int i = 0; i < controls.shapeButtonCount(); i++) {
            int slotX = layout.shapeX(i);
            int slotY = layout.shapeY(i);
            QuickBuildUiShapeOption option = state.shapes.get(i);
            if (pal.isChamfer()) {
                boolean hovered = mouseX >= slotX && mouseX < slotX + sz && mouseY >= slotY && mouseY < slotY + sz;
                boolean selected = option.selected || (state.mode == QuickBuildUiMode.DESTROY
                        && option.shape == QuickBuildUiShape.CHAIN && state.chainMode());
                CommanderSkin.iconButton(pal, slotX, slotY, sz, sz, hovered && option.enabled, selected, option.enabled);
                int fg = !option.enabled ? pal.muted : (selected ? pal.accent : (hovered ? pal.ink : pal.muted));
                RtsIcons.draw(shapeIcon(option.shape), slotX + sz * 0.5, slotY + sz * 0.5, Math.max(12.0, sz * 0.68), fg);
                continue;
            }
            if (state.mode == QuickBuildUiMode.DESTROY
                    && option.shape == QuickBuildUiShape.CHAIN
                    && state.chainMode()) {
                graphics.fill(
                        slotX, slotY,
                        slotX + QuickBuildWindowLayout.SHAPE_SLOT,
                        slotY + QuickBuildWindowLayout.SHAPE_SLOT,
                        QuickBuildStyle.CHAIN_SELECTED_BORDER.toArgb());
                int inset = QuickBuildWindowLayout.SHAPE_SELECTED_INSET;
                graphics.fill(
                        slotX + inset, slotY + inset,
                        slotX + QuickBuildWindowLayout.SHAPE_SLOT - inset,
                        slotY + QuickBuildWindowLayout.SHAPE_SLOT - inset,
                        QuickBuildStyle.CHAIN_SELECTED_BACKGROUND.toArgb());
            }
            controls.shapeButton(i).render(graphics, mouseX, mouseY, partialTick);
        }
    }

    private static RtsIcons.Icon shapeIcon(QuickBuildUiShape shape) {
        if (shape == null) return RtsIcons.Icon.SHAPE_SINGLE;
        return switch (shape) {
            case LINE -> RtsIcons.Icon.SHAPE_LINE;
            case WALL -> RtsIcons.Icon.SHAPE_WALL;
            case SQUARE -> RtsIcons.Icon.SHAPE_SURFACE;
            case BOX -> RtsIcons.Icon.SHAPE_BOX;
            case CIRCLE -> RtsIcons.Icon.SHAPE_ROUND;
            case CYLINDER -> RtsIcons.Icon.SHAPE_CYLINDER;
            case BALL -> RtsIcons.Icon.SHAPE_BALL;
            case CHAIN -> RtsIcons.Icon.SHAPE_CHAIN;
            case BLOCK -> RtsIcons.Icon.SHAPE_SINGLE;
        };
    }

    private static void renderChainLimit(
            QuickBuildControlSurface controls,
            LegacyGuiGraphics graphics,
            BuilderScreen screen,
            QuickBuildUiState state,
            QuickBuildWindowLayout.Geometry layout,
            int mouseX,
            int mouseY,
            float partialTick) {
        graphics.drawString(screen.font(),
                I18n.format("screen.rtsbuilding.quick_build.chain_limit_label"),
                layout.rightX, layout.chainLabelY,
                QuickBuildStyle.SECTION_TEXT.toArgb(), false);
        controls.chainLimitSlider().render(graphics, mouseX, mouseY, partialTick);
        graphics.drawString(screen.font(), Integer.toString(state.chainLimit),
                layout.chainValueX(controls.chainLimitSlider().getWidth()),
                layout.chainSliderY + QuickBuildWindowLayout.CHAIN_VALUE_Y_OFFSET,
                QuickBuildStyle.VALUE_TEXT.toArgb(), false);
    }

    private static void renderControls(
            QuickBuildControlSurface controls,
            LegacyGuiGraphics graphics,
            QuickBuildUiState state,
            QuickBuildWindowLayout.Geometry layout,
            int mouseX,
            int mouseY,
            float partialTick) {
        List<QuickBuildUiControl> regular = controlsWithoutConnect(state);
        for (int i = 0; i < controls.controlButtonCount(); i++) {
            WindowButton button = controls.controlButton(i);
            QuickBuildUiControl control = regular.get(i);
            button.enabled = control.enabled;
            button.render(graphics, mouseX, mouseY, partialTick);
            renderControlIndicator(graphics, layout.rightX, layout.controlY(i),
                    control.selected, contains(button, QuickBuildWindowLayout.CONTROL_W,
                            QuickBuildWindowLayout.CONTROL_H, mouseX, mouseY));
        }
        WindowButton connectButton = controls.connectToggle();
        if (connectButton == null) {
            return;
        }
        QuickBuildUiControl connect = state.control(QuickBuildUiControl.Id.CONNECT);
        boolean selected = connect != null && connect.selected;
        boolean enabled = connect != null && connect.enabled;
        connectButton.enabled = enabled;
        connectButton.render(graphics, mouseX, mouseY, partialTick);
        renderControlIndicator(
                graphics, layout.rightX, layout.controlY(controls.controlButtonCount()),
                selected, contains(connectButton, QuickBuildWindowLayout.CONTROL_W,
                        QuickBuildWindowLayout.CONTROL_H, mouseX, mouseY));
    }

    private static void renderControlIndicator(
            LegacyGuiGraphics graphics,
            int rowX,
            int rowY,
            boolean selected,
            boolean hovered) {
        int vOffset = selected
                ? QuickBuildIconCatalog.MODE_STATE_H * 2
                : (hovered ? QuickBuildIconCatalog.MODE_STATE_H : 0);
        RtsTextureRenderer.drawTextureHighPrecision(
                graphics, QuickBuildIconCatalog.SELECTION_DOT,
                rowX + QuickBuildWindowLayout.CONTROL_ICON_INSET,
                rowY + QuickBuildWindowLayout.CONTROL_ICON_INSET,
                QuickBuildWindowLayout.CONTROL_ICON_SIZE,
                QuickBuildWindowLayout.CONTROL_ICON_SIZE,
                0, vOffset,
                QuickBuildIconCatalog.MODE_SHEET_W,
                QuickBuildIconCatalog.MODE_STATE_H,
                QuickBuildIconCatalog.MODE_SHEET_W,
                QuickBuildIconCatalog.MODE_SHEET_H,
                0, QuickBuildStyle.ICON_TINT.toArgb());
    }

    private static boolean contains(
            WindowButton button, int width, int height, int mouseX, int mouseY) {
        return mouseX >= button.getX() && mouseX < button.getX() + width
                && mouseY >= button.getY() && mouseY < button.getY() + height;
    }

    private static List<QuickBuildUiControl> controlsWithoutConnect(
            QuickBuildUiState state) {
        List<QuickBuildUiControl> result = new ArrayList<>();
        for (QuickBuildUiControl control : state.controls) {
            if (control.id != QuickBuildUiControl.Id.CONNECT) {
                result.add(control);
            }
        }
        return result;
    }
}
