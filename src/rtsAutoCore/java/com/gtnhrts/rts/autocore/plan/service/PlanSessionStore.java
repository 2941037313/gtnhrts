package com.gtnhrts.rts.autocore.plan.service;

import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.plan.PlanRequest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Instance-local session index; no persistence, files, wall clock or eviction into another store. */
public final class PlanSessionStore {
    private final ConcurrentHashMap<PlanId, PlanSession> sessions = new ConcurrentHashMap<>();

    public PlanSession create(PlanId planId, PlanRequest request, PlanId previewOf) {
        PlanSession session = new PlanSession(Objects.requireNonNull(planId, "planId"), request, previewOf);
        if (sessions.putIfAbsent(planId, session) != null) throw new IllegalStateException("PlanId reused");
        return session;
    }

    public Optional<PlanSession> find(PlanId id) { return id == null ? Optional.empty() : Optional.ofNullable(sessions.get(id)); }

    public int size() { return sessions.size(); }

    /** Deterministic snapshot for diagnostics/tests only; never exposes mutable plan state. */
    public List<PlanSession> snapshot() {
        List<PlanSession> copy = new ArrayList<>(sessions.values());
        copy.sort(Comparator.comparing(session -> session.planId().value()));
        return List.copyOf(copy);
    }

    public boolean cas(PlanSession session, PlanSession.State expected, PlanSession.State next) {
        Objects.requireNonNull(session, "session");
        return session.casState(expected, next);
    }
}
