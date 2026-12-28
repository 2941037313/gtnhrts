package com.gtnhrts.rts.ui.page.storage;

/** Four in-page storage tabs; no new PageId is created for these domains. */
public enum StorageTabs {
    CATALOG("catalog", "rts.ui.storage.tab.catalog"),
    WORKSPACE("workspace", "rts.ui.storage.tab.workspace"),
    POLICY("policy", "rts.ui.storage.tab.policy"),
    LINE("line", "rts.ui.storage.tab.line");

    private final String id;
    private final String titleKey;

    StorageTabs(String id, String titleKey) {
        this.id = id;
        this.titleKey = titleKey;
    }

    public String id() { return id; }
    public String titleKey() { return titleKey; }

    public static StorageTabs fromId(String id) {
        if (id != null) for (StorageTabs tab : values()) if (tab.id.equals(id)) return tab;
        return CATALOG;
    }

    public StorageTabs next(int delta) {
        int n = values().length;
        int next = ((ordinal() + delta) % n + n) % n;
        return values()[next];
    }
}
