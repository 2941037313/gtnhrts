package com.gtnhrts.rts.autocore.production.dispatch;

import com.gtnhrts.rts.api.machine.Evidence;
import com.gtnhrts.rts.api.machine.MachineCapability;
import com.gtnhrts.rts.api.machine.PortId;
import com.gtnhrts.rts.api.machine.PortRef;
import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.machine.SharedPortGroup;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.machine.StationId;
import com.gtnhrts.rts.api.plan.PlanDeviation;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.plan.PlanStage;
import com.gtnhrts.rts.api.plan.PortClaim;
import com.gtnhrts.rts.api.plan.SharedGroup;
import com.gtnhrts.rts.api.plan.SharedKind;
import com.gtnhrts.rts.api.plan.StageFlag;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.autocore.production.shared.SharedGroupRegistry;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * P078 pure deterministic site/multi-machine dispatcher. Consumes only caller-supplied
 * snapshots and policies; never reads the world, claims ports, mutates the plan/stock or
 * executes actions. Filtering, ranking, shared-port conflicts and whole-batch allocation are
 * side-effect free. The returned assignment is advice for the driver/P068 to revalidate.
 */
public final class SiteDispatcher {
    public static final String DIAGNOSTIC_CODE = "RTS-PLAN-002";
    private static final String DIAG_PREFIX = "rts.automation.dispatch.diag.";

    private record Evaluation(String rejectedReason) {
        boolean eligible() {
            return rejectedReason == null;
        }

        static Evaluation ok() {
            return new Evaluation(null);
        }

        static Evaluation reject(String reason) {
            return new Evaluation(reason);
        }
    }

    private record Candidate(Station station, long distance) {
    }

    private record GroupConstraint(String key, SharedKind kind, int capacity) {
    }

