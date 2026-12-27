package com.gtnhrts.building.topdown.client.screen.blueprint;

import com.gtnhrts.ui.core.blueprint.BlueprintUiState;
import com.gtnhrts.ui.core.geometry.UiRect;
import com.gtnhrts.ui.kit.layout.BlueprintWindowLayout;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;

import static com.gtnhrts.building.topdown.client.screen.blueprint.BlueprintPanelUi.text;

/**
 * 绘制蓝图命名、重命名和删除确认窗口的内容区，并对确认、取消按钮做命中分类。
 *
 * <p>窗口框架、标题栏和关闭行为由 {@link BlueprintNameWindowPanel} 管理；
 * 本类不再保留旧的全屏模态包装层。</p>
 */
final class BlueprintNameDialog {
    private BlueprintNameDialog() {
    }

    /** 直接消费 Core 快照，避免生产窗与离屏窗各自拼装一套字段。 */
    static void renderCoreContent(BlueprintWindowLayout.NameDialogGeometry layout, int y,
            int mouseX, int mouseY, BlueprintUiState state) {
        var p = CommanderSkin.palette();
        var font = RtsTrueTypeFont.regular(10);
        int left = layout.inputX;
        int top = y + BlueprintWindowLayout.NAME_SUMMARY_TOP;
        String summary;
        if (state.captureNameMode) {
            String size = state.captureSize.x + "×" + state.captureSize.y + "×" + state.captureSize.z;
            summary = text("screen.rtsbuilding.blueprints.capture_preview_summary", size, state.captureBlockCount);
        } else {
            summary = text("screen.rtsbuilding.blueprints.name_dialog_current", state.blueprintName);
        }
        font.draw(font.trimLabel(summary, layout.inputW), left, top, p.ink);

        var label = RtsTrueTypeFont.bold(9);
        label.draw(text("screen.rtsbuilding.blueprints.name_dialog_label"), left,
                layout.inputY - label.height() - 1, p.muted);
        int h = BlueprintWindowLayout.NAME_INPUT_H;
        CommanderSkin.inputBox(p, left, layout.inputY, layout.inputW, h, false, true);
        int padding = BlueprintWindowLayout.NAME_INPUT_TEXT_INSET;
        String value = state.nameDraft;
        int maxWidth = layout.inputW - 2 * padding - 2;
        // Names are edited at the end. Keep the caret and last typed characters visible.
        int start = (int) (font.computeVisibleSlice(value, value.length(), maxWidth) >>> 32);
        if (start < value.length() && Character.isLowSurrogate(value.charAt(start))) start++;
        String visible = value.substring(start);
        font.draw(visible, left + padding, layout.inputY + (h - font.height()) / 2, p.ink);
        LiquidGlassRenderer.drawRoundedRect(left + padding + font.width(visible) + 1, layout.inputY + 3,
                1, h - 6, 0, p.trmAccentText());
        drawActions(layout, mouseX, mouseY, false);
    }

    static void renderDeleteContent(int x, int y, int w, int h, int mouseX, int mouseY, String fileName) {
        var layout = BlueprintWindowLayout.nameDialog(x, y, w, h);
        var font = RtsTrueTypeFont.regular(10);
        var p = CommanderSkin.palette();
        int lineHeight = (int) Math.ceil(font.height()) + 1;
        int left = x + BlueprintWindowLayout.NAME_SUMMARY_TEXT_INSET;
        int top = y + BlueprintWindowLayout.NAME_SUMMARY_TOP;
        int lines = Math.max(1, (layout.buttonY - top - 4) / lineHeight);
        String message = text("screen.rtsbuilding.blueprints.delete_confirm_message", fileName);
        var wrapped = font.wrap(message, w - 2 * BlueprintWindowLayout.NAME_SUMMARY_TEXT_INSET - 18, lines);
        top += Math.max(0, layout.buttonY - top - wrapped.size() * lineHeight - 4) / 2;
        RtsIcons.draw(RtsIcons.Icon.WARNING, left + 6, top + font.height() / 2, 12, p.trmDanger());
        for (String line : wrapped) {
            font.draw(line, left + 18, top, p.ink);
            top += lineHeight;
        }
        drawActions(layout, mouseX, mouseY, true);
    }

    private static void drawActions(BlueprintWindowLayout.NameDialogGeometry layout, int mouseX, int mouseY, boolean delete) {
        var p = CommanderSkin.palette();
        int y = layout.buttonY, h = BlueprintWindowLayout.NAME_BUTTON_H;
        int confirmW = BlueprintWindowLayout.NAME_CONFIRM_W, cancelW = BlueprintWindowLayout.NAME_CANCEL_W;
        boolean confirmHover = UiRect.contains(layout.confirmX, y, confirmW, h, mouseX, mouseY);
        if (delete) {
            LiquidGlassRenderer.drawRoundedRect(layout.confirmX, y, confirmW, h, 4,
                    confirmHover ? p.trmDanger() : p.trmDangerFill());
        } else CommanderSkin.primary(p, layout.confirmX, y, confirmW, h, confirmHover);
        var font = RtsTrueTypeFont.bold(9);
        String confirm = text(delete ? "screen.rtsbuilding.blueprints.delete" : "screen.rtsbuilding.blueprints.name_dialog_confirm");
        CommanderSkin.centeredLabel(font, delete ? RtsIcons.Icon.TRASH : RtsIcons.Icon.CHECK, confirm,
                layout.confirmX + confirmW * .5, y + h * .5, confirmW - 4, delete ? 0xFFFFFFFF : CommanderSkin.buttonInk(true));
        CommanderSkin.outline(p, layout.cancelX, y, cancelW, h,
                UiRect.contains(layout.cancelX, y, cancelW, h, mouseX, mouseY));
        CommanderSkin.centeredLabel(font, null, text("screen.rtsbuilding.blueprints.name_dialog_cancel"),
                layout.cancelX + cancelW * .5, y + h * .5, cancelW - 4, CommanderSkin.buttonInk(true));
    }

    static ClickResult clickContent(double mouseX, double mouseY, int x, int y, int w, int h) {
        BlueprintWindowLayout.NameDialogGeometry layout = BlueprintWindowLayout.nameDialog(x, y, w, h);
        if (UiRect.contains(layout.confirmX, layout.buttonY,
                BlueprintWindowLayout.NAME_CONFIRM_W, BlueprintWindowLayout.NAME_BUTTON_H,
                mouseX, mouseY)) {
            return ClickResult.CONFIRM;
        }
        if (UiRect.contains(layout.cancelX, layout.buttonY,
                BlueprintWindowLayout.NAME_CANCEL_W, BlueprintWindowLayout.NAME_BUTTON_H,
                mouseX, mouseY)) {
            return ClickResult.CANCEL;
        }
        return ClickResult.NONE;
    }

    enum ClickResult {
        NONE,
        CONFIRM,
        CANCEL
    }
}
