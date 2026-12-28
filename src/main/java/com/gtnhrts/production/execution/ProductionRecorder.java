package com.gtnhrts.production.execution;

import com.gtnhrts.FailureLog;
import com.gtnhrts.Tags;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

import static com.gtnhrts.production.execution.ProductionSnapshot.*;

/** A passive observer of one execution. Queue entry identity survives a retry, run identity does not. */
public final class ProductionRecorder {
    public enum File {
        METADATA, INITIAL, PLAN, CHECKPOINT, ACTIONS, DECISIONS, TRANSFERS, MACHINES, SUMMARY;
        public String path(long sequence) {
            return switch (this) {
                case METADATA -> "metadata.json";
                case INITIAL -> "initial-state.json.gz";
                case PLAN -> "plan.json.gz";
                case CHECKPOINT -> "checkpoints/" + sequence + ".json.gz";
                case SUMMARY -> "summary.json";
                default -> name().toLowerCase(java.util.Locale.ROOT) + ".jsonl";
            };
        }
    }

    public record Event(UUID order, UUID run, long sequence, long wallMs, long elapsedNanos,
                        int clientTick, long jobTick, int revision, int action, int stage,
                        File file, String kind, Object data, long dropped) {}

    // Helpers shared with manual operations must never log unrelated clicks or a different job.
    private static final ThreadLocal<ProductionRecorder> ACTIVE = new ThreadLocal<>();
    // All retained payloads are immutable ProductionSnapshot values. No global "last job":
    // several orders can alternate on the same client thread.
    public record Archive(Event metadata, Event plan, Event initialState, Event state, Event summary,
                          Map<String, Event> reservations, List<Event> decisions, List<Event> actions,
                          List<Event> transfers, List<Event> machines) {}

    private final History history = new History();

    static Archive currentArchive() {
        var recorder = ACTIVE.get();
        return recorder == null ? null : recorder.archive();
    }

    Archive archive() { return history.snapshot(); }

    private final UUID order, run = UUID.randomUUID();
    private final long start = System.nanoTime();
    private final Predicate<Event> sink;
    private long sequence, dropped, jobTick, checkpointTick;
    private int clientTick, revision, actions, action, stage = -1, completed;
    private String state;
    private Map<Integer, Stack> lastSlots;
    private final Map<Integer, Integer> activeMachines = new HashMap<>();
    private final Map<String, Object> lastReservations = new HashMap<>();
    private List<Object> choices;
    private List<Object> lastWait;
    private String selected, lastWaitReason;
    private boolean closed;

    ProductionRecorder(String entry, Predicate<Event> sink) {
        order = entry == null || entry.isEmpty() ? UUID.randomUUID()
                : UUID.nameUUIDFromBytes(entry.getBytes(StandardCharsets.UTF_8));
        this.sink = sink;
    }

    static ProductionRecorder open(String entry) {
        return FailureLog.productionEnabled() ? new ProductionRecorder(entry, FailureLog::production) : null;
    }

    void guard(Runnable work) {
        if (closed) return;
        try {
            work.run();
        } catch (RuntimeException | LinkageError ignored) {
            // An unsupported mod item / transient world must not turn a successful action into a retry.
            dropped++;
        }
    }

    static boolean observing() { return ACTIVE.get() != null; }

    public static void observe(Consumer<ProductionRecorder> observer) {
        var recorder = ACTIVE.get();
        if (recorder != null) recorder.guard(() -> observer.accept(recorder));
    }

    void enter(Minecraft mc, long tick) {
        ACTIVE.set(this);
        jobTick = tick;
        clientTick = mc == null || mc.thePlayer == null ? -1 : mc.thePlayer.ticksExisted;
    }

    void leave() {
        ACTIVE.remove();
    }

    private void send(File file, String kind, Object data) {
        Event event = new Event(order, run, ++sequence, System.currentTimeMillis(), System.nanoTime() - start,
                clientTick, jobTick, revision, action, stage, file, kind, data, dropped);
        guard(() -> history.add(event));
        try {
            if (!sink.test(event)) dropped++;
        } catch (RuntimeException | LinkageError ignored) {
            dropped++;
        }
    }

    void begin(Minecraft mc, ProductionPlan plan, List<WorldStation> stations, int requested,
               boolean recovery, boolean projection) {
        clientTick = mc == null || mc.thePlayer == null ? -1 : mc.thePlayer.ticksExisted;
        state = "RUNNING";
        guard(() -> send(File.METADATA, "OPEN", fields("schema", 1, "version", Tags.VERSION,
                "target", plan.target.canonicalKey(), "requested", requested, "remaining", plan.targetCount,
                "recovery", recovery, "projection", projection)));
        guard(() -> send(File.PLAN, "PLAN", plan(plan)));
        guard(() -> lastSlots = slots(mc));
        guard(() -> send(File.INITIAL, "INITIAL", fields("player", position(mc), "slots", lastSlots,
                "stations", stations.stream().map(ProductionSnapshot::station).toList(),
                "cachedStorage", mc == null ? null : cachedStorage())));
    }

