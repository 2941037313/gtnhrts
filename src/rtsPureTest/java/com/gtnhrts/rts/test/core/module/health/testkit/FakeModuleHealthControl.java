package com.gtnhrts.rts.test.core.module.health.testkit;

import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleState;
import com.gtnhrts.rts.core.module.health.ModuleHealthControl;
import com.gtnhrts.rts.core.module.lifecycle.DisableReason;
import com.gtnhrts.rts.core.module.registry.ModuleStatus;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Deterministic P008 registry/config fake; never touches real modules or files. */
public final class FakeModuleHealthControl implements ModuleHealthControl {
    private final Map<ModuleId, ModuleStatus> statuses = new LinkedHashMap<>();
    private final Map<ModuleId, Boolean> enabledConfig = new LinkedHashMap<>();
    private final List<String> calls = new ArrayList<>();
    private final List<String> configWrites = new ArrayList<>();
    public boolean failDisable;
    public boolean failQuarantine;
    public boolean failEnableConfig;

    public FakeModuleHealthControl put(ModuleId id, String version, ModuleState state, String reasonCode, String messageKey) {
        statuses.put(id, new ModuleStatus(id, version, state, reasonCode, messageKey, List.of(), false, 0L));
        return this;
    }
    public FakeModuleHealthControl put(ModuleId id, ModuleState state) { return put(id, "1.0.0", state, null, null); }
    @Override public List<ModuleStatus> statuses() { return List.copyOf(statuses.values()); }
    @Override public void disable(ModuleId id, DisableReason reason) {
        calls.add("disable:" + id.value() + ":" + reason.name());
        if (failDisable) throw new IllegalStateException("disable rejected");
        ModuleStatus current = statuses.get(id);
        if (current == null || "core".equals(id.value())) return;
        statuses.put(id, new ModuleStatus(id, current.version(), ModuleState.DISABLED, null, null,
                current.missing(), current.restartRequired(), current.revision() + 1));
    }
    @Override public void quarantine(ModuleId id, String reasonCode) {
        calls.add("quarantine:" + id.value() + ":" + reasonCode);
        if (failQuarantine) throw new IllegalStateException("quarantine rejected");
        ModuleStatus current = statuses.get(id);
        if (current == null) return;
        statuses.put(id, new ModuleStatus(id, current.version(), ModuleState.FAILED, reasonCode,
                "rts.core.module.healthQuarantined", current.missing(), current.restartRequired(), current.revision() + 1));
    }
    @Override public void setEnabledConfig(ModuleId id, boolean enabled) {
        calls.add("config:" + id.value() + ":" + enabled);
        if (failEnableConfig) throw new IllegalStateException("config write failed");
        configWrites.add(id.value() + "=" + enabled);
        enabledConfig.put(id, enabled);
    }
    public List<String> calls() { return List.copyOf(calls); }
    public List<String> configWrites() { return List.copyOf(configWrites); }
    public Boolean enabledValue(ModuleId id) { return enabledConfig.get(id); }
}
