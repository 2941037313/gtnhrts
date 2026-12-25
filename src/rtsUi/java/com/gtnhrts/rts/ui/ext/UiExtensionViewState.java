package com.gtnhrts.rts.ui.ext;

import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.ui.core.runtime.*;
import java.util.*;

/** Thin existing-P104 view state accessor; never deletes page state on module disable/uninstall. */
public final class UiExtensionViewState {
    private final PageStateStore pageState;
    private final DraftStore drafts;
    public UiExtensionViewState(PageStateStore pageState, DraftStore drafts) {
        this.pageState = Objects.requireNonNull(pageState, "pageState");
        this.drafts = Objects.requireNonNull(drafts, "drafts");
    }
    public PageState state(PageId page) { return pageState.state(Objects.requireNonNull(page, "page")); }
    public void setTab(PageId page, String tab) { pageState.setTab(page, tab); }
    public void setFilter(PageId page, String key, String value) { pageState.setFilter(page, key, value); }
    public void removeFilter(PageId page, String key) { pageState.removeFilter(page, key); }
    public void setFocused(PageId page, String targetId) { pageState.setFocused(page, targetId); }
    public void toggleCollapsed(PageId page, String section) { pageState.toggleCollapsed(page, section); }
    public DraftStore.DraftRecord editDraft(PageId page, String fieldId, String content, long tick) {
        return drafts.edit(page, fieldId, content, tick);
    }
    public Optional<DraftStore.DraftRecord> findDraft(PageId page, String fieldId) { return drafts.find(page, fieldId); }
}
