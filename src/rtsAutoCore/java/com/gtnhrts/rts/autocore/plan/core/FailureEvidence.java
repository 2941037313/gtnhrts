package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.recipe.direction.RouteRejectionReason;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Factual shortage evidence handed to P063 for final ShortageProof classification. */
public record FailureEvidence(
        ResourceKey resource,
        int required,
        int available,
        int depth,
        int stageIndex,
        List<RouteRejectionReason> routeRejects,
        List<AltAttempt> alternatives,
        List<StationReject> stationRejects,
        boolean quantumBlocked,
        int quantum,
        List<String> steps,
        RouteFailureCause rootCause,
        List<CandidateRouteEvidence> candidateRoutes,
        List<SlotAllocationEvidence> slotEvidence,
        List<PortConstraintEvidence> portConstraints,
        SearchTerminationEvidence terminal) {
    /**
     * Backward-compatible original constructor. Typed extensions are explicitly empty or
     * conservatively derived from already-typed legacy fields; no string is parsed.
     */
    public FailureEvidence(ResourceKey resource, int required, int available, int depth, int stageIndex,
            List<RouteRejectionReason> routeRejects, List<AltAttempt> alternatives,
            List<StationReject> stationRejects, boolean quantumBlocked, int quantum, List<String> steps) {
        this(resource, required, available, depth, stageIndex, routeRejects, alternatives, stationRejects,
                quantumBlocked, quantum, steps, legacyCause(routeRejects, quantumBlocked), List.of(), List.of(),
                List.of(), SearchTerminationEvidence.untyped());
    }
    private static RouteFailureCause legacyCause(List<RouteRejectionReason> rejects, boolean quantumBlocked) {
        if (quantumBlocked) return RouteFailureCause.QUANTUM_BLOCKED;
        if (rejects != null && rejects.contains(RouteRejectionReason.SELF_LOOP)) return RouteFailureCause.CYCLE;
        return RouteFailureCause.LEGACY_UNSPECIFIED;
    }

    public FailureEvidence {
        Objects.requireNonNull(resource, "resource");
        if (required < 0 || available < 0 || depth < 0 || stageIndex < -1 || quantum < 0) {
            throw new IllegalArgumentException("failure amounts/depth/stage/quantum invalid");
        }
        List<RouteRejectionReason> rejects = new ArrayList<>();
        for (RouteRejectionReason reason : Objects.requireNonNull(routeRejects, "routeRejects")) {
            rejects.add(Objects.requireNonNull(reason, "route rejection"));
        }
        rejects.sort(Comparator.comparingInt(Enum::ordinal));
        routeRejects = List.copyOf(rejects);
        List<AltAttempt> alts = new ArrayList<>();
        for (AltAttempt attempt : Objects.requireNonNull(alternatives, "alternatives")) {
            alts.add(Objects.requireNonNull(attempt, "alternative"));
        }
        alts.sort(Comparator.comparing((AltAttempt a) -> a.resource().canonical())
                .thenComparingInt(AltAttempt::required).thenComparing(AltAttempt::reason));
        alternatives = List.copyOf(alts);
        List<StationReject> rejectsStation = new ArrayList<>();
        for (StationReject reject : Objects.requireNonNull(stationRejects, "stationRejects")) {
            rejectsStation.add(Objects.requireNonNull(reject, "station rejection"));
        }
        rejectsStation.sort(Comparator.comparing(StationReject::field)
                .thenComparing(reject -> reject.stationId().value()));
        stationRejects = List.copyOf(rejectsStation);
        List<String> stepCopy = new ArrayList<>();
        for (String step : Objects.requireNonNull(steps, "steps")) {
            String value = Objects.requireNonNull(step, "step");
            if (value.isBlank()) {
                throw new IllegalArgumentException("step must not be blank");
            }
            stepCopy.add(value);
        }
        steps = List.copyOf(stepCopy);
        Objects.requireNonNull(rootCause, "rootCause");
        if (rootCause == RouteFailureCause.NONE) {
            throw new IllegalArgumentException("failure evidence needs a non-NONE typed root cause");
        }
        List<CandidateRouteEvidence> routeCopy = new ArrayList<>();
        for (CandidateRouteEvidence route : Objects.requireNonNull(candidateRoutes, "candidateRoutes")) {
            routeCopy.add(Objects.requireNonNull(route, "candidate route"));
        }
        routeCopy.sort(Comparator.comparingInt(CandidateRouteEvidence::order));
        for (int i = 0; i < routeCopy.size(); i++) {
            if (routeCopy.get(i).order() != i) {
                throw new IllegalArgumentException("candidate route orders must be contiguous from zero");
            }
        }
        candidateRoutes = List.copyOf(routeCopy);
        List<SlotAllocationEvidence> slotCopy = new ArrayList<>();
        for (SlotAllocationEvidence slot : Objects.requireNonNull(slotEvidence, "slotEvidence")) {
            slotCopy.add(Objects.requireNonNull(slot, "slot evidence"));
        }
        slotCopy.sort(Comparator.comparingInt(SlotAllocationEvidence::slotOrdinal)
                .thenComparingInt(SlotAllocationEvidence::ingredientIndex));
        slotEvidence = List.copyOf(slotCopy);
        List<PortConstraintEvidence> portCopy = new ArrayList<>();
        for (PortConstraintEvidence port : Objects.requireNonNull(portConstraints, "portConstraints")) {
            portCopy.add(Objects.requireNonNull(port, "port constraint"));
        }
        portConstraints = List.copyOf(portCopy);
        terminal = terminal == null ? SearchTerminationEvidence.untyped() : terminal;
    }
    public FailureEvidence withTerminal(SearchTerminationEvidence newTerminal) {
        return new FailureEvidence(resource, required, available, depth, stageIndex, routeRejects, alternatives,
                stationRejects, quantumBlocked, quantum, steps, rootCause, candidateRoutes, slotEvidence,
                portConstraints, newTerminal);
    }
    public List<AltAttempt> typedAlternatives() {
        return alternatives.stream().filter(a -> a.outcome() != AlternativeOutcome.LEGACY_UNSPECIFIED).toList();
    }
}
