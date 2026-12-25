package com.gtnhrts.rts.architect.wire.exec;

import com.gtnhrts.rts.archcore.wire.model.WireObservedView;
import com.gtnhrts.rts.archcore.wire.model.WireSiteClass;
import com.gtnhrts.rts.archcore.wire.model.WireSiteRules;
import com.gtnhrts.rts.archcore.wire.model.WireTypeCatalog;
import com.gtnhrts.rts.archcore.wire.model.WireTypeSpec;
import com.gtnhrts.rts.api.wire.WiringSpec;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Delegates site classification to P096 WireSiteRules; never infers cable type from names. */
public final class WireSiteScanner {
    private WireSiteScanner() { }
    public static Map<GridPos, WireSiteClass> scan(WiringSpec spec, List<GridPos> positions,
            WireTypeCatalog catalog, WireObservedView observed) {
        if (spec == null || positions == null || catalog == null || observed == null) {
            return Collections.emptyMap();
        }
        WireTypeSpec type = catalog.find(spec.family(), spec.cableId()).orElse(null);
        if (type == null) return Collections.emptyMap();
        LinkedHashMap<GridPos, WireSiteClass> out = new LinkedHashMap<>();
        for (GridPos pos : positions) {
            if (pos != null) out.put(pos, WireSiteRules.classify(observed, pos, type));
        }
        return Collections.unmodifiableMap(out);
    }
}
