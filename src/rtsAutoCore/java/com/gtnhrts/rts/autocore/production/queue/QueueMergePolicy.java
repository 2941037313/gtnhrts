package com.gtnhrts.rts.autocore.production.queue;

import com.gtnhrts.rts.api.plan.ProductionQueue;
import com.gtnhrts.rts.api.plan.QueueEntry;
import com.gtnhrts.rts.api.plan.QueueEntryState;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Pure enqueue validation, idle merge and tag/pin canonicalization. */
public final class QueueMergePolicy {

    public record EnqueuePlan(boolean accepted, ProductionQueueModel.State state, QueueEntry entry,
            String code, String reason) {
        public EnqueuePlan {
            if (!accepted && code == null) {
                throw new IllegalArgumentException("rejected enqueue requires code");
            }
        }
    }

    private QueueMergePolicy() {
    }

    public static EnqueuePlan enqueue(ProductionQueueModel.State state, String entryId,
            String targetKey, String displayKey, int count, List<String> tags, boolean manualTree,
            Map<String, String> pins, boolean pinned) {
        if (!validText(entryId) || !validText(targetKey) || count <= 0 || tags == null || pins == null) {
            return reject(state, QueueLockPolicy.ILLEGAL, "invalid_enqueue");
        }
        String display = displayKey == null || displayKey.isBlank() ? targetKey : displayKey;
        if (!validPins(pins)) {
            return reject(state, QueueLockPolicy.ILLEGAL, "invalid_pins");
        }
        List<String> cleanTags = new ArrayList<>();
        for (String tag : tags) {
            if (tag == null || tag.isBlank()) {
                return reject(state, QueueLockPolicy.ILLEGAL, "invalid_tag");
            }
            cleanTags.add(tag);
        }
        LinkedHashMap<String, String> cleanPins = canonicalPins(pins);
        ProductionQueue queue = state.queue();
        if (queue.entries().size() >= Integer.MAX_VALUE) {
            return reject(state, QueueLockPolicy.ILLEGAL, "queue_full");
        }
        QueueEntry candidate = null;
        if (!pinned && !manualTree && cleanPins.isEmpty()) {
            for (QueueEntry entry : queue.entries()) {
                if (entry.state() == QueueEntryState.QUEUED && entry.targetKey().equals(targetKey)
                        && !entry.manualTree() && entry.pins().isEmpty()) {
                    candidate = entry;
                    break;
                }
            }
        }
        if (candidate != null) {
            long total = (long) candidate.count() + count;
            if (total > Integer.MAX_VALUE) {
                return reject(state, QueueLockPolicy.ILLEGAL, "count_overflow");
            }
            List<String> mergedTags = mergeTags(candidate.tags(), cleanTags);
            QueueEntry merged = new QueueEntry(candidate.entryId(), candidate.targetKey(),
                    candidate.displayKey(), (int) total, mergedTags, false, Map.of(),
                    candidate.confirmedDone(), candidate.state(), candidate.orderIndex());
            List<QueueEntry> entries = ProductionQueueModel.replaceAt(queue, candidate.orderIndex(),
                    merged);
            ProductionQueue next = new ProductionQueue(queue.queueId(), queue.scope(),
                    queue.selectedEntryId(), entries, queue.running(), queue.paused(),
                    queue.revision() + 1L);
            return new EnqueuePlan(true, new ProductionQueueModel.State(next, state.orderBindings()),
                    merged, null, null);
        }
        QueueEntry created = new QueueEntry(entryId, targetKey, display, count, List.copyOf(cleanTags),
                manualTree, Collections.unmodifiableMap(cleanPins), 0, QueueEntryState.QUEUED,
                queue.entries().size());
        List<QueueEntry> entries = new ArrayList<>(queue.entries());
        entries.add(created);
        ProductionQueue next = new ProductionQueue(queue.queueId(), queue.scope(),
                queue.selectedEntryId(), entries, queue.running(), queue.paused(),
                queue.revision() + 1L);
        return new EnqueuePlan(true, new ProductionQueueModel.State(next, state.orderBindings()),
                created, null, null);
    }

    public static List<String> mergeTags(List<String> existing, List<String> added) {
        ArrayList<String> merged = new ArrayList<>(existing);
        for (String tag : added) {
            if (!merged.contains(tag)) {
                merged.add(tag);
            }
        }
        return List.copyOf(merged);
    }

    public static LinkedHashMap<String, String> canonicalPins(Map<String, String> pins) {
        if (!validPins(pins)) {
            throw new IllegalArgumentException("RTS-EXEC-030 invalid pins");
        }
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        pins.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> copy.put(e.getKey(),
                e.getValue()));
        return copy;
    }

    private static boolean validPins(Map<String, String> pins) {
        for (Map.Entry<String, String> pin : pins.entrySet()) {
            if (!validText(pin.getKey()) || !validText(pin.getValue())) {
                return false;
            }
        }
        return true;
    }

    private static boolean validText(String value) {
        return value != null && !value.isBlank();
    }

    private static EnqueuePlan reject(ProductionQueueModel.State state, String code, String reason) {
        return new EnqueuePlan(false, state, null, code, reason);
    }
}
