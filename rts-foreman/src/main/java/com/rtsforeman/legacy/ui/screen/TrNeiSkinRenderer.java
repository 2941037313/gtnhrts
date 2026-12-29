package com.rtsforeman.legacy.ui.screen;

import com.rtsforeman.legacy.compat.nei.NeiBridge;
import com.rtsforeman.legacy.ui.theme.RtsTheme;
import net.minecraft.client.gui.inventory.GuiContainer;

/**
 * 保留玩家原生 GTNH NEI 外观与全部控件的空实现占位类。
 *
 * <p>不再向原生左右 NEI 书签栏、物品网格、顶部筛选栏或底部搜索栏覆盖自定义液态玻璃皮肤，
 * 让 NEI 按玩家自身主题与窗口比例原生排版和渲染。</p>
 */
public final class TrNeiSkinRenderer {

    private TrNeiSkinRenderer() {}

    public static void render(GuiContainer screen, int centerLeftCss, int centerRightCss,
                              RtsTheme.Palette pal, RtsTheme.ThemeDef theme,
                              NeiBridge.NeiCommanderOverlayData neiOverlay) {
        // 保持空操作：完整保留玩家原生 NEI 样式与全部控件。
    }
}