    public DispatchResult dispatch(DispatchRequest request) {
        Objects.requireNonNull(request, "request");
        PlanStage stage = request.stage();
        DispatchPolicy policy = request.policy();
        StageRequirements requirements = request.requirements() == null ? StageRequirements.none()
                : request.requirements();
        List<PlanDiagnostic> diagnostics = new ArrayList<>();
        if (request.cancel().isCancelled()) {
            return noAssignment(request, "CANCELLED", diagnostics);
        }
        List<Station> stations = new ArrayList<>(request.stations());
        stations.sort(Comparator.comparing(station -> station.id().value()));
        Map<String, Evaluation> stationEvaluations = new TreeMap<>();
        Map<String, String> preferredRejects = new TreeMap<>();
        Optional<StationId> preferred = stage.preferredStation();
        boolean bound = stage.flags().contains(StageFlag.BOUND_STATION);

        Set<String> activeClaimPorts = new TreeSet<>();
        Map<String, Integer> activeClaimsByGroup = new TreeMap<>();
        for (PortClaim claim : request.claims()) {
            if (claim.state() == com.gtnhrts.rts.api.plan.ClaimState.RELEASED) {
                continue;
            }
            activeClaimPorts.addAll(claim.ports());
            activeClaimsByGroup.merge("reg:" + claim.groupId(), 1, Integer::sum);
        }
        Set<String> energyPorts = energyPorts(request);
        Map<String, List<GroupConstraint>> groupsByPort = groupConstraints(request, activeClaimsByGroup);
        int checked = 0;
        int portChecked = 0;
        List<Candidate> eligible = new ArrayList<>();
        for (Station station : stations) {
            if (request.cancel().isCancelled()) {
                return noAssignment(request, "CANCELLED", diagnostics);
            }
            if (checked >= policy.budgets().maxCandidates()) {
                return noAssignment(request, "BUDGET", diagnostics);
            }
            checked++;
            if (!stage.requiredPorts().isEmpty()) {
                if (portChecked >= policy.budgets().maxPortCombinations()) {
                    return noAssignment(request, "BUDGET", diagnostics);
                }
                portChecked++;
            }
            Evaluation evaluation = evaluate(station, request, requirements, activeClaimPorts, energyPorts,
                    groupsByPort, activeClaimsByGroup);
            stationEvaluations.put(station.id().value(), evaluation);
            if (!evaluation.eligible()) {
                addDiagnostic(diagnostics, stage, evaluation.rejectedReason(), station.id().value());
                if (preferred.isPresent() && preferred.get().equals(station.id())) {
                    preferredRejects.put(station.id().value(), evaluation.rejectedReason());
                }
                continue;
            }
            eligible.add(new Candidate(station, distance(request, station)));
        }
        if (request.cancel().isCancelled()) {
            return noAssignment(request, "CANCELLED", diagnostics);
        }
        if (preferred.isPresent() && !stationEvaluations.containsKey(preferred.get().value())) {
            preferredRejects.putIfAbsent(preferred.get().value(), "UNAVAILABLE");
            addDiagnostic(diagnostics, stage, "UNAVAILABLE", preferred.get().value());
        }

        boolean onlyPreferred = bound || !policy.allowSubstituteStations();
        List<Candidate> pool = new ArrayList<>(eligible);
        if (onlyPreferred) {
            if (preferred.isEmpty()) {
                return noAssignment(request, bound ? "BLOCKED" : "NEED_REPLAN", diagnostics);
            }
            String preferredId = preferred.get().value();
            pool.removeIf(candidate -> !candidate.station().id().value().equals(preferredId));
            if (pool.isEmpty()) {
                String reject = preferredRejects.get(preferredId);
                if (reject == null) {
                    return noAssignment(request, bound ? "BLOCKED" : "NEED_REPLAN", diagnostics);
                }
                return noAssignment(request, waitingFromReject(reject), diagnostics);
            }
        }
        if (pool.isEmpty()) {
            if (stations.isEmpty()) {
                return noAssignment(request, "BLOCKED", diagnostics);
            }
            boolean occupied = stationEvaluations.values().stream()
                    .anyMatch(e -> "OCCUPIED".equals(e.rejectedReason()));
            boolean port = stationEvaluations.values().stream().anyMatch(e -> "PORT".equals(e.rejectedReason()));
            if (occupied) {
                return noAssignment(request, "WAIT_OCCUPIED", diagnostics);
            }
            if (port) {
                return noAssignment(request, "WAIT_PORT", diagnostics);
            }
            return noAssignment(request, "NEED_REPLAN", diagnostics);
        }

        final Optional<StationId> preferredFinal = preferred;
        Comparator<Candidate> order = Comparator
                .comparingInt((Candidate candidate) -> preferredFinal.isPresent()
                        && candidate.station().id().equals(preferredFinal.get()) ? 0 : 1)
                .thenComparingLong(candidate -> policy.preferDistance() ? candidate.distance() : 0L);
        if (policy.preferSpeed()) {
            order = order.thenComparing((left, right) -> Integer.compare(right.station().capability().tier(),
                    left.station().capability().tier()));
        }
        order = order.thenComparing(candidate -> candidate.station().id().value());
        pool.sort(order);

        int target = Math.min(policy.maxParallel(),
                Math.min(policy.budgets().maxAssignments(), Math.min(pool.size(), stage.batches())));
        List<Candidate> selected = new ArrayList<>();
        Map<String, Integer> selectedGroupUse = new TreeMap<>();
        Set<String> usedPorts = new TreeSet<>();
        for (Candidate candidate : pool) {
            if (request.cancel().isCancelled()) {
                return noAssignment(request, "CANCELLED", diagnostics);
            }
            if (selected.size() >= target) {
                break;
            }
            String conflict = selectionConflict(candidate, request, policy, activeClaimsByGroup, groupsByPort,
                    selectedGroupUse, usedPorts);
            if (conflict != null) {
                addDiagnostic(diagnostics, stage, conflict, candidate.station().id().value());
                continue;
            }
            selected.add(candidate);
            commitSelection(candidate, request, activeClaimsByGroup, groupsByPort, selectedGroupUse, usedPorts,
                    energyPorts);
        }
        if (request.cancel().isCancelled()) {
            return noAssignment(request, "CANCELLED", diagnostics);
        }
        if (selected.isEmpty()) {
            return noAssignment(request, "WAIT_PORT", diagnostics);
        }
        int machineCount = selected.size();
        int base = stage.batches() / machineCount;
        int extra = stage.batches() % machineCount;
        for (int index = 0; index < machineCount; index++) {
            int count = base + (index < extra ? 1 : 0);
            if (count > policy.maxBatchesPerStation()) {
                String waiting = target >= policy.maxParallel() && policy.budgets().maxAssignments() <= machineCount
                        ? "BUDGET" : "NEED_REPLAN";
                return noAssignment(request, waiting, diagnostics);
            }
        }
        boolean preferredAssigned = preferred.isPresent()
                && selected.stream().anyMatch(c -> c.station().id().equals(preferred.get()));
        List<Assignment> assignments = new ArrayList<>();
        List<PlanDeviation> deviations = new ArrayList<>();
        for (int index = 0; index < machineCount; index++) {
            Candidate candidate = selected.get(index);
            Station station = candidate.station();
            int count = base + (index < extra ? 1 : 0);
            Optional<PlanDeviation> deviation = Optional.empty();
            String reason;
            if (preferred.isEmpty()) {
                reason = "ALTERNATE";
            } else if (station.id().equals(preferred.get())) {
                reason = bound ? "BOUND_STATION" : "PREFERRED";
            } else {
                String code = preferredAssigned ? "OTHER" : preferredRejects.getOrDefault(preferred.get().value(),
                        "OTHER");
                deviation = Optional.of(new PlanDeviation(preferred.get().value(), station.id().value(), code,
                        request.tick()));
                deviations.add(deviation.get());
                reason = preferredAssigned ? "PARALLEL" : "SUBSTITUTE";
            }
            assignments.add(new Assignment(station, orderedPortSet(stage.requiredPorts()), count, deviation, reason));
        }
        return new DispatchResult(assignments, "", deviations, diagnostics);
    }

