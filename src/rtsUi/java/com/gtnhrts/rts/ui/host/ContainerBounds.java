package com.gtnhrts.rts.ui.host;

import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.kit.layout.Viewport;

/** One centered rectangle for vanilla's GUI, NEI's exclusion area and the virtual UI. */
public record ContainerBounds(int left, int top, int width, int height, Rect window) {
    public static ContainerBounds fit(Viewport viewport, int width, int height, boolean docked) {
        double w = viewport.uiWidth(), h = viewport.uiHeight();
        double margin = h < 340 ? 8 : 16;
        double desired = docked ? Math.min(1140, Math.max(560, w * .66)) : Math.min(1180, w - 2 * margin);
        int side = Math.max(docked ? 44 : 0, (int) Math.ceil(width * (1 - desired / w) / 2));
        int top = docked ? 24 : (int) Math.ceil(margin * height / h);
        side = Math.min(side, width / 4);
        top = Math.min(top, height / 4);
        int innerW = width - side * 2, innerH = height - top * 2;
        return new ContainerBounds(side, top, innerW, innerH,
                new Rect(side * w / width, top * h / height, innerW * w / width, innerH * h / height));
    }
    boolean contains(int x, int y) {
        return x >= left && x < left + width && y >= top && y < top + height;
    }
}
