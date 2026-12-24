package com.gtnhrts.rts.core.command;

import com.gtnhrts.rts.api.module.ModuleState;
import java.util.List;
import java.util.Objects;

/** Read-only supplier of live module status rows for {@code rts2.status}. */
@FunctionalInterface
public interface StatusSource {

    List<StatusRow> rows();

    /** One live module status row; {@code reasonCode} may be null or empty when healthy. */
    record StatusRow(String id, String version, ModuleState state, String reasonCode) {

        public StatusRow {
            Objects.requireNonNull(id, "id");
            if (id.isEmpty()) {
                throw new IllegalArgumentException("id must not be empty");
            }
            Objects.requireNonNull(version, "version");
            Objects.requireNonNull(state, "state");
        }
    }
}