    private Evaluation evaluate(Station station, DispatchRequest request, StageRequirements requirements,
            Set<String> activeClaimPorts, Set<String> energyPorts, Map<String, List<GroupConstraint>> groupsByPort,
            Map<String, Integer> activeClaimsByGroup) {
        if (request.referencePos() != null && station.pos().dimension() != request.referencePos().dimension()) {
            return Evaluation.reject("UNAVAILABLE");
        }
        if (station.active()) {
            return Evaluation.reject("OCCUPIED");
        }
        if (station.structure() != TriState.YES) {
            return Evaluation.reject(station.structure() == TriState.UNKNOWN ? "UNKNOWN" : "UNAVAILABLE");
        }
        if (station.maintenance() != TriState.YES) {
            return Evaluation.reject(station.maintenance() == TriState.UNKNOWN ? "UNKNOWN" : "UNAVAILABLE");
        }
        MachineCapability capability = station.capability();
        if (requirements.requirePowered() && !capability.powered()) {
            return Evaluation.reject("CAPABILITY");
        }
        if (capability.evidence() == Evidence.UNKNOWN) {
            return Evaluation.reject("UNKNOWN");
        }
        if (capability.evidence() == Evidence.UNVERIFIED && !request.policy().allowUnverifiedStations()) {
            return Evaluation.reject("UNKNOWN");
        }
        if (requirements.machineGroup() != null
                && !station.spec().machineGroup().equals(requirements.machineGroup())
                && !capability.recipeGroups().contains(requirements.machineGroup())) {
            return Evaluation.reject("CAPABILITY");
        }
        if (requirements.recipeKind() != null && !station.spec().recipeKinds().contains(requirements.recipeKind())) {
            return Evaluation.reject("CAPABILITY");
        }
        if (requirements.minTier() > 0
                && (capability.tier() < requirements.minTier() || station.spec().maxTier() < requirements.minTier())) {
            return Evaluation.reject("CAPABILITY");
        }
        if (requirements.minHeatK() > 0 && capability.heatK() < requirements.minHeatK()) {
            return Evaluation.reject("CAPABILITY");
        }
        if (requirements.cleanroom() && !capability.cleanroom()) {
            return Evaluation.reject("CAPABILITY");
        }
        if (requirements.circuit() != null && !capability.circuits().contains(requirements.circuit())) {
            return Evaluation.reject("CAPABILITY");
        }
        for (PortId port : sortedPorts(request.stage().requiredPorts())) {
            PortRef ref = portRef(request.topology(), port);
            if (ref == null) {
                return Evaluation.reject("PORT");
            }
            if (!ref.owners().contains(station.id())) {
                return Evaluation.reject("PORT");
            }
            boolean energyPort = energyPorts.contains(port.value());
            if (!energyPort) {
                if (activeClaimPorts.contains(port.value()) || !ref.occupiedBy().isEmpty()) {
                    return Evaluation.reject("PORT");
                }
            }
        }
        return Evaluation.ok();
    }

