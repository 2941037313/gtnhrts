package com.gtnhrts.rts.archcore.build.plan;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.core.TaskKind;

/** Frozen build task kind/title/params identifiers owned by P089. */
public final class BuildTaskKinds {
    public static final TaskKind BUILD = TaskKind.of("architect.build");
    public static final String TITLE_KEY = "rts.architect.build.plan.title";
    public static final String PARAM_ORDER_ID = "orderId";
    public static final String PARAM_BLUEPRINT_ID = "blueprintId";
    public static final String PARAM_SITE_ID = "siteId";
    public static final String PARAM_DIMENSION = "dimension";
    public static final String PARAM_ANCHOR = "anchor";
    public static final String PARAM_SOURCE_HASH = "sourceHash";

    private BuildTaskKinds() { }

    public static String encodeAnchor(GridPos pos) {
        if (pos == null) throw new IllegalArgumentException("anchor must not be null");
        return pos.x() + "," + pos.y() + "," + pos.z();
    }

    public static GridPos parseAnchor(String text) {
        if (text == null) throw new IllegalArgumentException("anchor must not be null");
        String[] parts = text.split(",", -1);
        if (parts.length != 3) throw new IllegalArgumentException("anchor must be x,y,z");
        try {
            return new GridPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("invalid anchor coordinate");
        }
    }
}
