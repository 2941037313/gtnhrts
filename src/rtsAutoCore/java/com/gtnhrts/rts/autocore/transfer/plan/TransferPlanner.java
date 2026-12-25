package com.gtnhrts.rts.autocore.transfer.plan;

import com.gtnhrts.rts.api.resource.MatchMode;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.resource.ResourceKind;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.api.storage.TransferPlan;
import com.gtnhrts.rts.api.storage.TransferPolicy;
import com.gtnhrts.rts.api.storage.TransferStep;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Stateless deterministic greedy transfer planner. It never reads the world, reserves items,
 * opens containers or emits receipts; callers must re-read both ends before execution.
 */
public final class TransferPlanner {

    public TransferPlanner() {
    }

    public TransferPlanResult plan(TransferPlanRequest request) {
        if (request == null) throw new IllegalArgumentException("request");
        return new Run(request).execute();
    }

    private static final class Overflow extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private static long add(long left, long right) {
        try {
            return Math.addExact(left, right);
        } catch (ArithmeticException overflow) {
            throw new Overflow();
        }
    }

    private static boolean usable(Confidence confidence) {
        return confidence == Confidence.CONFIRMED || confidence == Confidence.OBSERVED;
    }

    private static String messageKey(String code) {
        return "rts.automation.transferplan.issue." + code.substring(8);
    }

    private static final class Run {
        private final TransferPlanRequest request;
        private final List<TransferPlanIssue> issues = new ArrayList<>();
        private final Set<String> seenIssues = new HashSet<>();
        private final Map<ResourceKey, Long> plannedByKey = new LinkedHashMap<>();
        private final Map<ResourceKey, Long> shortfallByKey = new LinkedHashMap<>();
        private final List<TransferStep> steps = new ArrayList<>();
        private final Map<Integer, Long> destUsed = new HashMap<>();
        private final List<ResourceKey> keyOrder = new ArrayList<>();

        private Run(TransferPlanRequest request) {
            this.request = request;
            for (TransferDemand demand : request.demands()) {
                keyOrder.add(demand.key());
                plannedByKey.put(demand.key(), 0L);
                shortfallByKey.put(demand.key(), demand.amount());
            }
        }

        private TransferPlanResult execute() {
            if (request.policy().match() != MatchMode.EXACT) {
                addIssue("RTS-RES-004", null, "matchMode");
                return refused();
            }
            if (!usable(request.fromSnapshot().confidence()) || !usable(request.toSnapshot().confidence())
                    || !usable(request.fromLayout().confidence()) || !usable(request.toLayout().confidence())) {
                addIssue("RTS-RES-001", null, "observationUnavailable");
                return refused();
            }
            if (!topologyMatches(request.fromSnapshot(), request.from(),
                    request.fromLayout(), request.toSnapshot(), request.to(), request.toLayout())) {
                addIssue("RTS-RES-005", null, "identityMismatch");
                return refused();
            }
            Side from = new Side(request.fromSnapshot(), request.fromLayout());
            Side to = new Side(request.toSnapshot(), request.toLayout());
            try {
                if (!indexSide(from, true) || !indexSide(to, false)) return refused();
                boolean complete = true;
                for (TransferDemand demand : request.demands()) {
                    if (!planDemand(demand, from, to)) {
                        complete = false;
                    }
                }
                return finish(complete);
            } catch (Overflow overflow) {
                addIssue("RTS-RES-015", null, "overflow");
                return refused();
            } catch (OverflowMarker overflow) {
                addIssue(overflow.code, overflow.key, overflow.detail);
                return refused();
            }
        }

        private static final class OverflowMarker extends RuntimeException {
            private static final long serialVersionUID = 1L;
            private final String code;
            private final ResourceKey key;
            private final String detail;

            private OverflowMarker(String code, ResourceKey key, String detail) {
                this.code = code;
                this.key = key;
                this.detail = detail;
            }
        }

        private boolean topologyMatches(StorageSnapshot fromSnapshot,
                com.gtnhrts.rts.api.storage.StorageRef from, SlotLayout fromLayout,
                StorageSnapshot toSnapshot, com.gtnhrts.rts.api.storage.StorageRef to, SlotLayout toLayout) {
            StorageId fromId = from.id();
            StorageId toId = to.id();
            return fromSnapshot.id().equals(fromId) && fromLayout.storageId().equals(fromId)
                    && toSnapshot.id().equals(toId) && toLayout.storageId().equals(toId)
                    && fromSnapshot.observedAt() == fromLayout.observedAt()
                    && fromSnapshot.revision() == fromLayout.revision()
                    && toSnapshot.observedAt() == toLayout.observedAt()
                    && toSnapshot.revision() == toLayout.revision();
        }

