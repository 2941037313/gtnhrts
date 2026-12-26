package com.gtnhrts.rts.addons.quest;

import java.util.List;
import java.util.Optional;

/**
 * Read-only quest/inventory facade. A real BetterQuesting adapter must map public synchronized
 * client-visible state here; absence/version mismatch returns UNAVAILABLE/UNSUPPORTED. Never writes.
 */
public interface QuestBackend {
    QuestAvailability availability();

    Optional<QuestBookView> readBook();

    long available(String taskId, String resourceKey, QuestRequirement.ResourceKind kind);

    List<String> sources(String taskId, String resourceKey, QuestRequirement.ResourceKind kind);
}
