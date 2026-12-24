package com.gtnhrts.rts.core.module.lifecycle;

import com.gtnhrts.rts.api.module.ModuleDescriptor;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleState;
import com.gtnhrts.rts.api.module.RtsModule;
import com.gtnhrts.rts.core.module.registry.ModuleCandidate;
import com.gtnhrts.rts.core.module.registry.ModuleStatus;
import com.gtnhrts.rts.core.module.registry.RtsContextImpl;
import java.util.List;
import java.util.Objects;

/** Mutable lifecycle row; only the registry's single-writer lifecycle methods mutate it. */
public final class ModuleEntry {

    private final ModuleCandidate candidate;
    private ModuleState state = ModuleState.DISCOVERED;
    private String reasonCode;
    private String messageKey;
    private List<String> missing = List.of();
    private boolean restartRequired;
    private long revision;
    private RtsModule instance;
    private RtsContextImpl context;

    public ModuleEntry(ModuleCandidate candidate) {
        this.candidate = Objects.requireNonNull(candidate, "candidate");
    }

    public ModuleCandidate candidate() {
        return candidate;
    }

    public ModuleDescriptor descriptor() {
        return candidate.descriptor();
    }

    public ModuleId id() {
        return candidate.descriptor().id();
    }

    public ModuleState state() {
        return state;
    }

    public RtsModule instance() {
        return instance;
    }

    public RtsContextImpl context() {
        return context;
    }

    public void setInstance(RtsModule instance) {
        this.instance = instance;
    }

    public void setContext(RtsContextImpl context) {
        this.context = context;
    }

    void apply(ModuleState next, String reasonCode, String messageKey, List<String> missing,
            boolean restartRequired) {
        this.state = next;
        this.reasonCode = reasonCode;
        this.messageKey = messageKey;
        this.missing = List.copyOf(missing);
        this.restartRequired = restartRequired;
        this.revision++;
    }

    public ModuleStatus status() {
        return new ModuleStatus(id(), descriptor().version(), state, reasonCode, messageKey,
                missing, restartRequired, revision);
    }
}
