package com.gtnhrts.rts.ui.ext;

import com.gtnhrts.rts.api.ext.ExtensionPoint;
import java.util.*;

/** The four frozen P114 extension points; never invented at call sites. */
public final class UiExtensionPoints {
    public static final ExtensionPoint<UiPageContribution> PAGE = point("rts.ui.page", UiPageContribution.class);
    public static final ExtensionPoint<UiPanelContribution> PANEL = point("rts.ui.panel", UiPanelContribution.class);
    public static final ExtensionPoint<UiOverlayContribution> OVERLAY = point("rts.ui.overlay", UiOverlayContribution.class);
    public static final ExtensionPoint<UiCommandContribution> COMMAND = point("rts.ui.command", UiCommandContribution.class);
    public static final List<ExtensionPoint<?>> ALL = List.of(PAGE, PANEL, OVERLAY, COMMAND);
    private UiExtensionPoints() { }
    private static <T> ExtensionPoint<T> point(String id, Class<T> type) {
        return new ExtensionPoint<T>() {
            @Override public String id() { return id; }
            @Override public Class<T> type() { return type; }
            @Override public String toString() { return id; }
        };
    }
    public static boolean known(ExtensionPoint<?> point) {
        return point != null && ALL.stream().anyMatch(p -> p.id().equals(point.id()) && p.type().equals(point.type()));
    }
}
