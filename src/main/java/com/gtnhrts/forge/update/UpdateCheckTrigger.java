package com.gtnhrts.forge.update;

import com.gtnhrts.rts.core.update.UpdateCheckResult;
import com.gtnhrts.rts.core.update.UpdatePolicy;
import com.gtnhrts.rts.core.update.UpdateService;

/** Main-thread entry for manual/startup checks; it only returns a result and never downloads. */
public final class UpdateCheckTrigger {
    private final UpdateService service;
    private final ForgeUpdateEnvironment environment;
    private UpdateCheckResult last;
    public UpdateCheckTrigger(UpdateService service, ForgeUpdateEnvironment environment) {
        this.service = java.util.Objects.requireNonNull(service, "service");
        this.environment = java.util.Objects.requireNonNull(environment, "environment");
    }
    public UpdateCheckResult manualCheck(UpdatePolicy policy) {
        last = service.check(policy, environment);
        return last;
    }
    public void onStartup(UpdatePolicy policy) {
        if (policy != null && policy.enabled() && policy.mode() == UpdatePolicy.CheckMode.DAILY)
            last = service.check(policy, environment);
    }
    public UpdateCheckResult lastResult() { return last; }
}
