package com.gtnhrts.rts.autocore.search;

import java.util.List;

/** Read-only game/mod/public-content source; missing optional data may return an empty list. */
public interface SearchIndexSource {
    default List<SearchRecord> items() { return List.of(); }
    default List<SearchRecord> fluids() { return List.of(); }
    default List<SearchRecord> machines() { return List.of(); }
    default List<SearchRecord> recipes() { return List.of(); }
    default List<SearchRecord> pages() { return List.of(); }
    default List<SearchRecord> blueprints() { return List.of(); }

    static SearchIndexSource empty() {
        return new SearchIndexSource() { };
    }
}
