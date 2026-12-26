package com.gtnhrts.rts.architect.build.plan;

import com.gtnhrts.rts.api.core.TaskAction;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskOutcome;
import com.gtnhrts.rts.api.core.TaskService;
import com.gtnhrts.rts.api.core.TaskSpec;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.ledger.ClaimState;
import com.gtnhrts.rts.api.ledger.ReservationLedger;
import com.gtnhrts.rts.api.ledger.SupplyClaim;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.archcore.build.plan.ProductionNeed;
import com.gtnhrts.rts.archcore.build.plan.WorkOrder;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * P089 production linker. It never executes production or delivers a claim. It creates one child
 * task plus one PENDING SupplyClaim per needed key when a binding exists, consumes only AVAILABLE
 * delivered amounts, releases only unconsumed zero-delivery claims, and compensates failed child
 * creation/start without leaving a half-built link. Ledger claim state and task state are the
 * authority; no local shadow ledger or persisted state exists.
 */
public final class MaterialProductionLinker {
    public static final String BLOCKED_CODE = "RTS-BLD-033";
    public static final String REASON_FAILED = "rts.architect.build.productionFailed";
    public static final String REASON_CHANGED = "rts.architect.build.productionChanged";
    public static final String REASON_START = "rts.architect.build.productionStartFailed";

    public static final class MaterialProductionBlockedException extends IllegalStateException {
        private static final long serialVersionUID = 1L;
        private final String detail;
        private final List<SupplyClaim> claims;

        public MaterialProductionBlockedException(String detail, List<SupplyClaim> claims) {
            super(BLOCKED_CODE + ":" + Objects.requireNonNull(detail, "detail"));
            this.detail = detail;
            this.claims = List.copyOf(Objects.requireNonNull(claims, "claims"));
        }

        public String code() { return BLOCKED_CODE; }
        public String detail() { return detail; }
        public List<SupplyClaim> claims() { return claims; }
    }

    private static final Comparator<SupplyClaim> CLAIM_ORDER = Comparator
            .comparing((SupplyClaim claim) -> claim.key().canonical())
            .thenComparing(claim -> claim.claimId().canonical());

    private final TaskService tasks;
    private final ReservationLedger ledger;

    public MaterialProductionLinker(TaskService tasks, ReservationLedger ledger) {
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
    }

    public List<SupplyClaim> claimsOf(WorkOrder order) {
        Objects.requireNonNull(order, "order");
        List<SupplyClaim> claims = new ArrayList<>(ledger.claimsOfParent(order.taskId()));
        claims.removeIf(claim -> claim == null);
        claims.sort(CLAIM_ORDER);
        return List.copyOf(claims);
    }

    /**
     * Idempotently reconciles production links for one immutable order. A missing binding throws
     * RTS-BLD-033 before creating any task/claim. Existing zero-delivery claims with a changed
     * amount or failed/cancelled child are released+compensated and rebuilt; delivered/consumed
     * amounts are never retracted or replayed.
     */
    public List<SupplyClaim> ensureProduction(WorkOrder order, MaterialProductionBinding binding, long tick) {
        Objects.requireNonNull(order, "order");
        requireTick(tick);
        if (order.stale() || order.productionNeeds().isEmpty()) return claimsOf(order);
        for (ProductionNeed need : order.productionNeeds()) {
            List<SupplyClaim> before = claimsOf(order);
            List<SupplyClaim> forKey = new ArrayList<>();
            for (SupplyClaim claim : before) if (claim.key().equals(need.key())) forKey.add(claim);
            long covered = 0L;
            SupplyClaim active = null;
            for (SupplyClaim claim : forKey) {
                if (isActive(claim)) {
                    if (active == null) active = claim;
                } else {
                    covered = addCap(covered, claim.deliveredAmount());
                    covered = addCap(covered, claim.consumedAmount());
                }
            }
            if (active != null) {
                Optional<TaskView> child = tasks.find(active.childTaskId());
                boolean failedChild = child != null && child.isPresent()
                        && (child.get().state() == TaskState.FAILED || child.get().state() == TaskState.CANCELLED);
                if (failedChild && active.deliveredAmount() == 0L && active.consumedAmount() == 0L) {
                    releaseActive(active, REASON_FAILED, tick, false);
                    active = null;
                }
            }
            long targetRemaining = Math.max(0L, (long) need.amount() - covered);
            if (active != null) {
                if (targetRemaining <= 0L) continue;
                if (active.amount() != targetRemaining) {
                    if (active.deliveredAmount() == 0L && active.consumedAmount() == 0L) {
                        releaseActive(active, REASON_CHANGED, tick, true);
                        active = null;
                    } else if (active.amount() < targetRemaining) {
                        throw blocked("claim-delivered-short", order);
                    } else {
                        continue;
                    }
                } else {
                    continue;
                }
            }
            if (active == null) {
                if (targetRemaining <= 0L) continue;
                if (targetRemaining > Integer.MAX_VALUE) throw blocked("claim-amount-overflow", order);
                if (binding == null) throw blocked("binding-missing", order);
                createLink(order, need, (int) targetRemaining, binding, tick);
            }
        }
        return claimsOf(order);
    }