        private boolean indexSide(Side side, boolean source) {
            for (SlotRule rule : side.layout.slots()) {
                if (side.rules.put(rule.index(), rule) != null) {
                    addIssue("RTS-RES-015", null, "duplicateLayoutSlot");
                    return false;
                }
            }
            Set<Integer> seenSlots = new HashSet<>();
            for (StorageEntry entry : side.snapshot.entries()) {
                if (entry.amount() < 0L || entry.slotCapacity() < 0) {
                    addIssue("RTS-RES-015", entry.key(), "negativeAmount");
                    return false;
                }
                if (!entry.slot().storageId().equals(side.snapshot.id())) {
                    addIssue("RTS-RES-003", entry.key(), source ? "foreignSourceSlot" : "foreignTargetSlot");
                    continue;
                }
                int index = entry.slot().index();
                if (index < 0) {
                    addIssue("RTS-RES-003", entry.key(), "virtualSlot");
                    continue;
                }
                SlotRule rule = side.rules.get(index);
                if (rule == null) {
                    addIssue("RTS-RES-003", entry.key(), "nonPlannedSlot");
                    continue;
                }
                if (!seenSlots.add(index)) {
                    addIssue("RTS-RES-015", entry.key(), "duplicateSlot");
                    return false;
                }
                if (rule.kind() != entry.key().kind()) {
                    addIssue("RTS-RES-003", entry.key(), "slotKindMismatch");
                }
                side.occupied.put(index, entry);
            }
            return true;
        }

        /**
         * @return true when this demand reached its goal (complete for the key); false otherwise.
         */
        private boolean planDemand(TransferDemand demand, Side from, Side to) {
            ResourceKey key = demand.key();
            boolean item = key.kind() == ResourceKind.ITEM;
            boolean wholeFluid = !item && request.policy().wholeContainerOnly();
            if (wholeFluid && demand.amount() % 1000L != 0L) {
                throw new OverflowMarker("RTS-RES-008", key, "wholeContainer");
            }
            int stackLimit = item ? request.maxStackByKey().get(key) : 0;
            List<SourceSlot> sources = sourceSlots(from, key, stackLimit, wholeFluid);
            long sourceTotal = 0L;
            for (SourceSlot source : sources) {
                sourceTotal = add(sourceTotal, source.amount);
            }
            long existing = request.toIsPlayer() ? existingAmount(to, key) : 0L;
            long keep = request.keepInPlayer().getOrDefault(key, 0L);
            long requiredMove = demand.amount();
            long movable = Long.MAX_VALUE;
            if (request.toIsPlayer()) {
                long target = Math.max(demand.amount(), keep);
                requiredMove = target > existing ? target - existing : 0L;
            }
            if (request.fromIsPlayer()) {
                movable = sourceTotal > keep ? sourceTotal - keep : 0L;
            }
            long movableRemaining = movable;
            boolean wholeStack = item
                    && (request.policy().wholeStackOnly() || request.policy().wholeContainerOnly());

            LinkedHashMap<Integer, Long> destFree = destinationFree(to, key, stackLimit, wholeFluid,
                    item && !wholeStack);
            long destinationTotal = 0L;
            for (Map.Entry<Integer, Long> entry : destFree.entrySet()) {
                destinationTotal = add(destinationTotal, entry.getValue());
            }

            long need = requiredMove;
            long planned = 0L;
            boolean capReached = false;
            int maxSteps = request.policy().maxSteps();
            if (need > 0L && steps.size() >= maxSteps) {
                addIssue("RTS-RES-016", key, "maxSteps");
                plannedByKey.put(key, planned);
                shortfallByKey.put(key, need);
                return false;
            }
            if (need > 0L) {
                if (wholeStack) {
                    outer:
                    for (SourceSlot source : sources) {
                        long amount = source.amount;
                        if (amount > need) continue;
                        if (request.fromIsPlayer() && amount > movableRemaining) continue;
                        if (steps.size() >= maxSteps) {
                            capReached = true;
                            break;
                        }
                        Integer destination = null;
                        for (Map.Entry<Integer, Long> candidate : destFree.entrySet()) {
                            if (candidate.getValue() >= amount) {
                                destination = candidate.getKey();
                                break;
                            }
                        }
                        if (destination == null) continue;
                        addStep(source, destination, amount, false);
                        need -= amount;
                        planned = add(planned, amount);
                        decreaseDestination(destFree, destination, amount);
                        if (request.fromIsPlayer()) movableRemaining -= amount;
                        if (need == 0L) break outer;
                    }
                    if (need > 0L) {
                        if (capReached || steps.size() >= maxSteps) addIssue("RTS-RES-016", key, "maxSteps");
                        else addIssue("RTS-RES-008", key, "wholeStack");
                    }
                } else {
                    outer:
                    for (SourceSlot source : sources) {
                        long available = source.amount;
                        if (request.fromIsPlayer()) available = Math.min(available, movableRemaining);
                        if (wholeFluid) available = (available / 1000L) * 1000L;
                        if (available <= 0L) continue;
                        for (Map.Entry<Integer, Long> candidate : destFree.entrySet()) {
                            if (need <= 0L) break outer;
                            if (steps.size() >= maxSteps) {
                                capReached = true;
                                break outer;
                            }
                            long free = candidate.getValue();
                            if (wholeFluid) free = (free / 1000L) * 1000L;
                            if (free <= 0L) continue;
                            long amount = Math.min(need, Math.min(available, free));
                            if (wholeFluid) amount = (amount / 1000L) * 1000L;
                            if (amount <= 0L) continue;
                            addStep(source, candidate.getKey(), amount, wholeFluid);
                            need -= amount;
                            planned = add(planned, amount);
                            available -= amount;
                            decreaseDestination(destFree, candidate.getKey(), amount);
                            if (request.fromIsPlayer()) movableRemaining -= amount;
                            candidate.setValue(free - amount);
                            if (available <= 0L) break;
                        }
                    }
                    if (need > 0L) {
                        long sourceLimit = sourceTotal;
                        if (request.fromIsPlayer()) sourceLimit = Math.min(sourceLimit, movable);
                        if (sourceLimit < requiredMove) {
                            if (request.fromIsPlayer() && movable < demand.amount()) {
                                addIssue("RTS-RES-002", key, "playerKeep");
                            } else if (wholeFluid && sourceTotal >= requiredMove) {
                                addIssue("RTS-RES-002", key, "wholeUnitRemainder");
                            } else {
                                addIssue("RTS-RES-002", key, "sourceUnavailable");
                            }
                        }
                        if (destinationTotal < requiredMove) {
                            addIssue("RTS-RES-016", key, wholeFluid ? "wholeUnitCapacity" : "capacity");
                        }
                        boolean limitExhausted = capReached || steps.size() >= maxSteps;
                        if (limitExhausted) addIssue("RTS-RES-016", key, "maxSteps");
                        if (sourceLimit >= requiredMove && destinationTotal >= requiredMove && !limitExhausted) {
                            addIssue("RTS-RES-016", key, "capacity");
                        }
                    }
                }
            }
            plannedByKey.put(key, planned);
            shortfallByKey.put(key, need);
            return need == 0L;
        }

