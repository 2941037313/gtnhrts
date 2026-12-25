package com.gtnhrts.rts.ui.core.runtime;

import com.gtnhrts.rts.api.ui.PageId;
import java.util.List;
import java.util.Objects;

/** Persisted UI-state slice: name "navigation" carries route only; a page name carries that page's state, scrolls and drafts. */
public record UiStateSnapshot(String name, PageId currentPage, List<PageId> backStack, PageState pageState,
        List<ScrollState> scrolls, List<DraftStore.DraftRecord> drafts) {
    public UiStateSnapshot {
        Objects.requireNonNull(name); if (!"navigation".equals(name) && !name.matches("[a-z0-9][a-z0-9._-]{0,63}")) throw new IllegalArgumentException("pageName");
        backStack = List.copyOf(Objects.requireNonNull(backStack)); scrolls = List.copyOf(Objects.requireNonNull(scrolls)); drafts = List.copyOf(Objects.requireNonNull(drafts));
        if ("navigation".equals(name)) { if (pageState != null || !scrolls.isEmpty() || !drafts.isEmpty()) throw new IllegalArgumentException("navigation slice"); }
        else { Objects.requireNonNull(pageState); if (!pageState.page().value().equals(name) || currentPage != null || !backStack.isEmpty()) throw new IllegalArgumentException("page slice");
            for (ScrollState s : scrolls) if (!s.page().value().equals(name)) throw new IllegalArgumentException("scroll page");
            for (DraftStore.DraftRecord d : drafts) if (!d.page().value().equals(name)) throw new IllegalArgumentException("draft page"); }
    }
    public static UiStateSnapshot navigation(PageId current, List<PageId> back) {
        return new UiStateSnapshot("navigation", current, back, null, List.of(), List.of());
    }
    public static UiStateSnapshot page(PageState state, List<ScrollState> scrolls, List<DraftStore.DraftRecord> drafts) {
        return new UiStateSnapshot(state.page().value(), null, List.of(), state, scrolls, drafts);
    }
}