    private static String selectionConflict(Candidate candidate, DispatchRequest request, DispatchPolicy policy,
            Map<String, Integer> activeClaimsByGroup, Map<String, List<GroupConstraint>> groupsByPort,
            Map<String, Integer> selectedGroupUse, Set<String> usedPorts) {
        Set<String> countedGroups = new TreeSet<>();
        for (PortId port : sortedPorts(request.stage().requiredPorts())) {
            String value = port.value();
            if (usedPorts.contains(value)) {
                return "PORT";
            }
            for (GroupConstraint constraint : groupsByPort.getOrDefault(value, List.of())) {
                if (constraint.kind() == SharedKind.ENERGY) {
                    if (activeClaimsByGroup.getOrDefault(constraint.key(), 0)
                            + selectedGroupUse.getOrDefault(constraint.key(), 0) >= constraint.capacity()) {
                        return "PORT";
                    }
                    countedGroups.add(constraint.key());
                } else if (constraint.kind() == SharedKind.OUTPUT_ITEM
                        || constraint.kind() == SharedKind.OUTPUT_FLUID) {
                    if (policy.protectSharedOutputs()) {
                        if (activeClaimsByGroup.getOrDefault(constraint.key(), 0) > 0
                                || selectedGroupUse.getOrDefault(constraint.key(), 0) > 0) {
                            return "PORT";
                        }
                        countedGroups.add(constraint.key());
                    }
                } else if (activeClaimsByGroup.getOrDefault(constraint.key(), 0)
                        + selectedGroupUse.getOrDefault(constraint.key(), 0) >= constraint.capacity()) {
                    return "PORT";
                } else {
                    countedGroups.add(constraint.key());
                }
            }
        }
        return null;
    }

    private static void commitSelection(Candidate candidate, DispatchRequest request,
            Map<String, Integer> activeClaimsByGroup, Map<String, List<GroupConstraint>> groupsByPort,
            Map<String, Integer> selectedGroupUse, Set<String> usedPorts, Set<String> energyPorts) {
        Set<String> countedGroups = new TreeSet<>();
        for (PortId port : sortedPorts(request.stage().requiredPorts())) {
            String value = port.value();
            if (!energyPorts.contains(value)) {
                usedPorts.add(value);
            }
            for (GroupConstraint constraint : groupsByPort.getOrDefault(value, List.of())) {
                if (constraint.kind() == SharedKind.OUTPUT_ITEM || constraint.kind() == SharedKind.OUTPUT_FLUID) {
                    if (request.policy().protectSharedOutputs()) {
                        countedGroups.add(constraint.key());
                    }
                } else {
                    countedGroups.add(constraint.key());
                }
            }
        }
        for (String group : countedGroups) {
            selectedGroupUse.merge(group, 1, Integer::sum);
        }
    }

