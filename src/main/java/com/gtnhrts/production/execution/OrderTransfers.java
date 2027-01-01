package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

import java.util.*;
import static com.gtnhrts.production.execution.ItemMovements.Action;

/** Per-order confirmed quantities and still-relevant ports. Never count a location as stock. */
public final class OrderTransfers {
    record Key(int stage, Action action, BlockPos3 pos, ItemKey item) {}
    final Map<Key, Integer> totals = new LinkedHashMap<>();
    private final Map<BlockPos3, Set<ItemKey>> ports = new LinkedHashMap<>();
    private final Set<BlockPos3> scoped = new LinkedHashSet<>();
    // An old-stock floor survives a reload, but never authorizes a click on a replacement tile.
    private record Output(int stage, BlockPos3 port, ItemKey item) {}
    private final Map<Output, Integer> floors = new LinkedHashMap<>();

    // 一组并行高炉只有一份待收量。不同出口、不同窗口和重新登录共用，零余额也要保存。
    record OutputGroup(int stage, ItemKey item, Set<BlockPos3> ports) {}
    private final Map<OutputGroup, Integer> due = new LinkedHashMap<>();

    Map<OutputGroup, Integer> balances() { return Map.copyOf(due); }

    public int remaining(BlockPos3 port, ItemKey item) {
        if (item == null) return Integer.MAX_VALUE;
        int total = -1;
        for (var entry : due.entrySet()) {
            var group = entry.getKey();
            if (group.ports.contains(port) && group.item.matches(item))
                total = StageSupplies.add(Math.max(0, total), entry.getValue());
        }
        // 旧存档、概率配方和无法确定投入量的工序沿用实收逻辑。
        return total < 0 ? Integer.MAX_VALUE : total;
    }

    public int receive(BlockPos3 port, ItemKey item, int moved, boolean shared) {
        if (item == null || moved <= 0) return moved;
        int left = moved;
        boolean tracked = false;
        for (var entry : due.entrySet()) {
            var group = entry.getKey();
            if (!group.ports.contains(port) || !group.item.matches(item)) continue;
            tracked = true;
            int n = Math.min(left, entry.getValue());
            entry.setValue(entry.getValue() - n);
            left -= n;
            if (left == 0) break;
        }
        return tracked && shared ? moved - left : moved;
    }

    String outputHint(ItemKey item) {
        return floors.entrySet().stream().filter(entry -> entry.getKey().item.equals(item))
                .map(entry -> " @" + entry.getKey().port + " · 投料前 " + entry.getValue())
                .limit(3).collect(java.util.stream.Collectors.joining());
    }

    private void rememberFloors(int stage, ItemKey item, Map<BlockPos3, Integer> before) {
        if (before != null) before.forEach((pos, count) -> {
            if (pos != null && count != null && count >= 0) floors.put(new Output(stage, pos, item), count);
        });
    }

    void add(int stage, Action action, BlockPos3 pos, ItemKey item, int amount) {
        if (amount > 0 && item != null && pos != null)
            totals.merge(new Key(stage, action, pos, item), amount, StageSupplies::add);
    }

    Map<ItemKey, Integer> completedExtras(com.gtnhrts.production.recipe.ProductionPlan plan,
                                          java.util.function.IntPredicate done) {
        var received = new LinkedHashMap<ItemKey, Integer>();
        totals.forEach((key, amount) -> {
            if ((key.action != Action.RECEIVE && key.action != Action.SUPPLY) || key.stage < 0 || key.stage >= plan.stages.size() || !done.test(key.stage)) return;
            var recipe = plan.stages.get(key.stage).recipe;
            if (!recipe.primaryOutput.equals(key.item)
                    && recipe.extraOutputs.stream().anyMatch(extra -> extra.item.equals(key.item)))
                received.merge(key.item, amount, StageSupplies::add);
        });
        return received;
    }

    void merge(OrderTransfers other) {
        other.totals.forEach((key, n) -> totals.merge(key, n, StageSupplies::add));
    }

    private void port(BlockPos3 pos, ItemKey item) {
        ports.computeIfAbsent(pos, ignored -> new LinkedHashSet<>()).add(item);
    }