    private Object cachedStorage() {
        try {
            return storage(StationRegistry.get());
        } catch (RuntimeException | LinkageError ignored) {
            dropped++;
            return null;
        }
    }

    void revised(ProductionPlan plan) {
        revision++;
        endWait();
        send(File.CHECKPOINT, "PLAN_CHANGED", plan(plan));
    }

    void clock(long tick) { jobTick = tick; }

    void lifecycle(String next, String reason) {
        if (next.equals(state)) return;
        endWait();
        state = next;
        send(File.ACTIONS, next, fields("reason", reason));
    }

    void finish(String result, String reason) {
        if (closed) return;
        guard(() -> {
            if (action != 0) endAction("INTERRUPTED", reason);
            endWait();
            send(File.SUMMARY, result, fields("actions", actions, "stagesCompleted", completed, "reason", reason));
        });
        closed = true;
    }

    void checkpoint(Minecraft mc, boolean[] done, Map<Integer, ActiveMachineRun> running, boolean force) {
        if (!force && jobTick - checkpointTick < 1200) return;
        checkpointTick = jobTick;
        lastSlots = slots(mc);
        var finished = new ArrayList<Integer>();
        for (int i = 0; i < done.length; i++) if (done[i]) finished.add(i);
        send(File.CHECKPOINT, "STATE", fields("player", position(mc), "slots", lastSlots, "completed", List.copyOf(finished),
                "state", state, "running", running.values().stream().map(ProductionSnapshot::machine).toList(),
                "reservations", Map.copyOf(lastReservations)));
    }

    void inventory(Minecraft mc) {
        var current = slots(mc);
        if (current == null || current.equals(lastSlots)) return;
        var changes = new ArrayList<Object>();
        for (int i = -1; i < mc.thePlayer.inventory.mainInventory.length; i++) {
            if (lastSlots == null || !Objects.equals(current.get(i), lastSlots.get(i)))
                changes.add(fields("slot", i, "stack", current.get(i), "empty", !current.containsKey(i)));
        }
        send(File.TRANSFERS, "SLOTS", List.copyOf(changes));
        lastSlots = current;
    }

    void startAction(String name, int index, BlockPos3 target, boolean load, boolean collect, Minecraft mc) {
        if (action != 0) endAction("INTERRUPTED", null);
        endWait();
        stage = index;
        action = ++actions;
        send(File.ACTIONS, "START", fields("name", name, "target", pos(target), "load", load,
                "collect", collect, "player", position(mc)));
    }

    void endAction(String outcome, String reason) {
        if (action == 0) return;
        send(File.ACTIONS, outcome, fields("reason", reason));
        action = 0;
        stage = -1;
    }

    void received(int index, int total) {
        send(File.ACTIONS, "OUTPUT_CONFIRMED", fields("index", index, "cumulative", total));
    }

    void completed(int index) {
        completed++;
        activeMachines.remove(index);
        send(File.ACTIONS, "STAGE_COMPLETED", fields("index", index));
    }

    void station(int index, WorldStation station, double score) {
        if (choices != null) choice(index, "STATION_CANDIDATE", fields("pos", pos(station.pos), "score", score));
    }

    void activity(ActiveMachineRun run, int active) {
        Integer previous = activeMachines.put(run.stage.stageIndex, active);
        if (previous == null || previous != active)
            send(File.MACHINES, "OBSERVED", fields("active", active, "machine", machine(run)));
    }

    public void transfer(String kind, BlockPos3 at, ItemKey key, int count) {
        if (count > 0) send(File.TRANSFERS, kind, fields("pos", pos(at), "key",
                key == null ? null : key.canonicalKey(), "amount", count, "unit", key != null && key.isFluid() ? "mB" : "item"));
    }

    public void machineTransfer(ActiveMachineRun run, String kind, ItemKey key, int count) {
        transfer(kind, run.assignedStation == null ? null : run.assignedStation.pos, key, count);
        send(File.MACHINES, "SETTLED", machine(run));
    }

    record Hold(int owner, String item, int count) {}

    void reservations(String scope, int exclude, Map<ItemKey, Integer> held, List<Hold> owners) {
        var value = fields("exceptStage", exclude, "items", amounts(held),
                "owners", owners == null ? null : List.copyOf(owners));
        if (!value.equals(lastReservations.put(scope, value)))
            send(File.TRANSFERS, scope, value);
    }

    void supplies(int index, Map<ItemKey, Integer> deficits) {
        send(File.TRANSFERS, "SUPPLY_NEED", fields("index", index, "items", amounts(deficits)));
    }

