package com.gtnhrts.rts.addons.exploration.mining;

import com.gtnhrts.rts.api.module.ModuleDescriptor;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleSide;
import com.gtnhrts.rts.api.module.RtsContext;
import com.gtnhrts.rts.api.module.RtsModule;
import com.gtnhrts.rts.api.module.RtsModuleType;
import com.gtnhrts.rts.core.module.registry.ModuleApi;
import com.gtnhrts.rts.core.task.store.TaskServiceImpl;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Optional default-off exploration.mining module. It owns only lifecycle flags and a driver
 * reference; tasks, survey evidence and returned inventory remain in P018/P117/P043.
 */
@RtsModuleType(id = MiningModule.ID, version = MiningModule.VERSION, defaultEnabled = false,
        requires = {"core"})
public final class MiningModule implements RtsModule {
    public static final String ID = "exploration.mining";
    public static final String VERSION = "0.1.0";

    private final MiningPorts ports;
    private final MiningTaskDriver driver;
    private boolean enabled;
    private boolean registered;

    /** Discovery no-arg: default disabled and no driver/port is created. */
    public MiningModule() {
        this.ports = null;
        this.driver = null;
    }

    /** Explicit local assembly; still default disabled until onEnable/explicit enable. */
    public MiningModule(MiningPorts ports) {
        this.ports = Objects.requireNonNull(ports, "ports");
        this.driver = new MiningTaskDriver(ports);
        this.driver.setModuleEnabled(false);
    }

    @Override
    public ModuleDescriptor descriptor() {
        return new ModuleDescriptor(new ModuleId(ID), VERSION, ModuleSide.CLIENT, false, false,
                Set.of(new ModuleId("core")), Set.of(), ModuleApi.CURRENT, ModuleApi.CURRENT);
    }

    @Override
    public synchronized void onLoad(RtsContext ctx) {
        // No registration, world read, task or diagnostic is created while default-off.
    }

    @Override
    public synchronized void onEnable(RtsContext ctx) {
        enabled = true;
        if (driver != null) driver.setModuleEnabled(true);
    }

    @Override
    public synchronized void onDisable(RtsContext ctx) {
        disable();
    }

    @Override
    public synchronized void onUnload(RtsContext ctx) {
        disable();
    }

    public synchronized boolean enabled() {
        return enabled;
    }

    public synchronized boolean registered() {
        return registered;
    }

    public synchronized Optional<MiningTaskDriver> driver() {
        return Optional.ofNullable(driver);
    }

    public synchronized Optional<MiningPorts> ports() {
        return Optional.ofNullable(ports);
    }

    /** Explicit P018 registration; duplicate registration is rejected by TaskServiceImpl. */
    public synchronized boolean register(TaskServiceImpl service) {
        Objects.requireNonNull(service, "service");
        if (!enabled || driver == null || registered) return false;
        service.registerDriver(driver);
        registered = true;
        return true;
    }

    /** Stop admitting new actions; existing tasks keep their C01/P018 state and P117 evidence. */
    public synchronized boolean disable() {
        boolean wasEnabled = enabled;
        enabled = false;
        if (driver != null) driver.setModuleEnabled(false);
        return wasEnabled;
    }
}
