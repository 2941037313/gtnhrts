package com.gtnhrts.rts.archcore.wire.model;

import com.gtnhrts.rts.api.wire.WiringFamily;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Verified type catalog keyed by exact (family, cableId); never guesses ids from blocks. */
public final class WireTypeCatalog {

    public static final WireTypeCatalog EMPTY = new WireTypeCatalog(List.of());
    private final Map<String, WireTypeSpec> byKey = new HashMap<>();
    private final List<WireTypeSpec> all;

    private WireTypeCatalog(List<WireTypeSpec> specs) {
        List<WireTypeSpec> sorted = new ArrayList<>(specs);
        sorted.sort(Comparator.comparingInt((WireTypeSpec spec) -> spec.family().ordinal())
                .thenComparing(WireTypeSpec::cableId));
        this.all = List.copyOf(sorted);
        for (WireTypeSpec spec : all) {
            byKey.put(key(spec.family(), spec.cableId()), spec);
        }
    }

    /** Validates unique exact keys, family limits, laser mirrors and junction supports. */
    public static WireTypeCatalog of(List<WireTypeSpec> specs) {
        Objects.requireNonNull(specs, "specs");
        Map<String, WireTypeSpec> seen = new HashMap<>();
        for (WireTypeSpec spec : specs) {
            Objects.requireNonNull(spec, "spec");
            WireFamilyRule rule = WireFamilyRules.rule(spec.family());
            if (spec.maxConnections() > rule.defaultMaxConnections()) {
                throw new IllegalArgumentException("maxConnections exceeds family default for " + spec.cableId());
            }
            if (spec.junctionPiece().isPresent() && !rule.supportsJunction()) {
                throw new IllegalArgumentException("junction piece supplied for unsupported family");
            }
            if (spec.junctionConnects() && spec.junctionPiece().isEmpty()) {
                throw new IllegalArgumentException("junctionConnects requires a junction piece");
            }
            if (rule.cornerRequiresMirror() && spec.cornerPiece().isEmpty()) {
                throw new IllegalArgumentException("family requires a corner piece");
            }
            if (rule.endpointPieceRequired() && spec.endpointPiece().isEmpty()) {
                throw new IllegalArgumentException("family requires an endpoint piece");
            }
            String key = key(spec.family(), spec.cableId());
            if (seen.putIfAbsent(key, spec) != null) {
                throw new IllegalArgumentException("duplicate wire type " + spec.family() + "/" + spec.cableId());
            }
        }
        return new WireTypeCatalog(List.copyOf(specs));
    }

    /** Empty is a valid catalog; looking up any type then fails and callers report 023. */
    public Optional<WireTypeSpec> find(WiringFamily family, String cableId) {
        if (family == null || cableId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(byKey.get(key(family, cableId)));
    }

    public List<WireTypeSpec> all() {
        return all;
    }

    public int size() {
        return all.size();
    }

    private static String key(WiringFamily family, String cableId) {
        return family.name() + '\0' + cableId;
    }
}
