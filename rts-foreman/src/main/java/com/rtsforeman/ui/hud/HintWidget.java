package com.rtsforeman.ui.hud;

import com.rtsforeman.ui.core.UiAnchor;
import com.rtsforeman.ui.core.UiDraw;
import com.rtsforeman.ui.core.UiMetrics;
import com.rtsforeman.ui.core.UiRect;
import com.rtsforeman.ui.core.UiWidget;
import com.rtsforeman.ui.theme.UiTheme;

import net.minecraft.client.Minecraft;

/**
 * One-line controls hint, bottom-centre above the vanilla hotbar: deep teal glass with a thin cyan
 * border and dim text. Width follows the actual font width so the bar fits the CJK hint.
 */
public final class HintWidget extends UiWidget {

    public HintWidget() {
        super(UiAnchor.BOTTOM_CENTER, 0, HudLayout.HINT_BOTTOM_OFFSET, HudLayout.HINT_MIN_WIDTH, HudLayout.HINT_HEIGHT);
    }

    @Override
    public void layout(UiMetrics metrics) {
        Minecraft mc = Minecraft.getMinecraft();
        int textWidth = mc != null && mc.fontRenderer != null
            ? mc.fontRenderer.getStringWidth(HudLayout.HINT_TEXT)
            : HudLayout.HINT_FALLBACK_TEXT_WIDTH;
        this.width = Math.max(HudLayout.HINT_MIN_WIDTH, textWidth + HudLayout.HINT_PADDING_X * 2);
        this.height = HudLayout.HINT_HEIGHT;
        setBounds(anchor.resolve(metrics, width, height, offsetX, offsetY));
    }

    @Override
    public void render(UiDraw draw) {
        UiRect b = bounds();
        if (b.w <= 0 || b.h <= 0) return;
        draw.nineSlice(b.x, b.y, b.w, b.h, UiTheme.BG, UiTheme.BORDER);
        draw.textCentered(
            HudLayout.HINT_TEXT,
            b.x + b.w / 2,
            b.y + (b.h - HudLayout.TEXT_HEIGHT) / 2,
            UiTheme.TEXT_DIM);
    }
}
