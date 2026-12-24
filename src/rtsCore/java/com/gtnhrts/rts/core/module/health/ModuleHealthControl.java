package com.gtnhrts.rts.core.module.health;

import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.module.lifecycle.DisableReason;
import com.gtnhrts.rts.core.module.registry.ModuleStatus;
import java.util.List;

/** Narrow adapter to P008 registry/config; implementations belong to P014/P028 wiring. */
public interface ModuleHealthControl {
    List<ModuleStatus> statuses();
    void disable(ModuleId id, DisableReason reason);
    void quarantine(ModuleId id, String reasonCode);
    /** Must write only enabled=true or throw without partial mutation. */
    void setEnabledConfig(ModuleId id, boolean enabled);
}
