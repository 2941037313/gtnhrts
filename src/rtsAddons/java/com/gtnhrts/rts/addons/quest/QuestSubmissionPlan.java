package com.gtnhrts.rts.addons.quest;

import java.util.List;
import java.util.Objects;

/** Pure preview: zero consumption, all-or-nothing affordability, explicit irreversible warning. */
public record QuestSubmissionPlan(String requestId, String taskId, QuestAvailability availability,
        QuestTaskState taskState, String revision, List<Consumption> consumption, boolean affordable,
        boolean alreadySatisfied, boolean canExecute, boolean irreversible, String reasonKey) {
    public record Consumption(QuestRequirement.ResourceKind kind, String key, long required, long available,
            long consume, long remainingAfter, long missing, List<String> sources) {
        public Consumption {
            Objects.requireNonNull(kind, "kind");
            if (key == null || key.isBlank()) throw new IllegalArgumentException("resource key required");
            if (required < 0 || available < 0 || consume < 0 || remainingAfter < 0 || missing < 0) {
                throw new IllegalArgumentException("negative consumption");
            }
            sources = List.copyOf(Objects.requireNonNull(sources, "sources"));
        }

        public boolean fullyAvailable() {
            return missing == 0 && consume == required;
        }
    }

    public QuestSubmissionPlan {
        if (requestId == null) requestId = "";
        if (taskId == null) taskId = "";
        Objects.requireNonNull(availability, "availability");
        Objects.requireNonNull(taskState, "state");
        if (revision == null) revision = "";
        consumption = List.copyOf(Objects.requireNonNull(consumption, "consumption"));
        Objects.requireNonNull(reasonKey, "reasonKey");
    }

    public static QuestSubmissionPlan unavailable(String requestId, String taskId, QuestAvailability availability,
            String reasonKey) {
        return new QuestSubmissionPlan(requestId == null || requestId.isBlank() ? "" : requestId,
                taskId == null || taskId.isBlank() ? "" : taskId, availability,
                QuestTaskState.UNKNOWN, "", List.of(), false, false, false, false, reasonKey);
    }
}