    void fuel(int index, int remaining, int burn, int loaded, int perItem, int missing) {
        send(File.MACHINES, "FUEL_CHECK", fields("index", index, "smelts", remaining, "burnTicks", burn,
                "loaded", loaded, "ticksPerItem", perItem, "missingTicks", missing));
    }

    // Record only the candidates actually examined. Never call the scheduler, inventory planner or pathfinder again.
    void beginDecision() {
        choices = new ArrayList<>();
        selected = null;
    }

    void choice(int index, String reason, Object detail) {
        if (choices != null) choices.add(fields("index", index, "reason", reason, "detail", detail));
    }

    void selected(int index, String kind) {
        if (choices != null && selected == null) {
            selected = kind;
            choice(index, "SELECTED", kind);
        }
    }

    private void endWait() {
        if (lastWait == null) return;
        lastWait = null;
        send(File.DECISIONS, "WAIT_END", null);
    }

    void endDecision(String fallback, boolean started) {
        String reason = !started || selected == null ? fallback : selected;
        if (choices == null) return;
        var considered = List.copyOf(choices);
        choices = null;
        if (!started && considered.equals(lastWait) && Objects.equals(reason, lastWaitReason)) return;
        endWait();
        if (!started) {
            lastWait = considered;
            lastWaitReason = reason;
        }
        send(File.DECISIONS, started ? "DISPATCH" : "WAIT_BEGIN",
                fields("result", reason, "selectedRule", selected, "choices", considered));
    }

    // Limit retained data by both count and estimated payload size. Large storage snapshots and
    // candidate lists must not turn a fixed number of events into an unbounded history.
    private static final int MIB = 1024 * 1024;

    private static long weight(Object value) {
        if (value instanceof String s) return 40L + 2L * s.length();
        if (value instanceof Stack stack) return 48 + weight(stack.key());
        if (value instanceof Hold hold) return 32 + weight(hold.item());
        long size = 48;
        if (value instanceof Map<?, ?> map) {
            for (var entry : map.entrySet()) {
                size += 48 + weight(entry.getKey()) + weight(entry.getValue());
                if (size > 8 * MIB) break;
            }
        } else if (value instanceof List<?> list) {
            for (Object item : list) {
                size += 8 + weight(item);
                if (size > 8 * MIB) break;
            }
        }
        return size;
    }

    private static final class Ring {
        private record Entry(Event event, int size) {}
        private final ArrayDeque<Entry> entries = new ArrayDeque<>();
        private int bytes;

        void add(Event event, long size) {
            if (size > MIB) return;
            while (entries.size() >= 256 || bytes + size > MIB) bytes -= entries.removeFirst().size();
            entries.addLast(new Entry(event, (int) size));
            bytes += (int) size;
        }

        List<Event> copy() { return entries.stream().map(Entry::event).toList(); }
    }

    private static final class History {
        private Event metadata, plan, initial, state, summary;
        private final Map<String, Event> reservations = new HashMap<>();
        private final Ring decisions = new Ring(), actions = new Ring(), transfers = new Ring(), machines = new Ring();

        synchronized void add(Event e) {
            long size = 160 + weight(e.kind()) + weight(e.data());
            switch (e.file()) {
                case METADATA -> metadata = size <= MIB ? e : null;
                case PLAN -> plan = size <= 8 * MIB ? e : null;
                case INITIAL -> initial = size <= 2 * MIB ? e : withoutStorage(e);
                case CHECKPOINT -> {
                    if ("PLAN_CHANGED".equals(e.kind())) plan = size <= 8 * MIB ? e : null;
                    else state = size <= 2 * MIB ? e : null;
                }
                case SUMMARY -> summary = size <= MIB ? e : null;
                case DECISIONS -> decisions.add(e, size);
                case ACTIONS -> actions.add(e, size);
                case MACHINES -> machines.add(e, size);
                case TRANSFERS -> {
                    if ("SOLID_RESERVE".equals(e.kind()) || "CARRIED_RESERVE".equals(e.kind())) {
                        if (size <= MIB) reservations.put(e.kind(), e);
                        else reservations.remove(e.kind());
                    }
                    transfers.add(e, size);
                }
            }
        }

        private static Event withoutStorage(Event e) {
            var data = new HashMap<>((Map<?, ?>) e.data());
            data.remove("cachedStorage");
            if (weight(data) > 2 * MIB) return null;
            return new Event(e.order(), e.run(), e.sequence(), e.wallMs(), e.elapsedNanos(), e.clientTick(),
                    e.jobTick(), e.revision(), e.action(), e.stage(), e.file(), e.kind(), Map.copyOf(data), e.dropped());
        }

        synchronized Archive snapshot() {
            if (metadata == null || plan == null) return null;
            return new Archive(metadata, plan, initial, state, summary, Map.copyOf(reservations),
                    decisions.copy(), actions.copy(), transfers.copy(), machines.copy());
        }
    }
}
