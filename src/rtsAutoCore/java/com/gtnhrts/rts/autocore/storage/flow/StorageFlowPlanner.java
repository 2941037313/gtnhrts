package com.gtnhrts.rts.autocore.storage.flow;

import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Stateless deterministic P043 rules. It chooses one next move (source/target/whole amount)
 * or a terminal outcome from explicit observations and FlowState. It never calculates
 * P032 slot capacity, never reserves, never clicks and never mutates a plan.
 */
public final class StorageFlowPlanner {
    public FlowDecision next(FlowRequest request, FlowState state, FlowObservation observation) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(observation, "observation");
        if (state.unknown()) {
            return finish(request, state, state.lastErrorCode().isEmpty() ? "RTS-RES-017" : state.lastErrorCode(),
                    observation.tick());
        }
        if (allAchieved(request, state)) {
            return finish(request, state, state.lastErrorCode(), observation.tick());
        }
        if (state.batchIndex() >= request.constraints().maxBatches()) {
            return finish(request, state, "RTS-RES-016", observation.tick());
        }
        StorageSnapshot player = usable(observation.playerInventory(), false) ? observation.playerInventory() : null;
        return switch (request.kind()) {
            case FETCH -> fetch(request, state, observation, player);
            case DEPOSIT -> deposit(request, state, observation, player);
            case STASH -> stash(request, state, observation, player);
            case RETURN -> returnStashes(request, state, observation, player);
            case SURPLUS -> surplus(request, state, observation, player);
        };
    }

    public FlowDecision finish(FlowRequest request, FlowState state, String errorCode, long tick) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(errorCode, "errorCode");
        if (tick < 0) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
        boolean achieved = allAchieved(request, state);
        boolean any = state.anyWorldChange() || anyConfirmed(state);
        FlowTerminal terminal;
        if (state.unknown()) {
            terminal = FlowTerminal.UNCERTAIN;
        } else if (achieved) {
            terminal = FlowTerminal.COMPLETED;
        } else if (any) {
            terminal = FlowTerminal.PARTIAL;
        } else if ("RTS-INT-017".equals(errorCode) || "CANCELLED".equals(errorCode)) {
            terminal = FlowTerminal.CANCELLED;
        } else {
            terminal = FlowTerminal.FAILED;
        }
        String code = terminal == FlowTerminal.COMPLETED ? "" : errorCode;
        if (terminal == FlowTerminal.UNCERTAIN && code.isEmpty()) {
            code = "RTS-RES-017";
        }
        if ((terminal == FlowTerminal.PARTIAL || terminal == FlowTerminal.CANCELLED || terminal == FlowTerminal.FAILED)
                && code.isEmpty()) {
            code = terminal == FlowTerminal.PARTIAL ? "RTS-RES-012" : terminal == FlowTerminal.CANCELLED
                    ? "RTS-INT-017" : "RTS-RES-002";
        }
        LinkedHashMap<String, String> evidence = new LinkedHashMap<>();
        evidence.put("flow.id", request.flowId());
        evidence.put("flow.kind", request.kind().name());
        evidence.put("batch.index", Integer.toString(state.batchIndex()));
        if (!code.isEmpty()) {
            evidence.put("error", code);
        }
        return new FlowDecision(FlowDecision.Kind.DONE, null, null, null, 0L, request.constraints(), terminal, code,
                evidence);
    }

    private FlowDecision fetch(FlowRequest request, FlowState state, FlowObservation observation,
            StorageSnapshot player) {
        if (player == null) {
            return finish(request, state, "RTS-RES-002", observation.tick());
        }
        for (ResourceAmount item : request.items()) {
            long need = target(request, item) - confirmed(state, item.key());
            if (need <= 0) continue;
            StorageId partialSource = null;
            long partialAmount = 0L;
            for (StorageId sourceId : request.sources()) {
                if (sourceId.equals(player.id())) continue;
                StorageSnapshot source = find(observation, sourceId);
                if (!usable(source, true)) continue;
                long available = stock(source, item.key());
                if (available <= 0) continue;
                if (available >= need) {
                    return move(request, state, observation, sourceId, player.id(), item.key(), need);
                }
                if (partialSource == null) {
                    partialSource = sourceId;
                    partialAmount = available;
                }
            }
            if (partialSource != null && request.constraints().allowPartial()) {
                return move(request, state, observation, partialSource, player.id(), item.key(), partialAmount);
            }
            return finish(request, state, "RTS-RES-002", observation.tick());
        }
        return finish(request, state, "RTS-RES-012", observation.tick());
    }

    private FlowDecision deposit(FlowRequest request, FlowState state, FlowObservation observation,
            StorageSnapshot player) {
        if (request.target() == null) {
            return finish(request, state, "RTS-INT-016", observation.tick());
        }
        StorageSnapshot target = find(observation, request.target());
        if (!validTarget(observation, target)) {
            String code = target != null && (virtual(target) || target.source() == Source.PLAYER_INVENTORY
                    || target.id().equals(observation.playerInventory().id())) ? "RTS-INT-016" : "RTS-RES-003";
            return finish(request, state, code, observation.tick());
        }
        if (player == null) {
            return finish(request, state, "RTS-RES-002", observation.tick());
        }
        for (ResourceAmount item : request.items()) {
            long need = target(request, item) - confirmed(state, item.key());
            if (need <= 0) continue;
            long available = stock(player, item.key());
            if (available <= 0) {
                return finish(request, state, "RTS-RES-002", observation.tick());
            }
            long amount = Math.min(need, available);
            if (amount < need && !request.constraints().allowPartial()) {
                return finish(request, state, "RTS-RES-002", observation.tick());
            }
            return move(request, state, observation, player.id(), request.target(), item.key(), amount);
        }
        return finish(request, state, "RTS-RES-012", observation.tick());
    }

    private FlowDecision stash(FlowRequest request, FlowState state, FlowObservation observation,
            StorageSnapshot player) {
        if (player == null) {
            return finish(request, state, "RTS-RES-003", observation.tick());
        }
        StorageId chosen = null;
        if (request.target() != null) {
            StorageSnapshot target = find(observation, request.target());
            if (!validTarget(observation, target)) {
                return finish(request, state, target != null && virtual(target) ? "RTS-INT-016" : "RTS-RES-003",
                        observation.tick());
            }
            chosen = request.target();
        } else {
            for (StorageId sourceId : request.sources()) {
                StorageSnapshot candidate = find(observation, sourceId);
                if (validTarget(observation, candidate)) {
                    chosen = sourceId;
                    break;
                }
            }
            if (chosen == null) {
                return finish(request, state, "RTS-RES-003", observation.tick());
            }
        }
        for (ResourceAmount item : request.items()) {
            long need = target(request, item) - confirmed(state, item.key());
            if (need <= 0) continue;
            long available = stock(player, item.key());
            if (available <= 0) {
                return finish(request, state, "RTS-RES-002", observation.tick());
            }
            long amount = Math.min(need, available);
            if (amount < need && !request.constraints().allowPartial()) {
                return finish(request, state, "RTS-RES-002", observation.tick());
            }
            return move(request, state, observation, player.id(), chosen, item.key(), amount);
        }
        return finish(request, state, "RTS-RES-012", observation.tick());
    }

    private FlowDecision returnStashes(FlowRequest request, FlowState state, FlowObservation observation,
            StorageSnapshot player) {
        if (player == null) {
            return finish(request, state, "RTS-RES-003", observation.tick());
        }
        Map<String, Long> allocated = new LinkedHashMap<>();
        for (StashRecord stash : request.stashes()) {
            String key = stash.key().canonical();
            long before = allocated.getOrDefault(key, 0L);
            long after = before + stash.amount();
            allocated.put(key, after);
            long done = confirmedFor(state, key);
            long consumedFromStash = Math.min(stash.amount(), Math.max(0L, done - before));
            long remainingInStash = stash.amount() - consumedFromStash;
            if (remainingInStash <= 0) continue;
            long itemNeed = itemTarget(request, stash.key()) - done;
            if (itemNeed <= 0) continue;
            StorageId destination = null;
            StorageSnapshot direct = find(observation, stash.storage());
            if (validTarget(observation, direct)) {
                destination = stash.storage();
            } else if (request.target() != null) {
                StorageSnapshot fallback = find(observation, request.target());
                if (validTarget(observation, fallback)) destination = request.target();
            }
            if (destination == null) {
                return finish(request, state, direct != null && virtual(direct) ? "RTS-INT-016" : "RTS-RES-003",
                        observation.tick());
            }
            long available = stock(player, stash.key());
            if (available <= 0) {
                return finish(request, state, "RTS-RES-002", observation.tick());
            }
            long stashNeed = Math.min(remainingInStash, itemNeed);
            long amount = Math.min(stashNeed, available);
            if (amount < stashNeed && !request.constraints().allowPartial()) {
                return finish(request, state, "RTS-RES-002", observation.tick());
            }
            return move(request, state, observation, player.id(), destination, stash.key(), amount);
        }
        return finish(request, state, "RTS-RES-012", observation.tick());
    }

    private FlowDecision surplus(FlowRequest request, FlowState state, FlowObservation observation,
            StorageSnapshot player) {
        if (player == null) {
            return finish(request, state, "RTS-RES-016", observation.tick());
        }
        StorageId destination = null;
        if (request.target() != null && validTarget(observation, find(observation, request.target()))) {
            destination = request.target();
        } else {
            for (StashRecord stash : request.stashes()) {
                if (validTarget(observation, find(observation, stash.storage()))) {
                    destination = stash.storage();
                    break;
                }
            }
        }
        for (ResourceAmount item : request.items()) {
            long target = target(request, item);
            long need = target - confirmed(state, item.key());
            if (need <= 0) continue;
            long held = stock(player, item.key());
            long movable = Math.max(0L, held - keep(request, item.key()));
            if (destination == null || movable <= 0) {
                return finish(request, state, "RTS-RES-016", observation.tick());
            }
            long amount = Math.min(need, movable);
            if (amount < need && !request.constraints().allowPartial()) {
                return finish(request, state, "RTS-RES-016", observation.tick());
            }
            return move(request, state, observation, player.id(), destination, item.key(), amount);
        }
        return finish(request, state, "RTS-RES-012", observation.tick());
    }

    private static FlowDecision move(FlowRequest request, FlowState state, FlowObservation observation, StorageId from,
            StorageId to, ResourceKey item, long amount) {
        if (amount <= 0) {
            return new StorageFlowPlanner().finish(request, state, "RTS-RES-002", observation.tick());
        }
        LinkedHashMap<String, String> evidence = new LinkedHashMap<>();
        evidence.put("flow.id", request.flowId());
        evidence.put("flow.kind", request.kind().name());
        evidence.put("batch.index", Integer.toString(state.batchIndex()));
        evidence.put("item.kind", item.kind().name());
        return new FlowDecision(FlowDecision.Kind.MOVE, from, to, item, amount, request.constraints(), null, "",
                evidence);
    }

    private static long target(FlowRequest request, ResourceAmount item) {
        if (request.kind() != FlowKind.SURPLUS) return item.amount();
        long keep = keep(request, item.key());
        return Math.max(0L, item.amount() - keep);
    }

    private static long keep(FlowRequest request, ResourceKey key) {
        for (int i = 0; i < request.items().size(); i++) {
            if (request.items().get(i).key().canonical().equals(key.canonical())) {
                return request.keepAmounts().get(i);
            }
        }
        return 0L;
    }

    private static long itemTarget(FlowRequest request, ResourceKey key) {
        for (ResourceAmount item : request.items()) {
            if (item.key().canonical().equals(key.canonical())) {
                return target(request, item);
            }
        }
        return 0L;
    }

    private static long confirmed(FlowState state, ResourceKey key) {
        return state.confirmed().getOrDefault(key.canonical(), 0L);
    }

    private static long confirmedFor(FlowState state, String key) {
        return state.confirmed().getOrDefault(key, 0L);
    }

    private static boolean anyConfirmed(FlowState state) {
        for (long value : state.confirmed().values()) {
            if (value > 0) return true;
        }
        return false;
    }

    private static boolean allAchieved(FlowRequest request, FlowState state) {
        if (request.kind() == FlowKind.RETURN) {
            for (ResourceAmount item : request.items()) {
                if (confirmed(state, item.key()) < item.amount()) return false;
            }
            return true;
        }
        for (ResourceAmount item : request.items()) {
            if (confirmed(state, item.key()) < target(request, item)) return false;
        }
        return true;
    }

    private static StorageSnapshot find(FlowObservation observation, StorageId id) {
        if (id == null || observation.unavailable().contains(id)) return null;
        if (id.equals(observation.playerInventory().id())) return observation.playerInventory();
        for (StorageSnapshot snapshot : observation.storages()) {
            if (id.equals(snapshot.id())) return snapshot;
        }
        return null;
    }

    private static boolean usable(StorageSnapshot snapshot, boolean virtualNeedsConfirmed) {
        if (snapshot == null) return false;
        if (snapshot.confidence() != Confidence.CONFIRMED && snapshot.confidence() != Confidence.OBSERVED) return false;
        if (snapshot.source() == Source.CACHE || snapshot.source() == Source.INFERRED) return false;
        if (virtualNeedsConfirmed && virtual(snapshot) && snapshot.confidence() != Confidence.CONFIRMED) return false;
        return true;
    }

    private static boolean virtual(StorageSnapshot snapshot) {
        return snapshot != null && (snapshot.source() == Source.AE2_TERMINAL || snapshot.source() == Source.LP_REQUEST_TABLE);
    }

    private static boolean validTarget(FlowObservation observation, StorageSnapshot snapshot) {
        if (snapshot == null || !usable(snapshot, false)) return false;
        if (snapshot.id().equals(observation.playerInventory().id())) return false;
        if (snapshot.source() == Source.PLAYER_INVENTORY || snapshot.source() == Source.AE2_TERMINAL
                || snapshot.source() == Source.LP_REQUEST_TABLE) return false;
        return true;
    }

    private static long stock(StorageSnapshot snapshot, ResourceKey key) {
        if (!usable(snapshot, false)) return 0L;
        long total = 0L;
        for (StorageEntry entry : snapshot.entries()) {
            if (entry.key().canonical().equals(key.canonical())
                    && (entry.confidence() == Confidence.CONFIRMED || entry.confidence() == Confidence.OBSERVED)) {
                total += entry.amount();
            }
        }
        return total;
    }
}
