package com.gtnhrts.rts.ui.kit.theme;

import com.gtnhrts.rts.api.ui.ThemeTokens;

/** Pure glass material parameters: translucent composition plus border/radius, never real blur. */
public record GlassSpec(
        boolean enabled,
        double alpha,
        int tintArgb,
        int edgeArgb,
        double borderWidth,
        double cornerRadius) {

    public static GlassSpec of(ThemeTokens tokens) {
        return ThemeStyle.of(tokens).glass();
    }
}
