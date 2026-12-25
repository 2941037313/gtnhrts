package com.gtnhrts.rts.ui.ext;

import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.ui.PageId;
import java.util.Objects;

/** Immutable page contribution value; factory creates only a read-only surface when mounted. */
public record UiPageContribution(PageId page, ModuleId owner, String titleKey, int order, int priority,
        PageFactory factory) {
    public UiPageContribution {
        Objects.requireNonNull(page, "page"); Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(titleKey, "titleKey"); Objects.requireNonNull(factory, "factory");
    }
    @FunctionalInterface public interface PageFactory { PageSurface create(PageContext context); }
    public interface PageSurface { default void mount() { } default void unmount() { } }
    public record PageContext(ModuleId owner, PageId page) {
        public PageContext { Objects.requireNonNull(owner); Objects.requireNonNull(page); }
    }
}
