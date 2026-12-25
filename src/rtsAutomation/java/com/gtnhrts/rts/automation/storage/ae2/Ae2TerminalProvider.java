package com.gtnhrts.rts.automation.storage.ae2;

import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageProvider;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Read-only {@code ae2.terminal} StorageProvider. Every read re-observes through the gateway
 * (never fills unknown from cache), increments its snapshot revision only for accepted new
 * observations, and commits only CONFIRMED snapshots to {@link Ae2TerminalCache}. It cannot open/
 * click/close windows, submit AE2 requests or withdraw items. Main-thread, single writer per id.
 */
public final class Ae2TerminalProvider implements StorageProvider {

    private static final StorageId INVALID_ID = new StorageId("ae2.invalid");

    private final Ae2TerminalGateway gateway;
    private final Ae2TerminalCatalog catalog;
    private final Ae2TerminalCache cache;
    private final Map<StorageId, Long> revisions = new HashMap<>();
    private final Map<StorageId, Long> lastObservationRevisions = new HashMap<>();
    private final Map<StorageId, Ae2SyncState> states = new HashMap<>();
    private final Map<StorageId, Long> stateTicks = new HashMap<>();

    public Ae2TerminalProvider(Ae2TerminalGateway gateway, Ae2TerminalCatalog catalog, Ae2TerminalCache cache) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.cache = Objects.requireNonNull(cache, "cache");
    }

    @Override
    public String providerId() {
        return Ae2Codes.PROVIDER_ID;
    }

    public Ae2TerminalCatalog catalog() {
        return catalog;
    }

    public Ae2TerminalCache cache() {
        return cache;
    }

    public Ae2TerminalProbe probe() {
        return new Ae2TerminalProbe(this);
    }

    @Override
    public boolean supports(StorageRef ref) {
        if (ref == null || ref.id() == null || !Ae2Codes.PROVIDER_ID.equals(ref.providerId())) {
            return false;
        }
        Ae2TerminalIdentity bound = catalog.find(ref.id()).orElse(null);
        if (bound == null || !bound.terminal().supported()) {
            return false;
        }
        try {
            return gateway.matches(ref, bound);
        } catch (Throwable failure) {
            if (failure instanceof VirtualMachineError || failure instanceof ThreadDeath) {
                if (failure instanceof Error error) {
                    throw error;
                }
            }
            return false;
        }
    }

    /**
     * Re-observes the terminal and returns immutable CONFIRMED facts only for STABLE/
     * EMPTY_CONFIRMED observations that pass identity/gateway checks. All other paths return a
     * conservative UNKNOWN snapshot with empty entries and frozen diagnostic codes.
     */
    @Override
    public synchronized StorageSnapshot read(StorageRef ref, long tick) {
        if (ref == null || ref.id() == null) {
            return unknown(INVALID_ID, Math.max(tick, 0L), 0L, Ae2Codes.RTS_RES_003);
        }
        StorageId id = ref.id();
        long prior = revisions.getOrDefault(id, 0L);
        if (!Ae2Codes.PROVIDER_ID.equals(ref.providerId())) {
            return unknown(id, Math.max(tick, 0L), prior, Ae2Codes.RTS_RES_003);
        }
        if (tick < 0L) {
            return unknown(id, 0L, prior, Ae2Codes.RTS_RES_013);
        }
        Ae2TerminalIdentity bound = catalog.find(id).orElse(null);
        if (bound != null && !bound.terminal().supported()) {
            recordState(id, Ae2SyncState.UNAVAILABLE, tick);
            return unknown(id, tick, prior, Ae2Codes.RTS_RES_003);
        }
        Optional<Ae2TerminalObservation> observed;
        try {
            observed = gateway.observe(ref, tick);
        } catch (Throwable failure) {
            if (failure instanceof VirtualMachineError || failure instanceof ThreadDeath) {
                if (failure instanceof Error error) {
                    throw error;
                }
            }
            recordState(id, Ae2SyncState.UNAVAILABLE, tick);
            return unknown(id, tick, prior, Ae2Codes.RTS_RES_003);
        }
        if (observed == null || observed.isEmpty()) {
            recordState(id, Ae2SyncState.UNBOUND, tick);
            return unknown(id, tick, prior, Ae2Codes.RTS_RES_013);
        }
        Ae2TerminalObservation observation = observed.get();
        Long lastObserved = lastObservationRevisions.get(id);
        boolean confirmedState = observation.state() == Ae2SyncState.STABLE
                || observation.state() == Ae2SyncState.EMPTY_CONFIRMED;
        if (confirmedState && lastObserved != null && observation.revision() < lastObserved) {
            // An older inventory revision must never overwrite a newer confirmed state/cache.
            return unknown(id, observation.observedAtTick(), prior, Ae2Codes.RTS_RES_013);
        }
        if (confirmedState) {
            // The gateway may bind its catalog during observe (e.g. Ae2TerminalBridge); refresh
            // the bound identity before validating the confirmed observation.
            bound = catalog.find(id).orElse(null);
            if (bound == null) {
                recordState(id, Ae2SyncState.UNBOUND, tick);
                return unknown(id, observation.observedAtTick(), prior, Ae2Codes.RTS_RES_013);
            }
            Ae2TerminalIdentity identity = observation.identity();
            boolean identityMatches = identity != null && identity.storageId().equals(id)
                    && identity.grid().equals(bound.grid())
                    && identity.terminal().terminalType().equals(bound.terminal().terminalType())
                    && identity.bindingSeq() >= bound.bindingSeq();
            boolean gatewayMatches = false;
            if (identityMatches) {
                try {
                    gatewayMatches = gateway.matches(ref, identity);
                } catch (Throwable failure) {
                    if (failure instanceof VirtualMachineError || failure instanceof ThreadDeath) {
                        if (failure instanceof Error error) {
                            throw error;
                        }
                    }
                    gatewayMatches = false;
                }
            }
            if (!identityMatches || !gatewayMatches) {
                recordState(id, Ae2SyncState.UNBOUND, tick);
                return unknown(id, observation.observedAtTick(), prior,
                        identityMatches ? Ae2Codes.RTS_RES_005 : Ae2Codes.RTS_RES_013);
            }
            if (prior == Long.MAX_VALUE) {
                return unknown(id, observation.observedAtTick(), prior, Ae2Codes.RTS_RES_013);
            }
            long revision = prior + 1L;
            revisions.put(id, revision);
            if (lastObserved == null || observation.revision() > lastObserved) {
                lastObservationRevisions.put(id, observation.revision());
            }
            List<StorageEntry> entries = new ArrayList<>();
            if (observation.state() == Ae2SyncState.STABLE) {
                SlotRef slot = new SlotRef(id, -1);
                for (Ae2Entry entry : observation.entries()) {
                    entries.add(new StorageEntry(slot, entry.key(), entry.count(), entry.key().unit(), 0,
                            Confidence.CONFIRMED, observation.observedAtTick()));
                }
            }
            StorageSnapshot snapshot = new StorageSnapshot(id, observation.observedAtTick(), revision,
                    Source.AE2_TERMINAL, Confidence.CONFIRMED, entries, List.of());
            if (!cache.commit(identity, snapshot)) {
                recordState(id, Ae2SyncState.UNBOUND, tick);
                return unknown(id, observation.observedAtTick(), revision, Ae2Codes.RTS_RES_013);
            }
            recordState(id, observation.state(), observation.observedAtTick());
            return snapshot;
        }

        // Non-confirmed observation: UNKNOWN snapshot, never cache; still update probe state and
        // revision for an accepted new observation. An UNKNOWN observation never clears the cache.
        long revision;
        if (prior == Long.MAX_VALUE) {
            revision = prior;
        } else {
            revision = prior + 1L;
            revisions.put(id, revision);
        }
        if (lastObserved == null || observation.revision() > lastObserved) {
            lastObservationRevisions.put(id, observation.revision());
        }
        recordState(id, observation.state(), observation.observedAtTick());
        List<String> diagnostics = Ae2Codes.snapshotDiagnosticCodes(observation.state(),
                observation.diagnosticCode());
        return new StorageSnapshot(id, observation.observedAtTick(), revision, Source.AE2_TERMINAL,
                Confidence.UNKNOWN, List.of(), diagnostics);
    }

    Ae2SyncState probeState(StorageId id) {
        if (id == null) {
            return Ae2SyncState.UNBOUND;
        }
        return states.getOrDefault(id, Ae2SyncState.UNBOUND);
    }

    boolean emptyConfirmed(StorageId id) {
        return id != null && states.get(id) == Ae2SyncState.EMPTY_CONFIRMED;
    }

    boolean canWithdraw(StorageId id, long tick) {
        if (id == null || tick < 0L || states.get(id) != Ae2SyncState.STABLE) {
            return false;
        }
        Long stateTick = stateTicks.get(id);
        if (stateTick == null || stateTick > tick) {
            return false;
        }
        Ae2TerminalIdentity bound = catalog.find(id).orElse(null);
        if (bound == null || !bound.terminal().supported()) {
            return false;
        }
        Optional<StorageSnapshot> cached = cache.get(bound);
        if (cached.isEmpty() || cached.get().confidence() != Confidence.CONFIRMED
                || cached.get().source() != Source.AE2_TERMINAL || cached.get().entries().isEmpty()) {
            return false;
        }
        StorageRef ref = new StorageRef(id, Ae2Codes.PROVIDER_ID);
        try {
            return gateway.matches(ref, bound);
        } catch (Throwable failure) {
            if (failure instanceof VirtualMachineError || failure instanceof ThreadDeath) {
                if (failure instanceof Error error) {
                    throw error;
                }
            }
            return false;
        }
    }

    private void recordState(StorageId id, Ae2SyncState state, long tick) {
        states.put(id, state);
        stateTicks.put(id, tick);
    }

    private static StorageSnapshot unknown(StorageId id, long observedAt, long revision, String code) {
        String safeCode = Ae2Codes.isAllowedDiagnostic(code) ? code : Ae2Codes.RTS_RES_013;
        return new StorageSnapshot(id, Math.max(observedAt, 0L), revision, Source.AE2_TERMINAL,
                Confidence.UNKNOWN, List.of(), List.of(safeCode));
    }
}