    private static Map<String, List<GroupConstraint>> groupConstraints(DispatchRequest request,
            Map<String, Integer> activeClaimsByGroup) {
        Map<String, List<GroupConstraint>> byPort = new TreeMap<>();
        SharedGroupRegistry registry = request.sharedGroups();
        if (registry != null) {
            for (SharedGroup group : registry.groups()) {
                GroupConstraint constraint = new GroupConstraint("reg:" + group.groupId(), group.kind(),
                        group.capacity());
                for (String port : group.ports()) {
                    byPort.computeIfAbsent(port, ignored -> new ArrayList<>()).add(constraint);
                }
            }
        }
        for (SharedPortGroup group : request.topology().groups()) {
            String key = "topo:" + group.groupId();
            int activeTopologyClaims = 0;
            for (PortClaim claim : request.claims()) {
                if (claim.state() == com.gtnhrts.rts.api.plan.ClaimState.RELEASED) {
                    continue;
                }
                for (PortId port : group.sharedOutputs()) {
                    if (claim.ports().contains(port.value())) {
                        activeTopologyClaims++;
                        break;
                    }
                }
            }
            if (activeTopologyClaims > 0) {
                activeClaimsByGroup.put(key, activeTopologyClaims);
            }
            for (PortId port : group.sharedOutputs()) {
                byPort.computeIfAbsent(port.value(), ignored -> new ArrayList<>()).add(
                        new GroupConstraint(key, SharedKind.OUTPUT_ITEM, 1));
            }
        }
        return byPort;
    }

    private static Set<String> energyPorts(DispatchRequest request) {
        Set<String> ports = new TreeSet<>();
        SharedGroupRegistry registry = request.sharedGroups();
        if (registry != null) {
            for (SharedGroup group : registry.groups()) {
                if (group.kind() == SharedKind.ENERGY) {
                    ports.addAll(group.ports());
                }
            }
        }
        for (SharedPortGroup group : request.topology().groups()) {
            for (PortId port : group.sharedEnergy()) {
                ports.add(port.value());
            }
        }
        return ports;
    }

    private static PortRef portRef(PortTopology topology, PortId id) {
        for (PortRef ref : topology.ports()) {
            if (ref.id().equals(id)) {
                return ref;
            }
        }
        return null;
    }

    private static long distance(DispatchRequest request, Station station) {
        if (request.referencePos() == null) {
            return 0L;
        }
        if (request.referencePos().dimension() != station.pos().dimension()) {
            return Long.MAX_VALUE;
        }
        return Math.abs((long) request.referencePos().pos().x() - station.pos().pos().x())
                + Math.abs((long) request.referencePos().pos().y() - station.pos().pos().y())
                + Math.abs((long) request.referencePos().pos().z() - station.pos().pos().z());
    }

    private static String waitingFromReject(String reject) {
        if ("OCCUPIED".equals(reject)) {
            return "WAIT_OCCUPIED";
        }
        if ("PORT".equals(reject)) {
            return "WAIT_PORT";
        }
        return "NEED_REPLAN";
    }

    private static List<PortId> sortedPorts(Set<PortId> source) {
        List<PortId> sorted = new ArrayList<>(source);
        sorted.sort(Comparator.comparing(PortId::value));
        return List.copyOf(sorted);
    }

    private static Set<PortId> orderedPortSet(Set<PortId> source) {
        return java.util.Collections.unmodifiableSet(new LinkedHashSet<>(sortedPorts(source)));
    }

    private static DispatchResult noAssignment(DispatchRequest request, String waitingReason,
            List<PlanDiagnostic> diagnostics) {
        addDiagnostic(diagnostics, request.stage(), waitingReason, request.stage().stageId());
        return new DispatchResult(List.of(), waitingReason, List.of(), diagnostics);
    }

    private static void addDiagnostic(List<PlanDiagnostic> target, PlanStage stage, String reason, String nodeKey) {
        String key = DIAG_PREFIX + reason.toLowerCase(Locale.ROOT);
        target.add(new PlanDiagnostic(DIAGNOSTIC_CODE, PlanSeverity.WARN, key,
                Map.of("stageIndex", stage.index(), "reason", reason), stage.index(), nodeKey));
    }
}
