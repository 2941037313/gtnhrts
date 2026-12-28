package com.gtnhrts.rts.ui.page.recipe;

/** Tabs live inside the single builtin recipe PageId; they are not new PageIds. */
public enum RecipeTabs {
    TREE("tree"),
    SEARCH("search"),
    FAVORITES("favorites");

    public static final String LANG_PREFIX = "rts.ui.recipe.";
    private final String id;

    RecipeTabs(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    public String titleKey() {
        return LANG_PREFIX + "tab." + id;
    }

    public static RecipeTabs fromId(String id) {
        if (id != null) {
            for (RecipeTabs tab : values()) if (tab.id.equals(id)) return tab;
        }
        return TREE;
    }

    public RecipeTabs next() {
        return values()[(ordinal() + 1) % values().length];
    }
}
