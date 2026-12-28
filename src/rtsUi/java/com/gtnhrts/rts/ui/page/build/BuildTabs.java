package com.gtnhrts.rts.ui.page.build;

/** Four in-page build tabs; no new PageId values are introduced. */
public enum BuildTabs {
    BLUEPRINTS("blueprint", "rts.ui.build.tab.blueprint"),
    PROJECTION("projection", "rts.ui.build.tab.projection"),
    WIRING("wire", "rts.ui.build.tab.wire"),
    BUILD("build", "rts.ui.build.tab.build");

    public final String id;
    public final String titleKey;

    BuildTabs(String id, String titleKey) {
        this.id = id;
        this.titleKey = titleKey;
    }

    public static BuildTabs parse(String value) {
        if (value != null) {
            for (BuildTabs tab : values()) if (tab.id.equals(value)) return tab;
        }
        return BLUEPRINTS;
    }
}
