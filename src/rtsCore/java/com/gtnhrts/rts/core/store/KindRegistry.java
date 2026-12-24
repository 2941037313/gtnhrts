package com.gtnhrts.rts.core.store;

import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.ScopeId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/** Dataset kind/scope/dimension validator. */
public final class KindRegistry {

    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9._-]{0,63}");
    private static final Pattern KIND = Pattern.compile("[a-z][a-z0-9-]{0,31}");
    private final Map<String, KindSpec> specs = new LinkedHashMap<>();

    public KindRegistry() {
        for (KindSpec spec : Kinds.all()) {
            register(spec);
        }
    }

    public void register(KindSpec spec) {
        Objects.requireNonNull(spec, "spec");
        if (!KIND.matcher(spec.kind()).matches()) {
            throw new IllegalArgumentException("invalid kind id");
        }
        specs.putIfAbsent(spec.kind(), spec);
    }

    public Optional<KindSpec> find(String kind) {
        return Optional.ofNullable(specs.get(kind));
    }

    public KindSpec require(DataKey key) {
        Objects.requireNonNull(key, "key");
        KindSpec spec = specs.get(key.kind());
        if (spec == null || !KIND.matcher(key.kind()).matches() || key.kind().contains("..")
                || !spec.scopes().contains(key.scope().kind()) || !NAME.matcher(key.name()).matches()
                || key.name().contains("..")) {
            throw new IllegalArgumentException("unregistered or invalid dataset key");
        }
        boolean dimensioned = key.dimension() != DataKey.NO_DIMENSION;
        if (dimensioned != spec.dimensioned()) {
            throw new IllegalArgumentException("dimension usage does not match kind");
        }
        return spec;
    }
}
