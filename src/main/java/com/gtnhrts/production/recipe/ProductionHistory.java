package com.gtnhrts.production.recipe;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.gtnhrts.production.recipe.ProductionQueue.QueueEntry;
import com.gtnhrts.production.recipe.ProductionQueue.SavedEntry;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** Per-world order intents. Resuming an existing order is distinct from making a fresh copy. */
public final class ProductionHistory {
    public enum Result { COMPLETED, FAILED, CANCELLED }
    static final int LIMIT = 32;
    private static final Gson JSON = new Gson();
    // The Gson version supplied by the game can't deserialize record components.
    private static final class Saved {
        SavedEntry order;
        Result result;
        long time;
        String machine;
        int steps;

        Saved() {}

        Saved(QueueEntry entry, Result result, long time) {
            order = new SavedEntry(entry);
            this.result = result;
            this.time = time;
            // Keep display metadata, never an executable plan or a location from the old order.
            var plan = entry.getLastPlan();
            if (plan == null) return;
            if (plan.success) steps = plan.stages.size();
            if (plan.rootTree != null && plan.rootTree.recipe != null) machine = plan.rootTree.recipe.machineId;
        }
    }

    public static final class Row {
        private final Saved saved;
        private final ItemKey target;

        private Row(Saved saved, QueueEntry entry) {
            this.saved = saved;
            target = entry.displayTarget();
        }

        public String entryId() { return saved.order.id; }
        public ItemKey target() { return target; }
        public int count() { return saved.order.count; }
        public boolean isKit() { return saved.order.kitTargets != null; }
        public Result result() { return saved.result; }
        public long time() { return saved.time; }
        public int plannedSteps() { return saved.steps; }

        public String machineId() {
            if (saved.machine != null && !saved.machine.isBlank()) return saved.machine;
            // Older rows can still describe an explicit recipe, independently of today's patterns.
            var order = saved.order;
            String pin = order.pins == null ? null : order.pins.get(order.target);
            if (pin == null) pin = order.override;
            return PinnedRecipeSpec.recipeIdOf(pin).isEmpty() ? "" : PinnedRecipeSpec.machineIdOf(pin);
        }

        /** Fresh ID, original choices, no old plan, reservations, progress or machine locations. */
        public QueueEntry draft() {
            return saved.order.restore().previewWithCount(count());
        }
    }

    private List<Row> rows = List.of();
    private JsonElement cached;

    public List<Row> rows() { return rows; }

    public List<Row> completed() {
        return rows.stream().filter(row -> row.result() == Result.COMPLETED).toList();
    }

    public void record(QueueEntry entry, Result result) {
        if (entry == null || entry.target == null || result == null) return;
        var next = new ArrayList<Row>(LIMIT);
        next.add(new Row(new Saved(entry, result, System.currentTimeMillis()), entry));
        for (var previous : rows) {
            if (!entry.entryId.equals(previous.entryId())) next.add(previous);
            if (next.size() == LIMIT) break;
        }
        rows = List.copyOf(next);
        cached = null;
    }

    public void forget(Row row) {
        if (!rows.contains(row)) return;
        rows = rows.stream().filter(item -> item != row).toList();
        cached = null;
    }

    JsonElement snapshot() {
        if (rows.isEmpty()) return null;
        if (cached == null) cached = JSON.toJsonTree(rows.stream().map(row -> row.saved).toList());
        return cached;
    }

    void load(JsonElement data) {
        rows = List.of();
        cached = null;
        if (data == null || !data.isJsonArray()) return;
        var restored = new ArrayList<Row>();
        var seen = new HashSet<String>();
        for (var value : data.getAsJsonArray()) {
            if (restored.size() == LIMIT) break;
            try {
                var saved = JSON.fromJson(value, Saved.class);
                if (saved == null || saved.order == null || saved.result == null || saved.time <= 0) continue;
                var entry = saved.order.restore();
                if (entry != null && seen.add(entry.entryId)) restored.add(new Row(saved, entry));
            } catch (RuntimeException ignored) {
                // One stale item or old mod's tool description cannot invalidate the live queue.
            }
        }
        rows = List.copyOf(restored);
    }
}
