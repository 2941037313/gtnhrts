package com.gtnhrts.rts.addons.seed;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKey;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * In-memory session state: one private SeedInput, its world scope/dimension and candidate
 * mappings. There is no serialization, public seed accessor or persistence path. Invalidation
 * clears both the seed reference and all candidates; old session objects stay inactive forever.
 */
public final class SeedSession {

    private final SeedSessionId id;
    private final ScopeId scope;
    private final String scopeKey;
    private final int dimension;
    private SeedInput input;
    private final Map<String, SeedInput> candidateInputs = new LinkedHashMap<>();
    private boolean active;

    SeedSession(SeedSessionId id, SeedInput input, ScopeId scope, int dimension) {
        this.id = Objects.requireNonNull(id, "id");
        this.input = Objects.requireNonNull(input, "input");
        this.scope = Objects.requireNonNull(scope, "scope");
        this.scopeKey = ScopeKey.of(scope).value();
        this.dimension = dimension;
        this.active = true;
    }

    public SeedSessionId id() {
        return id;
    }

    public ScopeId scope() {
        return scope;
    }

    public String scopeKey() {
        return scopeKey;
    }

    public int dimension() {
        return dimension;
    }

    public boolean isActive() {
        return active;
    }

    /** Package-private model capability; fails after close/replacement. */
    SeedInput inputForModel() {
        if (!active || input == null) {
            throw new IllegalStateException("SEED.SESSION.INVALID");
        }
        return input;
    }

    synchronized void invalidate() {
        active = false;
        input = null;
        candidateInputs.clear();
    }

    synchronized void replaceCandidates(Map<String, SeedInput> next) {
        if (!active) {
            throw new IllegalStateException("SEED.SESSION.INVALID");
        }
        candidateInputs.clear();
        if (next != null) {
            candidateInputs.putAll(next);
        }
    }

    synchronized Optional<SeedInput> candidateInput(String candidateId) {
        if (!active || candidateId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(candidateInputs.get(candidateId));
    }

    synchronized int candidateCount() {
        return candidateInputs.size();
    }

    @Override
    public String toString() {
        return "SeedSession[id=" + id + ",scope=" + scopeKey + ",dimension=" + dimension
                + ",active=" + active + "]";
    }
}
