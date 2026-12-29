package com.rtsforeman.legacy.building.topdown.client.screen.blueprint;

import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.resources.I18n;

/**
 * 蓝图生产适配层仍共用的本地化、裁字与坐标辅助。
 *
 * <p>旧蓝图库按钮与边框已经由 Kit renderer 接管，因此本类不再保留任何绘制或主题色；
 * 玩家状态、文件、材料与网络副作用仍由各自生产 owner 持有。</p>
 */
final class BlueprintPanelUi {
    private BlueprintPanelUi() {
    }

    /**
     * 将翻译键解析为当前语言文本。
     */
    static String text(String key) {
        return I18n.format(key);
    }

    /**
     * 将带参数的翻译键解析为当前语言文本。
     */
    static String text(String key, Object... args) {
        return I18n.format(key, args);
    }

    /**
     * 按给定像素宽度裁剪字符串并在末尾追加省略号。
     *
     * <p>Minecraft 的位图字体在不同字形与语言下并非等宽，因此这里直接基于实时
     * {@link Font} 像素宽度测量，而非简单按字符数截断。</p>
     */
    static String trim(FontRenderer font, String text, int maxWidth) {
        if (font == null || text == null || font.getStringWidth(text) <= maxWidth) {
            return text == null ? "" : text;
        }
        String ellipsis = "...";
        int limit = Math.max(0, maxWidth - font.getStringWidth(ellipsis));
        int cut = text.length();
        while (cut > 0 && font.getStringWidth(text.substring(0, cut)) > limit) {
            cut--;
        }
        return text.substring(0, cut) + ellipsis;
    }
}
