package com.gtnhrts.rts.test.core.ledger.testkit;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.ledger.ReservationRequest;
import com.gtnhrts.rts.api.ledger.ReservationKind;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.MatchMode;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.resource.Unit;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

/** Deterministic values and fixture builders shared by pure ledger tests. */
public final class LedgerFixtures {

    private LedgerFixtures() {
    }

    public static ScopeId scope() {
        return ScopeId.solo("ledger-test-save");
    }

    public static TaskId task(int n) {
        return TaskId.of(UUID.nameUUIDFromBytes(("ledger-task-" + n).getBytes(StandardCharsets.UTF_8)));
    }

    public static ItemKey item(String id, int meta) {
        return ItemKey.of(id, meta, "");
    }

    public static FluidKey fluid(String name) {
        return FluidKey.of(name, "");
    }

    public static StorageId storage(String name) {
        return new StorageId(name);
    }

    public static SlotRef slot(String storage, int index) {
        return new SlotRef(storage(storage), index);
    }

    public static StorageEntry entry(SlotRef slot, ResourceKey key, long amount, Confidence confidence) {
        return new StorageEntry(slot, key, amount, key.unit(), 0, confidence, 1L);
    }

    public static StorageSnapshot snapshot(StorageId id, long revision, Confidence confidence,
            StorageEntry... entries) {
        return new StorageSnapshot(id, 10L + revision, revision, Source.CONTAINER, confidence,
                List.of(entries), List.of());
    }

    public static ReservationRequest request(TaskId task, ReservationKind kind, MatchMode mode,
            ResourceKey key, long amount, SlotRef slot, boolean wholeUnitOnly, long ttlTicks) {
        Unit unit = key.unit();
        return new ReservationRequest(task, kind, mode, new ResourceAmount(key, amount, unit),
                slot, wholeUnitOnly, ttlTicks);
    }

    public static ReservationRequest stock(TaskId task, SlotRef slot, ItemKey key, long amount) {
        return request(task, ReservationKind.STOCK, MatchMode.EXACT, key, amount, slot, false, 0L);
    }

    public static FakeTaskLookup tasks(ScopeId scope, TaskId... ids) {
        FakeTaskLookup tasks = new FakeTaskLookup();
        for (TaskId id : ids) {
            tasks.add(id, scope, TaskState.RUNNING);
        }
        return tasks;
    }
}
