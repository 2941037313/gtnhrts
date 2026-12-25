package com.gtnhrts.rts.ui.ext;

import com.gtnhrts.rts.api.ext.Contribution;
import com.gtnhrts.rts.api.module.ModuleId;
import java.util.*;

/** Read-only UI command-description catalog. It has no handler/execute/CommandBus reference by design. */
public final class ModuleCommandHost {
    private final UiExtensionHost host;
    public ModuleCommandHost(UiExtensionHost host) { this.host = Objects.requireNonNull(host, "host"); }
    public List<UiCommandContribution> descriptors() {
        List<UiCommandContribution> list = new ArrayList<>();
        for (Contribution<UiCommandContribution> c : host.commands()) list.add(c.value());
        return Collections.unmodifiableList(list);
    }
    public Optional<UiCommandContribution> find(String type) {
        if (type == null) return Optional.empty();
        for (UiCommandContribution c : descriptors()) if (c.type().equals(type)) return Optional.of(c);
        return Optional.empty();
    }
    public boolean requiresConfirmation(String type) {
        return find(type).map(c -> c.requiresConfirm() || c.dangerous()).orElse(false);
    }
    public boolean hidden(ModuleId owner) { return owner == null || host.suppressed(owner); }
}