    /**
     * Consumes only AVAILABLE claims that actually have delivered amounts, in two phases per key
     * (only delivered amount, never the ordered/requested amount). Duplicate calls consume zero.
     */
    public List<SupplyClaim> consumeClaims(WorkOrder order, Collection<ItemKey> keys, long tick) {
        Objects.requireNonNull(order, "order");
        Objects.requireNonNull(keys, "keys");
        requireTick(tick);
        Set<ItemKey> orderedKeys = new LinkedHashSet<>(keys);
        for (ItemKey key : orderedKeys) Objects.requireNonNull(key, "key");
        List<ItemKey> sorted = new ArrayList<>(orderedKeys);
        sorted.sort(Comparator.comparing(ItemKey::canonical));
        List<SupplyClaim> consumed = new ArrayList<>();
        for (ItemKey key : sorted) {
            List<SupplyClaim> claims = claimsOf(order);
            for (SupplyClaim claim : claims) {
                if (!claim.key().equals(key) || claim.state() != ClaimState.AVAILABLE
                        || claim.deliveredAmount() <= 0L) continue;
                SupplyClaim updated = ledger.consumeClaim(claim.claimId(), claim.deliveredAmount(), tick);
                if (updated != null) consumed.add(updated);
            }
        }
        consumed.sort(CLAIM_ORDER);
        return List.copyOf(consumed);
    }

    /**
     * Releases unconsumed claims that have no delivered amount and cancels their non-terminal child.
     * DELIVERED/CONSUMED claims are never retracted; terminal child tasks are left untouched.
     */
    public List<SupplyClaim> releaseClaims(WorkOrder order, String reasonKey, long tick) {
        Objects.requireNonNull(order, "order");
        Objects.requireNonNull(reasonKey, "reasonKey");
        if (reasonKey.isBlank()) throw new IllegalArgumentException("reasonKey must not be blank");
        requireTick(tick);
        List<SupplyClaim> released = new ArrayList<>();
        for (SupplyClaim claim : claimsOf(order)) {
            if (!isActive(claim) || claim.deliveredAmount() != 0L || claim.consumedAmount() != 0L) continue;
            long amount = claim.amount() - claim.consumedAmount();
            if (amount <= 0L) continue;
            SupplyClaim updated = ledger.releaseClaim(claim.claimId(), amount, reasonKey, tick);
            try {
                cancelChildIfActive(claim.childTaskId());
            } catch (RuntimeException cancelFailure) {
                throw blocked("child-cancel-failed", order);
            }
            if (updated != null) released.add(updated);
        }
        released.sort(CLAIM_ORDER);
        return List.copyOf(released);
    }

