package com.gtnhrts.rts.core.module.health;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleState;
import java.util.List;
import java.util.Objects;

public record ModuleDisableOutcome(ModuleId id, boolean accepted, ModuleState state, String code, String messageKey,
        List<TaskId> attentionTasks, boolean dataRetained, boolean restartRequired, long observedAtTick) {
    public ModuleDisableOutcome {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(state, "state");
        attentionTasks = List.copyOf(Objects.requireNonNull(attentionTasks, "attentionTasks"));
        if (!accepted && (code == null || code.isEmpty())) throw new IllegalArgumentException("rejected outcome needs code");
        if (observedAtTick < 0) throw new IllegalArgumentException("negative tick");
    }
}
