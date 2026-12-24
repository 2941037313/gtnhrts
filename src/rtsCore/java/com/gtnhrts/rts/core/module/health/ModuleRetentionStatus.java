package com.gtnhrts.rts.core.module.health;

import com.gtnhrts.rts.api.module.ModuleId;
import java.util.List;
import java.util.Objects;

public record ModuleRetentionStatus(ModuleId id, boolean dataPresent, boolean unreadable, boolean tooNew,
        boolean recoveryAvailable, boolean retained, List<ModuleDataRef> refs, String reasonCode, long checkedAtTick) {
    public ModuleRetentionStatus {
        Objects.requireNonNull(id, "id");
        refs = List.copyOf(Objects.requireNonNull(refs, "refs"));
        if (!retained) throw new IllegalArgumentException("retention status is always retained");
        if (checkedAtTick < 0) throw new IllegalArgumentException("negative tick");
        if ((unreadable || tooNew) && !"RTS-MOD-008".equals(reasonCode)) {
            throw new IllegalArgumentException("unreadable/tooNew requires RTS-MOD-008");
        }
    }
    public boolean hasData() { return dataPresent || !refs.isEmpty(); }
}
