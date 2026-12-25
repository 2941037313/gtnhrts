package com.gtnhrts.rts.automation.storage.lp;

import com.gtnhrts.rts.api.interact.WindowIdentity;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageProvider;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Read-only {@code lp.request_table} StorageProvider with an in-memory binding directory.
 * Only a bound table with confirmed window identity, exactly 27 slots and no diagnostic yields a
 * CONFIRMED snapshot. Unconfirmed/predicted/mismatched/incomplete layout is UNKNOWN with a frozen
 * code. It never clicks, opens, sends, cancels, deletes or writes any LP/order state.
 */
public final class LpRequestTableProvider implements StorageProvider {

    private static final StorageId INVALID_ID = new StorageId("lp.invalid");

    private final LpRequestTableGateway gateway;
    private final Map<StorageId, LpRequestTableRef> bindings = new HashMap<>();
    private final Map<StorageId, Long> revisions = new HashMap<>();

    public LpRequestTableProvider(LpRequestTableGateway gateway) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
    }

    /** Binds only a canonical table ref (deterministic id); duplicate equivalent bind is idempotent. */
    public boolean bind(LpRequestTableRef ref) {
        if (ref == null || !ref.storageId().equals(LpRequestTableRef.storageIdFor(ref.pos(), ref.tableType()))) {
            return false;
        }
        LpRequestTableRef existing = bindings.get(ref.storageId());
        if (existing != null) {
            return existing.equals(ref);
        }
        bindings.put(ref.storageId(), ref);
        return true;
    }

    public boolean unbind(StorageId id) {
        return id != null && bindings.remove(id) != null;
    }

    public Map<StorageId, LpRequestTableRef> bindings() {
        return Collections.unmodifiableMap(new HashMap<>(bindings));
    }

    @Override
    public String providerId() {
        return LpCodes.PROVIDER_ID;
    }

    @Override
    public boolean supports(StorageRef ref) {
        return ref != null && ref.id() != null && LpCodes.PROVIDER_ID.equals(ref.providerId())
                && bindings.containsKey(ref.id());
    }

    @Override
    public synchronized StorageSnapshot read(StorageRef ref, long tick) {
        if (ref == null || ref.id() == null) {
            return unknown(INVALID_ID, tick, 0L, LpCodes.EXEC_021);
        }
        StorageId id = ref.id();
        long prior = revisions.getOrDefault(id, 0L);
        if (!LpCodes.PROVIDER_ID.equals(ref.providerId())) {
            return unknown(id, tick, prior, LpCodes.RES_005);
        }
        LpRequestTableRef bound = bindings.get(id);
        if (bound == null || tick < 0L) {
            return unknown(id, tick, prior, LpCodes.EXEC_021);
        }
        if (!bound.storageId().equals(LpRequestTableRef.storageIdFor(bound.pos(), bound.tableType()))) {
            return unknown(id, tick, prior, LpCodes.EXEC_021);
        }
        Optional<LpRequestTableGateway.LpTableObservation> observed;
        try {
            observed = gateway.observe(ref, tick);
        } catch (Throwable failure) {
            if (failure instanceof VirtualMachineError || failure instanceof ThreadDeath) {
                if (failure instanceof Error error) {
                    throw error;
                }
            }
            return unknown(id, tick, prior, LpCodes.EXEC_021);
        }
        if (observed == null || observed.isEmpty()) {
            return unknown(id, tick, prior, LpCodes.EXEC_021);
        }
        LpRequestTableGateway.LpTableObservation table = observed.get();
        if (!table.table().equals(bound)) {
            return unknown(id, tick, prior, LpCodes.RES_005);
        }
        if (!table.diagnosticCode().isEmpty()) {
            return unknown(id, tick, prior, table.diagnosticCode());
        }
        if (!table.windowConfirmed() || !validWindow(table.window(), bound) || table.slotCount() != LpCodes.SLOT_COUNT) {
            return unknown(id, tick, prior, LpCodes.RES_005);
        }
        long revision = prior == Long.MAX_VALUE ? prior : prior + 1L;
        if (revision == prior && prior == Long.MAX_VALUE) {
            return unknown(id, tick, prior, LpCodes.RES_013);
        }
        revisions.put(id, revision);
        List<StorageEntry> entries = new ArrayList<>();
        for (LpRequestTableGateway.Slot slot : table.slots()) {
            if (slot.index() < 0 || slot.index() >= LpCodes.SLOT_COUNT) {
                return unknown(id, tick, prior, LpCodes.RES_005);
            }
            entries.add(new StorageEntry(new SlotRef(id, slot.index()), slot.key(), slot.count(),
                    slot.key().unit(), 0, Confidence.CONFIRMED, tick));
        }
        return new StorageSnapshot(id, tick, revision, Source.LP_REQUEST_TABLE, Confidence.CONFIRMED,
                entries, List.of());
    }

    private static boolean validWindow(WindowIdentity window, LpRequestTableRef ref) {
        return window != null && window.windowId() > 0 && window.openSeq() > 0 && window.slotCount() == LpCodes.SLOT_COUNT
                && !window.layoutDigest().isBlank() && window.layoutDigest().length() <= 256
                && window.layoutDigest().chars().noneMatch(c -> c < 0x20 || c == 0x7f)
                && window.target().equals(ref.pos()) && window.containerType().equals(ref.tableType());
    }

    private static StorageSnapshot unknown(StorageId id, long tick, long revision, String code) {
        String safe = LpCodes.isDiagnosticCode(code) ? code : LpCodes.EXEC_021;
        return new StorageSnapshot(id, Math.max(tick, 0L), revision, Source.LP_REQUEST_TABLE,
                Confidence.UNKNOWN, List.of(), List.of(safe));
    }
}
