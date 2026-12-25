package com.gtnhrts.rts.archcore.blueprint.model;

import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import com.gtnhrts.rts.api.blueprint.BlueprintLimits;
import java.util.List;
import java.util.Objects;

/** Single public facade for constructing, validating, normalizing and digesting blueprints. */
public final class BlueprintModel {
    private BlueprintModel() { }
    public static BlueprintBuilder builder() { return new BlueprintBuilder(); }
    public static BlueprintBuilder builder(BlueprintLimits limits) { return new BlueprintBuilder(limits); }
    public static List<BlueprintIssue> validate(Blueprint blueprint) { return BlueprintValidator.validate(blueprint); }
    public static List<BlueprintIssue> validate(Blueprint blueprint, BlueprintLimits limits) { return BlueprintValidator.validate(blueprint, limits); }
    public static boolean isValid(Blueprint blueprint) { return BlueprintValidator.blocking(blueprint).isEmpty(); }
    public static List<BlueprintIssue> blockingIssues(Blueprint blueprint) { return BlueprintValidator.blocking(blueprint); }
    /** Canonicalizes roles and rebuilds derived metadata/counts; never drops cells or rewrites block ids. */
    public static Blueprint normalize(Blueprint blueprint) { return new BlueprintBuilder().from(Objects.requireNonNull(blueprint)).build(); }
    public static String contentHash(Blueprint blueprint) { return BlueprintDigest.contentHash(blueprint); }
    public static String contentId(Blueprint blueprint) { return BlueprintDigest.contentId(blueprint); }
}
