package com.gtnhrts.rts.api.blueprint;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * One blueprint cell: block identity and state plus whitelisted config/BE fields and roles. It never
 * carries inventory, fluid, energy, network or player data; unknown block ids are preserved rather
 * than treated as air. All maps and lists are immutable copies and reject null entries.
 */
public record BlueprintCell(
        GridPos local,
        String blockId,
        int meta,
        Map<String, String> props,
        Map<String, String> config,
        Map<String, String> beFields,
        List<StructureRole> roles) {

    public BlueprintCell {
        Objects.requireNonNull(local, "local");
        Objects.requireNonNull(blockId, "blockId");
        props = Map.copyOf(Objects.requireNonNull(props, "props"));
        config = Map.copyOf(Objects.requireNonNull(config, "config"));
        beFields = Map.copyOf(Objects.requireNonNull(beFields, "beFields"));
        roles = List.copyOf(Objects.requireNonNull(roles, "roles"));
    }
}
