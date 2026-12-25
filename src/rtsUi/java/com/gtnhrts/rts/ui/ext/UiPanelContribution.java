package com.gtnhrts.rts.ui.ext;

import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.ui.PageId;
import java.util.Objects;

/** Panel contribution value; UiPanelId is package-local, never a new API/PageId type. */
public record UiPanelContribution(UiPanelId id, ModuleId owner, PageId hostPage, String titleKey, int order,
        int priority, UiPanelFactory factory) {
    public UiPanelContribution {
        Objects.requireNonNull(id, "id"); Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(hostPage, "hostPage"); Objects.requireNonNull(titleKey, "titleKey");
        Objects.requireNonNull(factory, "factory");
    }
    public record UiPanelId(String value) {
        public UiPanelId { Objects.requireNonNull(value, "value"); if (value.isBlank()) throw new IllegalArgumentException("panel id required"); }
    }
    @FunctionalInterface public interface UiPanelFactory { PanelSurface create(PanelContext context); }
    public interface PanelSurface { default void close() { } }
    public record PanelContext(ModuleId owner, UiPanelId panel, PageId hostPage) {
        public PanelContext { Objects.requireNonNull(owner); Objects.requireNonNull(panel); Objects.requireNonNull(hostPage); }
    }
}