    void track(ActiveMachineRun run) {
        if (run.checkingOldOutputs || run.hasUntouchedInputs() && !run.loadedOnce && !run.creditedInputs
                && run.interruptedTransfer == null && !run.hasFluidReturns()) return;
        var stage = run.stage;
        if (run.boundLine != null) {
            if (JobRecoveryManager.outstandingOutput(run) > 0)
                rememberFloors(stage.stageIndex, stage.recipe.primaryOutput, run.baselineOutputSnapshot);
            for (var extra : stage.recipe.extraOutputs)
                if (run.collectsExtra(extra.item) && (long) run.batchesAvailableForHarvest() * extra.count
                        > run.lineExtras.getOrDefault(extra.item, 0))
                    rememberFloors(stage.stageIndex, extra.item, run.lineBaselines.get(extra.item));
            return;
        }
        if (run.assignedStation == null) return;
        var controllers = MachinePorts.controllers(run);
        if (run.isMultiblock() && stage.recipe.outputChance == 10000 && !stage.recipe.hasChancedInputs()
                && run.interruptedTransfer == null && run.fullyFedBatches() > 0) {
            var product = stage.recipe.primaryOutput;
            var exits = new LinkedHashSet<BlockPos3>();
            for (var machine : controllers) exits.addAll(product.isFluid() ? machine.outputHatches : machine.outputBuses);
            if (!exits.isEmpty()) due.put(new OutputGroup(stage.stageIndex, product, Set.copyOf(exits)),
                    Math.min(run.uncollectedFedOutput(), Math.max(0, stage.expectedOutputCount - run.collectedOutput)));
        }
        for (var machine : controllers) {
            if (!run.isMultiblock()) {
                if (machine.type == com.gtnhrts.world.StationType.GT_SINGLEBLOCK) {
                    port(machine.pos, stage.recipe.primaryOutput);
                    for (var extra : stage.recipe.extraOutputs) port(machine.pos, extra.item);
                    for (var key : run.catalystsLoaded) port(machine.pos, key);
                    stage.consumedInputs.forEach((key, total) -> {
                        var remaining = key.isFluid() ? run.remainingFluidsToLoad : run.remainingItemsToLoad;
                        if (remaining.getOrDefault(key, 0) < total) port(machine.pos, key);
                    });
                }
                continue;
            }
            scoped.add(machine.pos);
            run.loadedBusItems.forEach((pos, items) -> {
                if (machine.inputBuses.contains(pos)) items.keySet().forEach(key -> port(pos, key));
            });
            for (var entry : totals.entrySet()) {
                var k = entry.getKey();
                if (k.stage != stage.stageIndex || k.action != Action.LOAD && k.action != Action.USE) continue;
                if (machine.inputBuses.contains(k.pos) || machine.inputHatches.contains(k.pos)) port(k.pos, k.item);
            }
            var primary = stage.recipe.primaryOutput;
            if (run.collectedOutput < stage.expectedOutputCount) outputs(machine, primary);
            for (var extra : stage.recipe.extraOutputs)
                if (!extra.item.equals(primary) && run.maximumByproduct(extra.count) > run.receivedByproducts.getOrDefault(extra.item, 0))
                    outputs(machine, extra.item);
            for (var key : run.catalystsLoaded) for (var bus : machine.inputBuses) port(bus, key);
        }
    }

    private void outputs(WorldStation station, ItemKey item) {
        for (var pos : item.isFluid() ? station.outputHatches : station.outputBuses) port(pos, item);
    }

    public boolean includes(BlockPos3 controller, BlockPos3 pos) {
        return !scoped.contains(controller) || ports.containsKey(pos);
    }

    public boolean accepts(BlockPos3 pos, ItemKey item) {
        var allowed = ports.get(pos);
        return allowed == null || item != null && allowed.stream().anyMatch(key -> key.matches(item));
    }

    boolean same(OrderTransfers other) {
        return totals.equals(other.totals) && ports.equals(other.ports) && scoped.equals(other.scoped)
                && floors.equals(other.floors) && due.equals(other.due);
    }

    private static String at(BlockPos3 pos) { return pos.x + "," + pos.y + "," + pos.z; }

    void write(Properties p) {
        due.forEach((group, count) -> p.setProperty("due." + group.stage + "," + group.item.canonicalKey(),
                count + ";" + group.ports.stream().map(OrderTransfers::at).sorted()
                        .collect(java.util.stream.Collectors.joining(";"))));
        floors.forEach((key, amount) -> p.setProperty("floor." + key.stage + "," + at(key.port)
                + "," + key.item.canonicalKey(), amount.toString()));
        totals.forEach((key, amount) -> p.setProperty("move." + key.stage + "," + key.action + "," + at(key.pos)
                + "," + key.item.canonicalKey(), amount.toString()));
        scoped.forEach(pos -> p.setProperty("scope." + at(pos), "1"));
        ports.forEach((pos, items) -> items.forEach(item -> p.setProperty("port." + at(pos) + "," + item.canonicalKey(), "1")));
    }

    private static BlockPos3 position(String[] fields, int i) {
        return new BlockPos3(Integer.parseInt(fields[i]), Integer.parseInt(fields[i+1]), Integer.parseInt(fields[i+2]));
    }

    static OrderTransfers read(Properties p) {
        var result = new OrderTransfers();
        for (String name : p.stringPropertyNames()) {
            if (name.startsWith("due.")) {
                var key = name.substring(4).split(",", 2);
                var item = ItemKey.fromCanonicalKey(key[1]);
                var values = p.getProperty(name).split(";");
                var exits = new LinkedHashSet<BlockPos3>();
                for (int i = 1; i < values.length; i++) exits.add(position(values[i].split(","), 0));
                if (item != null && !exits.isEmpty()) result.due.put(
                        new OutputGroup(Integer.parseInt(key[0]), item, Set.copyOf(exits)), Integer.parseInt(values[0]));
            } else if (name.startsWith("floor.")) {
                var fields = name.substring(6).split(",", 5);
                var item = ItemKey.fromCanonicalKey(fields[4]);
                if (item != null) result.rememberFloors(Integer.parseInt(fields[0]), item,
                        Map.of(position(fields, 1), Integer.parseInt(p.getProperty(name))));
            } else if (name.startsWith("move.")) {
                var fields = name.substring(5).split(",", 6);
                result.add(Integer.parseInt(fields[0]), Action.valueOf(fields[1]), position(fields, 2),
                        ItemKey.fromCanonicalKey(fields[5]), Integer.parseInt(p.getProperty(name)));
            } else if (name.startsWith("scope.")) result.scoped.add(position(name.substring(6).split(","), 0));
            else if (name.startsWith("port.")) {
                var fields = name.substring(5).split(",", 4);
                var item = ItemKey.fromCanonicalKey(fields[3]);
                if (item != null) result.port(position(fields, 0), item);
            }
        }
        return result;
    }
}
