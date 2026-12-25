package com.gtnhrts.rts.automation.storage.transfer;

import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.interact.InteractionPort;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.resource.MatchMode;
import com.gtnhrts.rts.api.storage.*;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.autocore.transfer.exec.*;
import com.gtnhrts.rts.automation.interact.window.WindowExecutor;
import com.gtnhrts.rts.core.runtime.Ticker;
import java.util.*;

/**
 * Main-thread transfer orchestrator. It only calls P041's public InteractionPort facade and storage
 * snapshots; it never opens a GUI, clicks Minecraft, writes a reservation ledger or replays a click.
 */
public final class TransferExecutor {
    private final TransferExecPolicy policy;
    private final RtsServices services;
    private final StorageService storage;
    private final InteractionPort port;
    private final PlayerControl control;
    private final Ticker ticker;
    private final FluidStepBridge fluidBridge;
    private final TransferReconciler reconciler = new TransferReconciler();
    private final LinkedHashMap<String, TransferRun> runs = new LinkedHashMap<>();

    public TransferExecutor(TransferExecPolicy policy, RtsServices services, StorageService storage,
            InteractionPort port, PlayerControl control, Ticker ticker, FluidStepBridge fluidBridge) {
        this.policy = Objects.requireNonNull(policy, "policy");
        this.services = Objects.requireNonNull(services, "services");
        this.storage = Objects.requireNonNull(storage, "storage");
        this.port = Objects.requireNonNull(port, "port");
        this.control = Objects.requireNonNull(control, "control");
        this.ticker = Objects.requireNonNull(ticker, "ticker");
        this.fluidBridge = Objects.requireNonNull(fluidBridge, "fluidBridge");
    }
    public TransferExecutor(TransferExecPolicy policy, StorageService storage, InteractionPort port,
            PlayerControl control, Ticker ticker, FluidStepBridge fluidBridge) {
        this(policy, new RtsServices() {
            public <T> Optional<T> find(Class<T> type) { return type != null && type.isInstance(storage) ? Optional.of(type.cast(storage)) : Optional.empty(); }
            public <T> T require(Class<T> type) { return find(type).orElseThrow(() -> new IllegalStateException("missing " + type)); }
            public boolean has(Class<?> type) { return type != null && type.isInstance(storage); }
        }, storage, port, control, ticker, fluidBridge);
    }
    public TransferExecPolicy policy() { return policy; }
    public long tickerTick() { return Math.max(0L, ticker.tick()); }
    public Optional<TransferRun> run(String planId) { return Optional.ofNullable(runs.get(planId)); }

    public static boolean isPlayerRef(StorageRef ref) {
        if (ref == null) return false;
        String provider = ref.providerId();
        if ("player.inventory".equals(provider) || "vanilla.player".equals(provider)) return true;
        try { return com.gtnhrts.rts.automation.storage.vanilla.VanillaStorageIds.decode(ref.id()).orElse(null)
                instanceof com.gtnhrts.rts.automation.storage.vanilla.VanillaStorageIds.PlayerKey; }
        catch (RuntimeException unavailable) { return false; }
    }
    private static String validationCode(TransferPlan plan, TransferExecPolicy policy) {
        if (plan.steps().isEmpty() || plan.steps().size() > plan.policy().maxSteps()) return "RTS-RES-007";
        if (plan.policy().match() != MatchMode.EXACT) return "RTS-RES-004";
        boolean fp = isPlayerRef(plan.from()), tp = isPlayerRef(plan.to());
        if (fp == tp || plan.from().equals(plan.to())) return "RTS-INT-016";
        for (TransferStep step : plan.steps()) {
            if (step.amount() <= 0L || step.unit() != step.key().unit()) return "RTS-RES-007";
            if (!step.from().storageId().equals(plan.from().id()) || !step.to().storageId().equals(plan.to().id()))
                return "RTS-INT-016";
            boolean sourceIsPlayer = step.from().storageId().equals(plan.from().id()) && fp;
            boolean destIsPlayer = step.to().storageId().equals(plan.to().id()) && tp;
            if (sourceIsPlayer == destIsPlayer) return "RTS-INT-016";
        }
        return null;
    }
    /** Starts one bounded run per planId. Replays return the identical run and never reopen or click. */
    public TransferRun start(TransferPlan plan, long tick) {
        Objects.requireNonNull(plan, "plan"); if (tick < 0L) throw new IllegalArgumentException("tick");
        TransferRun existing = runs.get(plan.planId());
        if (existing != null) return existing;
        String invalid = validationCode(plan, policy);
        if (invalid != null) { TransferRun failed = TransferRun.failed(plan, policy, invalid, tick); remember(plan.planId(), failed); return failed; }
        for (TransferRun active : runs.values())
            if (active.phase() != TransferRunPhase.DONE) return TransferRun.failed(plan, policy, "RTS-RES-011", tick);
        if (!(port instanceof WindowExecutor windowExecutor)) {
            TransferRun failed = TransferRun.failed(plan, policy, "RTS-INT-016", tick); remember(plan.planId(), failed); return failed;
        }
        if (runs.size() >= policy.maxCachedRuns()) {
            Iterator<Map.Entry<String, TransferRun>> it = runs.entrySet().iterator();
            boolean removed = false;
            while (it.hasNext()) { if (it.next().getValue().phase() == TransferRunPhase.DONE) { it.remove(); removed = true; break; } }
            if (!removed) return TransferRun.failed(plan, policy, "RTS-RES-011", tick);
        }
        TransferRun run = new TransferRun(plan, policy, windowExecutor, storage, control, fluidBridge);
        remember(plan.planId(), run); return run;
    }
    private void remember(String planId, TransferRun run) {
        if (runs.size() >= policy.maxCachedRuns()) {
            Iterator<Map.Entry<String, TransferRun>> it = runs.entrySet().iterator();
            while (it.hasNext()) { if (it.next().getValue().phase() == TransferRunPhase.DONE) { it.remove(); break; } }
        }
        runs.put(planId, run);
    }
    /** Read-only reconciliation: uses freshly observed storage snapshots when available, never clicks. */
    public TransferResult reconcile(TransferPlan plan, List<TransferReceipt> receipts, long tick) {
        Objects.requireNonNull(plan, "plan"); if (tick < 0L) throw new IllegalArgumentException("tick");
        List<StorageSnapshot> observations = new ArrayList<>();
        for (StorageRef ref : List.of(plan.from(), plan.to())) {
            try { StorageSnapshot snapshot = storage.snapshot(ref); if (snapshot != null) observations.add(snapshot); }
            catch (RuntimeException unavailable) { }
        }
        return reconcile(plan, receipts, observations, tick);
    }
    public TransferResult reconcile(TransferPlan plan, List<TransferReceipt> receipts, List<StorageSnapshot> observations, long tick) {
        return reconciler.reconcile(plan, receipts, observations, tick);
    }
}
