package com.gtnhrts.rts.automation.plan;

import com.gtnhrts.rts.api.plan.PlanService;
import java.util.Objects;

/** Single-publication registration port for the host service registry; does not self-register. */
public final class PlanServiceRegistration {
    @FunctionalInterface
    public interface Registrar {
        void register(PlanService service);
    }

    private final PlanService service;
    private volatile boolean registered;

    public PlanServiceRegistration(PlanService service) {
        this.service = Objects.requireNonNull(service, "service");
    }

    public PlanService service() { return service; }
    public boolean registered() { return registered; }

    public synchronized boolean register(Registrar registrar) {
        Objects.requireNonNull(registrar, "registrar");
        if (registered) return false;
        registrar.register(service);
        registered = true;
        return true;
    }
}
