package com.gtnhrts.rts.autocore.production.queue;

import com.gtnhrts.rts.api.plan.ProductionQueue;
import com.gtnhrts.rts.api.plan.QueueEntry;
import com.gtnhrts.rts.api.plan.QueueEntryState;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/** Pure reload sanitizer: all active rows degrade, running is always false and paused true. */
public final class QueueRecoverySanitizer {

    public record Recovered(ProductionQueue queue, List<String> issues) {
        public Recovered {
            Objects.requireNonNull(queue, "queue");
            issues = List.copyOf(Objects.requireNonNull(issues, "issues"));
        }
    }

    private QueueRecoverySanitizer() {
    }

    public static Recovered sanitize(QueuePersistenceModel.Stored stored, String generatedQueueId) {
        Objects.requireNonNull(stored, "stored");
        return sanitize(stored.queue(), stored.issues(), generatedQueueId);
    }

    public static Recovered sanitize(ProductionQueue raw, String generatedQueueId) {
        return sanitize(raw, List.of(), generatedQueueId);
    }

    private static Recovered sanitize(ProductionQueue raw, List<String> priorIssues,
            String generatedQueueId) {
        LinkedHashSet<String> issues = new LinkedHashSet<>(priorIssues);
        String queueId = raw.queueId();
        if (QueuePersistenceModel.MISSING_QUEUE_ID.equals(queueId) || queueId.isBlank()) {
            queueId = generatedQueueId != null && !generatedQueueId.isBlank()
                    ? generatedQueueId
                    : "queue-" + raw.revision() + "-"
                            + Integer.toHexString(raw.scope().toString().hashCode());
            issues.add("missing_queue_id");
        }
        LinkedHashMap<String, QueueEntry> unique = new LinkedHashMap<>();
        for (QueueEntry entry : raw.entries()) {
            if (entry.count() <= 0) {
                issues.add("bad_count:" + entry.entryId());
                continue;
            }
            if (unique.putIfAbsent(entry.entryId(), entry) != null) {
                issues.add("duplicate_entry:" + entry.entryId());
            }
        }
        int activeBefore = 0;
        for (QueueEntry entry : unique.values()) {
            if (ProductionQueueModel.isActive(entry.state())) {
                activeBefore++;
            }
        }
        if (activeBefore > 1) {
            issues.add("multiple_active");
        }
        List<QueueEntry> cleaned = new ArrayList<>();
        for (QueueEntry entry : unique.values()) {
            QueueEntryState state = entry.state();
            int done = Math.max(0, entry.confirmedDone());
            if (done != entry.confirmedDone()) {
                issues.add("negative_confirmed_done:" + entry.entryId());
            }
            if (ProductionQueueModel.isActive(state)) {
                state = QueueEntryState.WAITING_MANUAL;
                issues.add("active_downgraded:" + entry.entryId());
            } else if (state == QueueEntryState.COMPLETED && done < entry.count()) {
                state = QueueEntryState.WAITING_MANUAL;
                issues.add("completed_underproduced:" + entry.entryId());
            }
            cleaned.add(new QueueEntry(entry.entryId(), entry.targetKey(), entry.displayKey(),
                    entry.count(), entry.tags(), entry.manualTree(), entry.pins(), done, state,
                    cleaned.size()));
        }
        String selected = raw.selectedEntryId();
        if (selected != null) {
            QueueEntry chosen = null;
            for (QueueEntry entry : cleaned) {
                if (entry.entryId().equals(selected)) {
                    chosen = entry;
                    break;
                }
            }
            if (chosen == null || chosen.state() != QueueEntryState.WAITING_MANUAL) {
                selected = null;
                issues.add("selected_cleared");
            }
        }
        ProductionQueue queue = new ProductionQueue(queueId, raw.scope(), selected, cleaned, false,
                true, raw.revision());
        return new Recovered(queue, List.copyOf(issues));
    }
}