        private LinkedHashMap<Integer, Long> destinationFree(Side to, ResourceKey key, int stackLimit,
                boolean wholeFluid, boolean preferPartial) {
            List<SlotRule> orderedRules = new ArrayList<>(to.layout.slots());
            orderedRules.sort(Comparator.comparingInt(SlotRule::index));
            List<Integer> partial = new ArrayList<>();
            List<Integer> empty = new ArrayList<>();
            List<Integer> blocked = new ArrayList<>();
            LinkedHashMap<Integer, Long> freeByIndex = new LinkedHashMap<>();
            for (SlotRule rule : orderedRules) {
                if (rule.kind() != key.kind()) continue;
                long free;
                boolean isPartial = false;
                boolean isEmpty = false;
                if (!rule.canInsert()) {
                    free = 0L;
                } else {
                    StorageEntry entry = to.occupied.get(rule.index());
                    if (entry == null) {
                        isEmpty = true;
                        free = key.kind() == ResourceKind.ITEM
                                ? Math.min((long) rule.capacity(), (long) stackLimit)
                                : (long) rule.capacity();
                    } else if (!usable(entry.confidence()) || !entry.key().equals(key)) {
                        free = 0L;
                    } else if (entry.slotCapacity() <= 0) {
                        free = 0L;
                    } else {
                        isPartial = true;
                        long capacity = key.kind() == ResourceKind.ITEM
                                ? Math.min((long) entry.slotCapacity(), (long) stackLimit)
                                : (long) entry.slotCapacity();
                        free = Math.max(0L, capacity - entry.amount());
                    }
                }
                long used = destUsed.getOrDefault(rule.index(), 0L);
                free = Math.max(0L, free - used);
                if (wholeFluid) free = (free / 1000L) * 1000L;
                freeByIndex.put(rule.index(), free);
                if (isPartial) partial.add(rule.index());
                else if (isEmpty) empty.add(rule.index());
                else blocked.add(rule.index());
            }
            LinkedHashMap<Integer, Long> result = new LinkedHashMap<>();
            if (preferPartial) {
                for (Integer index : partial) result.put(index, freeByIndex.get(index));
                for (Integer index : empty) result.put(index, freeByIndex.get(index));
                for (Integer index : blocked) result.put(index, freeByIndex.get(index));
            } else {
                for (Integer index : freeByIndex.keySet()) result.put(index, freeByIndex.get(index));
            }
            return result;
        }