    private void createLink(WorkOrder order, ProductionNeed need, int claimAmount,
            MaterialProductionBinding binding, long tick) {
        TaskSpec spec;
        try {
            Map<String, String> params = parameters(order, need, binding);
            if (binding.taskKind() == null) throw new IllegalArgumentException("null taskKind");
            if (binding.titleKey() == null || binding.titleKey().isBlank())
                throw new IllegalArgumentException("blank titleKey");
            spec = new TaskSpec(binding.taskKind(), binding.titleKey(), order.taskId(), params);
        } catch (MaterialProductionBlockedException blocked) {
            throw blocked;
        } catch (RuntimeException invalidBinding) {
            throw blocked("binding-invalid", order);
        }
        TaskOutcome created;
        try {
            created = tasks.create(spec);
        } catch (RuntimeException failure) {
            throw blocked("child-create-failed", order);
        }
        if (created == null || !created.accepted() || created.taskId() == null) {
            throw blocked("child-create-rejected", order);
        }
        TaskId childId = created.taskId();
        SupplyClaim claim = null;
        try {
            claim = ledger.createClaim(order.taskId(), childId, need.key(), claimAmount, tick);
            if (claim == null) throw new IllegalStateException("ledger returned null claim");
            Optional<TaskView> view = tasks.find(childId);
            long revision = view != null && view.isPresent() ? view.get().revision() : created.revision();
            TaskOutcome started = tasks.apply(childId, TaskAction.START, revision);
            if (started == null || !started.accepted()) throw new IllegalStateException("child start rejected");
        } catch (RuntimeException failure) {
            if (claim != null) {
                try {
                    SupplyClaim current = ledger.findClaim(claim.claimId()).orElse(claim);
                    if (isActive(current)) {
                        long amount = current.amount() - current.consumedAmount();
                        if (amount > 0L)
                            ledger.releaseClaim(current.claimId(), amount, REASON_START, tick);
                    }
                } catch (RuntimeException ignored) { /* report primary failure; compensation is best effort */ }
            }
            try { cancelChildIfActive(childId); }
            catch (RuntimeException ignored) { /* report primary failure */ }
            throw blocked("child-start-or-claim-failed", order);
        }
    }

    private Map<String, String> parameters(WorkOrder order, ProductionNeed need, MaterialProductionBinding binding) {
        LinkedHashMap<String, String> params = new LinkedHashMap<>();
        Map<String, String> extra = binding.params(need, order.orderId());
        if (extra != null) {
            for (Map.Entry<String, String> entry : extra.entrySet()) {
                String key = Objects.requireNonNull(entry.getKey(), "param key");
                String value = Objects.requireNonNull(entry.getValue(), "param value");
                if (key.isEmpty() || value.isEmpty())
                    throw new IllegalArgumentException("empty param key/value");
                params.put(key, value);
            }
        }
        LinkedHashMap<String, String> frozen = new LinkedHashMap<>();
        frozen.put(MaterialProductionBinding.PARAM_ORDER_ID, order.orderId());
        frozen.put(MaterialProductionBinding.PARAM_MATERIAL_KEY, need.key().canonical());
        frozen.put(MaterialProductionBinding.PARAM_MATERIAL_AMOUNT, Integer.toString(need.amount()));
        frozen.put(MaterialProductionBinding.PARAM_GOAL_KEY, need.goal().key().canonical());
        frozen.put(MaterialProductionBinding.PARAM_GOAL_AMOUNT, Integer.toString(need.goal().amount()));
        for (Map.Entry<String, String> entry : frozen.entrySet()) {
            String previous = params.put(entry.getKey(), entry.getValue());
            if (previous != null && !previous.equals(entry.getValue()))
                throw blocked("binding-param-conflict", order);
        }
        return params;
    }

    private void releaseActive(SupplyClaim claim, String reasonKey, long tick, boolean cancelChild) {
        SupplyClaim current = ledger.findClaim(claim.claimId()).orElse(claim);
        if (!isActive(current)) return;
        long amount = current.amount() - current.consumedAmount();
        if (amount > 0L) ledger.releaseClaim(current.claimId(), amount, reasonKey, tick);
        if (cancelChild) cancelChildIfActive(current.childTaskId());
    }

    private void cancelChildIfActive(TaskId childId) {
        Optional<TaskView> view = tasks.find(childId);
        if (view != null && view.isPresent() && !view.get().state().isTerminal()) {
            TaskOutcome cancelled = tasks.apply(childId, TaskAction.CANCEL, view.get().revision());
            if (cancelled == null || !cancelled.accepted())
                throw new IllegalStateException("child cancel rejected");
        }
    }

    private MaterialProductionBlockedException blocked(String detail, WorkOrder order) {
        return new MaterialProductionBlockedException(detail, claimsOf(order));
    }

    private static boolean isActive(SupplyClaim claim) {
        return claim.state() == ClaimState.PENDING || claim.state() == ClaimState.AVAILABLE;
    }

    private static long addCap(long left, long right) {
        if (right <= 0L) return left;
        return left > Long.MAX_VALUE - right ? Long.MAX_VALUE : left + right;
    }

    private static void requireTick(long tick) {
        if (tick < 0L) throw new IllegalArgumentException("tick must be >= 0");
    }
}
