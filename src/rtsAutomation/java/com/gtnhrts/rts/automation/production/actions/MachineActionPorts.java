package com.gtnhrts.rts.automation.production.actions;

import com.gtnhrts.rts.api.interact.InteractionPort;
import com.gtnhrts.rts.api.plan.MachinePhase;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.plan.OutputOwner;
import com.gtnhrts.rts.api.storage.StorageProvider;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.storage.StorageService;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.api.world.WorldQuery;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Read-only dependency facade. Frozen C02 exposes only snapshot reads and C03/P046 expose no typed
 * machine read/action primitive; MachineTelemetry and MachineActuator are package-internal neutral
 * seams (not API, no Minecraft). Hosts must bind them to P041/P046; absence fails closed.
 */
public final class MachineActionPorts {
    private final InteractionPort interaction;
    private final StorageService storage;
    private final StorageProvider provider;
    private final WorldQuery world;
    private final PlayerControl control;
    private final MachineTelemetry telemetry;
    private final MachineActuator actuator;

    public MachineActionPorts(InteractionPort interaction, StorageService storage, StorageProvider provider,
            WorldQuery world, PlayerControl control, MachineTelemetry telemetry, MachineActuator actuator) {
        this.interaction = Objects.requireNonNull(interaction, "interaction");
        this.storage = Objects.requireNonNull(storage, "storage");
        this.provider = Objects.requireNonNull(provider, "provider");
        this.world = Objects.requireNonNull(world, "world");
        this.control = Objects.requireNonNull(control, "control");
        this.telemetry = Objects.requireNonNull(telemetry, "telemetry");
        this.actuator = Objects.requireNonNull(actuator, "actuator");
    }

    public InteractionPort interaction() { return interaction; }
    public StorageService storage() { return storage; }
    public StorageProvider provider() { return provider; }
    public WorldQuery world() { return world; }
    public PlayerControl control() { return control; }
    public MachineActuator actuator() { return actuator; }

    Optional<MachineObservation> observe(String stationId) {
        try {
            Optional<MachineObservation> observed = telemetry.observe(stationId);
            return observed == null ? Optional.empty() : observed;
        } catch (RuntimeException unavailable) {
            return Optional.empty();
        }
    }

    /** Fresh read only; cached snapshots are never evidence for execution. */
    Optional<StorageSnapshot> readSource(StorageRef ref, long tick) {
        if (ref == null) return Optional.empty();
        try {
            StorageSnapshot fresh = storage.snapshot(ref);
            if (fresh == null && provider.supports(ref)) fresh = provider.read(ref, tick);
            return Optional.ofNullable(fresh);
        } catch (RuntimeException unavailable) {
            return Optional.empty();
        }
    }

    /**
     * Neutral read-only machine observation. All maps are canonical key -> observed amount; outputs
     * are aggregate observed outputs, not ownership reservations. Unknown must have available=false.
     */
    public record MachineObservation(String stationId, boolean available, boolean structureOk,
            boolean maintenanceOk, boolean powered, String machineId, int tier, int heatK, boolean cleanroom,
            MachinePhase phase, boolean running, String recipeRef, boolean recipeMatches, int progress,
            Map<String, Integer> inputs, Map<String, Integer> outputs, Set<Integer> availableCircuits,
            boolean outputCapacityAvailable, boolean outputBlocked, String blocker,
            Map<String, String> configuration, OutputOwner outputOwner, Set<String> explicitSharedGroups,
            String lastActionId, long revision) {
        public MachineObservation {
            if (stationId == null || stationId.isBlank() || machineId == null || machineId.isBlank()
                    || recipeRef == null || tier < 0 || heatK < 0 || progress < 0 || revision < 0) {
                throw new IllegalArgumentException("machine observation");
            }
            Objects.requireNonNull(phase, "phase");
            inputs = copyCounts(inputs, "inputs");
            outputs = copyCounts(outputs, "outputs");
            availableCircuits = Set.copyOf(Objects.requireNonNull(availableCircuits, "availableCircuits"));
            configuration = Map.copyOf(Objects.requireNonNull(configuration, "configuration"));
            blocker = blocker == null ? "" : blocker;
            lastActionId = lastActionId == null ? "" : lastActionId;
            explicitSharedGroups = Set.copyOf(Objects.requireNonNull(explicitSharedGroups, "explicitSharedGroups"));
        }

        private static Map<String, Integer> copyCounts(Map<String, Integer> source, String name) {
            Objects.requireNonNull(source, name);
            LinkedHashMap<String, Integer> copy = new LinkedHashMap<>();
            for (Map.Entry<String, Integer> entry : source.entrySet()) {
                String key = Objects.requireNonNull(entry.getKey(), name + " key");
                Integer count = Objects.requireNonNull(entry.getValue(), name + " value");
                if (key.isBlank() || count < 0) throw new IllegalArgumentException(name);
                if (count > 0) copy.put(key, count);
            }
            return Collections.unmodifiableMap(copy);
        }
    }

    /** Package-internal neutral telemetry seam; host real MC/P046 binding is not yet implemented. */
    @FunctionalInterface
    public interface MachineTelemetry {
        Optional<MachineObservation> observe(String stationId);
    }

    /** Result reported by the neutral transport adapter; APPLIED is still verified by fresh readback. */
    public record Actuation(Status status, Map<String, Integer> observed, ActionEvidence evidence, String code) {
        public enum Status { APPLIED, REJECTED, UNCERTAIN }
        public Actuation {
            Objects.requireNonNull(status, "status");
            observed = Map.copyOf(Objects.requireNonNull(observed, "observed"));
            evidence = evidence == null ? ActionEvidence.empty() : evidence;
            code = code == null ? "" : code;
        }
        public static Actuation applied(Map<String, Integer> observed, ActionEvidence evidence) {
            return new Actuation(Status.APPLIED, observed, evidence, "");
        }
        public static Actuation uncertain(ActionEvidence evidence) {
            return new Actuation(Status.UNCERTAIN, Map.of(), evidence, "");
        }
        public static Actuation rejected(String code, ActionEvidence evidence) {
            return new Actuation(Status.REJECTED, Map.of(), evidence, code);
        }
    }

    /**
     * Package-internal neutral action seam. The executor calls it only after guards/claims/plans.
     * It never carries retries or schedulers; real P041/P046 host adapter is not yet implemented.
     */
    @FunctionalInterface
    public interface MachineActuator {
        Actuation perform(MachineActionKind kind, MachineActionRequest request, String key, int amount,
                Map<String, String> configuration);
    }
}