        private List<SourceSlot> sourceSlots(Side from, ResourceKey key, int stackLimit, boolean wholeFluid) {
            List<StorageEntry> occupied = new ArrayList<>(from.occupied.values());
            occupied.sort(Comparator.comparingInt(entry -> entry.slot().index()));
            List<SourceSlot> result = new ArrayList<>();
            for (StorageEntry entry : occupied) {
                SlotRule rule = from.rules.get(entry.slot().index());
                if (rule == null || !usable(entry.confidence()) || !rule.canExtract()
                        || rule.kind() != key.kind() || !entry.key().equals(key) || entry.amount() <= 0L) {
                    continue;
                }
                long amount = entry.amount();
                if (wholeFluid) amount = (amount / 1000L) * 1000L;
                if (amount > 0L) result.add(new SourceSlot(entry, amount));
            }
            return result;
        }

        private long existingAmount(Side to, ResourceKey key) {
            long total = 0L;
            for (StorageEntry entry : to.occupied.values()) {
                SlotRule rule = to.rules.get(entry.slot().index());
                if (rule != null && usable(entry.confidence()) && entry.key().equals(key)
                        && rule.kind() == key.kind()) {
                    total = add(total, entry.amount());
                }
            }
            return total;
        }

        private void addStep(SourceSlot source, int destination, long amount, boolean wholeContainer) {
            int index = steps.size();
            steps.add(new TransferStep(index, source.entry.slot(),
                    new SlotRef(request.to().id(), destination), source.entry.key(), amount,
                    source.entry.unit(), wholeContainer));
            destUsed.put(destination, add(destUsed.getOrDefault(destination, 0L), amount));
        }

        private void decreaseDestination(Map<Integer, Long> destFree, int index, long amount) {
            destFree.put(index, destFree.get(index) - amount);
        }

        private void addIssue(String code, ResourceKey key, String detail) {
            String marker = code + "|" + (key == null ? -1 : keyOrder.indexOf(key)) + "|" + detail;
            if (seenIssues.add(marker)) {
                issues.add(new TransferPlanIssue(code, messageKey(code), key, detail));
            }
        }

        private TransferPlanResult finish(boolean complete) {
            boolean acceptable = complete || (request.policy().allowPartial() && !steps.isEmpty());
            TransferPlan plan = null;
            Map<ResourceKey, Long> planned = plannedByKey;
            if (acceptable) {
                plan = new TransferPlan(request.planId(), request.from(), request.to(),
                        request.policy(), steps, request.createdAtTick());
            } else {
                planned = zeroPlanned();
            }
            return result(plan, complete, planned, shortfallByKey);
        }

        private TransferPlanResult refused() {
            return result(null, false, zeroPlanned(), shortfallByKey);
        }

        private Map<ResourceKey, Long> zeroPlanned() {
            LinkedHashMap<ResourceKey, Long> zero = new LinkedHashMap<>();
            for (ResourceKey key : keyOrder) zero.put(key, 0L);
            return Collections.unmodifiableMap(zero);
        }

        private TransferPlanResult result(TransferPlan plan, boolean complete,
                Map<ResourceKey, Long> planned, Map<ResourceKey, Long> shortfall) {
            List<TransferPlanIssue> ordered = new ArrayList<>(issues);
            ordered.sort(Comparator.comparingInt((TransferPlanIssue issue) -> Integer.parseInt(issue.code().substring(8)))
                    .thenComparingInt(issue -> issue.key() == null ? -1 : keyOrder.indexOf(issue.key()))
                    .thenComparing(TransferPlanIssue::detail));
            return new TransferPlanResult(plan, complete, ordered, planned, shortfall,
                    request.createdAtTick());
        }
    }

    private static final class SourceSlot {
        private final StorageEntry entry;
        private final long amount;

        private SourceSlot(StorageEntry entry, long amount) {
            this.entry = entry;
            this.amount = amount;
        }
    }

    private static final class Side {
        private final StorageSnapshot snapshot;
        private final SlotLayout layout;
        private final Map<Integer, SlotRule> rules = new LinkedHashMap<>();
        private final Map<Integer, StorageEntry> occupied = new LinkedHashMap<>();

        private Side(StorageSnapshot snapshot, SlotLayout layout) {
            this.snapshot = snapshot;
            this.layout = layout;
        }
    }
}
