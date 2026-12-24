package com.gtnhrts.rts.core.task.store;

import com.gtnhrts.rts.core.task.model.TaskDocument;
import java.util.Objects;
import java.util.Optional;

/** Single-document task store seam; adapters implement checksum CAS and fail-closed storage. */
public interface TaskStorePort {

    Optional<StoredTasks> load();

    /** Returns the new checksum; must not mutate stored state when throwing. */
    String save(TaskDocument document, String expectedChecksum);

    record StoredTasks(TaskDocument doc, String checksum) {
        public StoredTasks {
            Objects.requireNonNull(doc, "doc");
            Objects.requireNonNull(checksum, "checksum");
            if (checksum.isEmpty()) {
                throw new IllegalArgumentException("checksum must not be empty");
            }
        }
    }
}
