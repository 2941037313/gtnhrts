package com.rtsforeman.legacy.building.topdown.client.screen.storage;

import com.rtsforeman.legacy.building.topdown.client.record.LinkedStorageEntry;
import com.rtsforeman.legacy.building.topdown.client.input.overlay.LegacyGuiGraphics;
import com.rtsforeman.legacy.building.topdown.client.screen.canvas.MinecraftUiCanvas;
import com.rtsforeman.legacy.building.topdown.client.util.RtsClientUiUtil;
import com.rtsforeman.legacy.ui.core.storage.StorageUiEntry;
import com.rtsforeman.legacy.ui.core.storage.StorageUiState;
import com.rtsforeman.legacy.ui.core.storage.StorageUiStatus;
import com.rtsforeman.legacy.ui.kit.canvas.StorageWindowChromeRenderer;
import com.rtsforeman.legacy.ui.kit.layout.StorageWindowLayout;
import com.rtsforeman.legacy.ui.kit.theme.StorageWindowStyle;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ChatComponentTranslation;

/**
 * 绑定储存共享 chrome 到 Minecraft 文本、ItemStack 与本地化字形的薄适配层。
 *
 * <p>本类不拥有滚动、文本焦点或网络命令；优先级 EditBox 由面板在共享控件矩形上方绘制。</p>
 */
final class LinkedStoragePanelRenderer {
    private LinkedStoragePanelRenderer() {
    }

    static void renderHeader(
            LegacyGuiGraphics graphics,
            FontRenderer font,
            StorageWindowLayout.Geometry geometry) {
        graphics.drawString(
                font,
                translate("screen.rtsbuilding.storage_links.header"),
                geometry.x,
                geometry.y,
                StorageWindowStyle.HEADER_TEXT.toArgb(),
                false);
        graphics.drawString(
                font,
                translate("screen.rtsbuilding.storage_links.priority"),
                geometry.priorityColumnX,
                geometry.y + StorageWindowLayout.HEADER_COLUMN_TOP,
                StorageWindowStyle.COLUMN_TEXT.toArgb(),
                false);
        graphics.drawString(
                font,
                translate("screen.rtsbuilding.storage_links.mode_extract_header"),
                geometry.extractColumnX,
                geometry.y + StorageWindowLayout.HEADER_COLUMN_TOP,
                StorageWindowStyle.COLUMN_TEXT.toArgb(),
                false);
    }

    static void renderStatus(
            LegacyGuiGraphics graphics,
            FontRenderer font,
            StorageWindowLayout.Geometry geometry,
            StorageUiState state) {
        String key = state.status == StorageUiStatus.LOADING
                ? "screen.rtsbuilding.storage_links.loading"
                : state.status == StorageUiStatus.FAILED
                ? "screen.rtsbuilding.storage_links.failed"
                : "screen.rtsbuilding.storage_links.empty";
        int statusY = geometry.y + StorageWindowLayout.STATUS_Y;
        graphics.drawString(
                font,
                translate(key),
                geometry.x,
                statusY,
                StorageWindowStyle.statusText(state.status).toArgb(),
                false);
        graphics.drawString(
                font,
                RtsClientUiUtil.trimToWidth(
                        font,
                        translate("screen.rtsbuilding.storage_links.empty_detail"),
                        geometry.innerWidth),
                geometry.x,
                statusY + StorageWindowLayout.STATUS_DETAIL_GAP,
                StorageWindowStyle.STATUS_DETAIL_TEXT.toArgb(),
                false);
    }

    static void renderRow(
            LegacyGuiGraphics graphics,
            FontRenderer font,
            MinecraftUiCanvas canvas,
            StorageWindowLayout.RowGeometry geometry,
            LinkedStorageEntry platformEntry,
            StorageUiEntry coreEntry,
            boolean priorityEditing,
            int mouseX,
            int mouseY) {
        StorageWindowChromeRenderer.renderRow(
                canvas,
                geometry,
                coreEntry,
                priorityEditing,
                mouseX,
                mouseY);

        ItemStack preview = platformEntry.preview();
        if (preview != null && !com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(preview)) {
            graphics.renderItem(
                    preview,
                    (int) geometry.icon.getX(),
                    (int) geometry.icon.getY());
        } else {
            StorageWindowChromeRenderer.renderMissingIcon(
                    canvas,
                    geometry.icon);
        }

        int labelWidth = Math.max(
                30,
                (int) geometry.priority.getX()
                        - ((int) geometry.row.getX()
                        + StorageWindowLayout.ROW_TEXT_X)
                        - StorageWindowLayout.COLUMN_GAP);
        graphics.drawString(
                font,
                RtsClientUiUtil.trimToWidth(
                        font,
                        coreEntry.label,
                        labelWidth),
                (int) geometry.row.getX()
                        + StorageWindowLayout.ROW_TEXT_X,
                (int) geometry.row.getY()
                        + StorageWindowLayout.ROW_LABEL_Y,
                StorageWindowStyle.ROW_LABEL_TEXT.toArgb(),
                false);
        graphics.drawString(
                font,
                coreEntry.position,
                (int) geometry.row.getX()
                        + StorageWindowLayout.ROW_TEXT_X,
                (int) geometry.row.getY()
                        + StorageWindowLayout.ROW_POSITION_Y,
                StorageWindowStyle.ROW_POSITION_TEXT.toArgb(),
                false);

        if (!priorityEditing) {
            graphics.drawString(
                    font,
                    RtsClientUiUtil.trimToWidth(
                            font,
                            Integer.toString(coreEntry.priority),
                            StorageWindowLayout.PRIORITY_W - 6),
                    (int) geometry.priority.getX()
                            + StorageWindowLayout.CONTROL_TEXT_X,
                    (int) geometry.priority.getY()
                            + StorageWindowLayout.CONTROL_TEXT_Y,
                    StorageWindowStyle.PRIORITY_TEXT.toArgb(),
                    false);
        }

        StorageWindowStyle.FrameVisual extractVisual =
                StorageWindowStyle.extract(
                        coreEntry.extractOnly,
                        geometry.extract.contains(mouseX, mouseY));
        String extractKey = coreEntry.extractOnly
                ? "screen.rtsbuilding.storage_links.mode_yes"
                : "screen.rtsbuilding.storage_links.mode_no";
        drawCentered(
                graphics,
                font,
                RtsClientUiUtil.trimToWidth(
                        font,
                        translate(extractKey),
                        StorageWindowLayout.EXTRACT_W - 6),
                geometry.extract,
                extractVisual.text.toArgb());
        drawCentered(
                graphics,
                font,
                translate("screen.rtsbuilding.storage_links.unlink"),
                geometry.unlink,
                StorageWindowStyle.UNLINK_TEXT.toArgb());
    }

    private static void drawCentered(
            LegacyGuiGraphics graphics,
            FontRenderer font,
            String text,
            com.rtsforeman.legacy.ui.core.geometry.UiRect bounds,
            int color) {
        RtsClientUiUtil.drawCenteredStringNoShadow(
                graphics,
                font,
                text,
                (int) bounds.getX() + (int) bounds.getWidth() / 2,
                (int) bounds.getY() + StorageWindowLayout.CONTROL_TEXT_Y,
                color);
    }

    private static String translate(String key, Object... args) {
        return new ChatComponentTranslation(key, args).getFormattedText();
    }
}
