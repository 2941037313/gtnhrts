package com.gtnhrts.rts.architect.build.plan;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.archcore.build.plan.BuildTaskKinds;
import java.util.Map;
import java.util.Objects;

/** Strict parser for persisted build task parameters; no task, claim or world mutation. */
public final class BuildWorkOrderRecovery {
    public record Recovered(String orderId, String blueprintId, String siteId, int dimension, GridPos anchorCell,
            String sourceHash) { }

    private BuildWorkOrderRecovery() { }

    public static Recovered parse(String expectedOrderId, Map<String, String> taskParams) {
        if (expectedOrderId == null || expectedOrderId.isBlank())
            throw new IllegalArgumentException("expectedOrderId must not be blank");
        Objects.requireNonNull(taskParams, "taskParams");
        String orderId = required(taskParams, BuildTaskKinds.PARAM_ORDER_ID);
        if (!orderId.equals(expectedOrderId))
            throw new IllegalArgumentException("task orderId does not match restored orderId");
        String blueprintId = required(taskParams, BuildTaskKinds.PARAM_BLUEPRINT_ID);
        String siteId = required(taskParams, BuildTaskKinds.PARAM_SITE_ID);
        String dimensionText = required(taskParams, BuildTaskKinds.PARAM_DIMENSION);
        int dimension;
        try { dimension = Integer.parseInt(dimensionText); }
        catch (NumberFormatException invalid) { throw new IllegalArgumentException("invalid dimension parameter"); }
        if (dimension < 0) throw new IllegalArgumentException("dimension must be >= 0");
        String anchorText = required(taskParams, BuildTaskKinds.PARAM_ANCHOR);
        GridPos anchor = BuildTaskKinds.parseAnchor(anchorText);
        String sourceHash = required(taskParams, BuildTaskKinds.PARAM_SOURCE_HASH);
        return new Recovered(orderId, blueprintId, siteId, dimension, anchor, sourceHash);
    }

    private static String required(Map<String, String> params, String key) {
        String value = params.get(key);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("missing/blank task parameter " + key);
        return value;
    }
}
