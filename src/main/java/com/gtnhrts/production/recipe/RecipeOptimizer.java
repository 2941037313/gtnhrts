package com.gtnhrts.production.recipe;

import com.gtnhrts.production.recipe.ProductionQueue.QueueEntry;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** 一次只比较一份库存快照。工作线程不访问订单，也不发布预览或保存样板。 */
public final class RecipeOptimizer {
    public static final int LIMIT = 48;
    public static final int MILLIS = 4000;

    public record Input(String id, long version, ItemKey target, int count, Map<String, String> pins,
                        Set<String> automatic, Map<ItemKey, Integer> stock, List<WorldStation> stations,
                        IRecipeSource source, ItemKey cell, BlockPos3 origin) {
        public Input {
            pins = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(pins));
            automatic = Set.copyOf(automatic);
            stock = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(stock));
            stations = List.copyOf(stations);
        }

        public static Input capture(ProductionQueue queue, QueueEntry row, Map<ItemKey, Integer> stock,
                                    List<WorldStation> stations, IRecipeSource source, ItemKey cell, BlockPos3 origin) {
            var automatic = new HashSet<>(row.automaticKeys());
            automatic.removeAll(queue.patterns().keySet());
            return new Input(row.entryId, row.editVersion(), row.target, row.getCount(),
                    queue.getEffectivePinnedRecipes(row), automatic, stock, stations, source, cell, origin);
        }

        ProductionPlan plan(Map<String, String> rules, BooleanSupplier stop) {
            if (stop.getAsBoolean()) throw new CancellationException();
            return ProductionPlanner.planWithPreview(target, count, true, stock, stations, source,
                    rules, cell, origin, null, stop);
        }
    }

    public record Cost(long ticks, long materials, int steps) {
        static Cost of(ProductionPlan plan) {
            long materials = plan.baseResourcesUsed.values().stream().mapToLong(n -> Math.max(0, n)).sum();
            return new Cost(Math.max(0, plan.timeline().remainingTicks()), materials, plan.stages.size());
        }

        // 仅对零缺口方案评分。每件耗材计一秒，每道工序计半秒。
        long score() { return ticks + 20L * materials + 10L * steps; }
    }

    public record Result(long generation, String id, long version, Map<String, String> choices,
                         Cost before, Cost after) {
        public Result { choices = Map.copyOf(choices); }
    }

    private static Thread daemon(Runnable r) {
        var thread = new Thread(r, "GTNH RTS recipe optimizer");
        thread.setDaemon(true);
        return thread;
    }

    // 即便某个模组读配方时不响应中断，也不会因反复点击而累积线程或积压快照。
    private static final ThreadPoolExecutor WORKER = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), RecipeOptimizer::daemon, new ThreadPoolExecutor.AbortPolicy());
    private static final ScheduledThreadPoolExecutor TIMER = new ScheduledThreadPoolExecutor(1, RecipeOptimizer::daemon);
    static {
        WORKER.allowCoreThreadTimeOut(true);
        TIMER.setRemoveOnCancelPolicy(true);
    }

    private volatile long generation;
    private volatile Run active;

    private static final class Run {
        final long generation;
        final long deadline;
        final BooleanSupplier obsolete;
        volatile int compared;
        volatile Result best;
        volatile boolean done, failed, expired;
        Future<?> worker, timer;

        Run(long generation, int milliseconds, BooleanSupplier obsolete) {
            this.generation = generation;
            this.obsolete = obsolete;
            deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(milliseconds);
        }

        void interrupt() {
            if (timer != null) timer.cancel(false);
            if (worker != null) {
                worker.cancel(true);
                WORKER.remove((Runnable) worker);
            }
        }
    }

    public boolean running() { return active != null && !active.done; }
    public int compared() { return active == null ? 0 : active.compared; }
    public Result result() {
        var run = active;
        return run == null || !run.done || run.failed || run.obsolete.getAsBoolean() ? null : run.best;
    }
    public boolean failed() { return active != null && active.failed; }
    public boolean expired() { return active != null && active.expired; }

    public synchronized void cancel() {
        generation++;
        var old = active;
        active = null;
        if (old != null) old.interrupt();
    }

    public synchronized boolean apply(QueueEntry row, Result result) {
        if (result == null || result != result() || generation != result.generation
                || !result.id.equals(row.entryId)) return false;
        boolean applied = row.applyRecommendations(result.version, result.choices);
        cancel();
        return applied;
    }

    public void start(Input input, boolean optimize, BooleanSupplier obsolete) {
        start(input, optimize, obsolete, LIMIT, MILLIS);
    }

    synchronized void start(Input input, boolean optimize, BooleanSupplier obsolete, int limit, int millis) {
        cancel();
        int budget = Math.max(1, Math.min(millis, MILLIS));
        var run = new Run(generation, budget, obsolete);
        active = run;
        BooleanSupplier stop = () -> generation != run.generation || run.done || obsolete.getAsBoolean()
                || System.nanoTime() >= run.deadline;
        run.timer = TIMER.schedule(() -> finish(run, true, obsolete.getAsBoolean()), budget, TimeUnit.MILLISECONDS);
        try {
            run.worker = WORKER.submit(() -> {
                try {
                    search(run, input, optimize, stop, Math.min(limit, LIMIT));
                } catch (CancellationException ignored) {
                    // The deadline may have elapsed inside the planner.
                } catch (RuntimeException | LinkageError error) {
                    if (!stop.getAsBoolean()) run.failed = true;
                } finally {
                    finish(run, System.nanoTime() >= run.deadline, obsolete.getAsBoolean());
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException busy) {
            run.failed = true;
            finish(run, false, false);
        }
    }

    private synchronized void finish(Run run, boolean timeout, boolean obsolete) {
        if (active != run || run.done) return;
        if (obsolete) run.best = null;
        run.expired = timeout;
        run.done = true;
        if (timeout) run.interrupt();
        else run.timer.cancel(false);
    }

    private synchronized void offer(Run run, Result result) {
        if (active == run && !run.done && System.nanoTime() < run.deadline) run.best = result;
    }

    private void search(Run run, Input in, boolean optimize, BooleanSupplier stop, int limit) {
        var relaxed = new LinkedHashMap<>(in.pins);
        relaxed.remove(ProductionQueue.MANUAL_TREE_KEY);
        if (!optimize) {
            var tree = in.plan(relaxed, stop);
            var choices = complete(tree, relaxed, stop);
            if (!stop.getAsBoolean() && !choices.isEmpty())
                offer(run, new Result(run.generation, in.id, in.version, choices, null, null));
            return;
        }

        var baseline = in.plan(in.pins, stop);
        if (!feasible(baseline)) {
            run.failed = true;
            return;
        }
        var cost = Cost.of(baseline);
        var locked = new LinkedHashMap<>(relaxed);
        in.automatic.forEach(locked::remove);
        var required = new HashSet<String>();
        var visited = new HashSet<ItemKey>();
        var pending = new ArrayDeque<RecipeTreeNode>();
        pending.add(baseline.rootTree);
        var nodes = new ArrayDeque<RecipeTreeNode>();
        while (!pending.isEmpty() && !stop.getAsBoolean()) {
            var node = pending.remove();
            pending.addAll(node.children);
            if (node.recipe == null || node.item == null || !visited.add(node.item)) continue;
            if (ProductionQueue.lookupPinnedValue(locked, node.item) != null) required.add(node.item.canonicalKey());
            else if (!ProductionQueue.stockOnly(locked, node.item)) nodes.add(node);
        }

        // 逐次尝试替换一条路线。下一轮从已验证的最优组合继续，不枚举笛卡尔积。
        var costs = in.source.costGraph(in.stations);
        var best = new LinkedHashMap<>(relaxed);
        long score = cost.score();
        for (var node : nodes) {
            if (stop.getAsBoolean() || run.compared >= limit) return;
            String key = node.item.canonicalKey();
            var seen = new HashSet<String>();
            seen.add(pin(node.recipe));
            if (node.recipe.kind == RecipeStep.Kind.PASSIVE_LINE) continue;
            var candidates = new java.util.ArrayList<>(in.source.enabledProductionRecipes(node.item));
            candidates.removeIf(step -> !RecipeDirection.automatic(step));
            if (costs != null) {
                var quotes = new java.util.IdentityHashMap<RecipeStep, Double>();
                for (var step : candidates) {
                    if (stop.getAsBoolean()) return;
                    int batches = 1 + (Math.max(1, node.requiredCount) - 1) / step.primaryOutputCount;
                    quotes.put(step, costs.quote(step, in.stock, batches));
                }
                candidates.sort(java.util.Comparator.comparingDouble(quotes::get));
            }
            for (var step : candidates) {
                if (stop.getAsBoolean() || run.compared >= limit) return;
                String pin = pin(step);
                if (pin == null || !seen.add(pin)) continue;
                run.compared++;
                var trial = new LinkedHashMap<>(best);
                trial.put(key, pin);
                var candidate = in.plan(trial, stop);
                if (!feasible(candidate)) continue;
                trial.putAll(complete(candidate, trial, stop));
                if (in.pins.containsKey(ProductionQueue.MANUAL_TREE_KEY))
                    trial.put(ProductionQueue.MANUAL_TREE_KEY, "1");
                // 用实际模式重放。不能靠自动回退、丢掉父分支上的手选或缺设备的预览获胜。
                var replay = in.plan(trial, stop);
                if (!feasible(replay) || stop.getAsBoolean()) continue;
                var used = new HashSet<String>();
                boolean matches = true;
                for (var stage : replay.stages) {
                    var recipe = stage.recipe.physical();
                    var item = recipe.primaryOutput;
                    var choice = ProductionQueue.lookupPinnedValue(trial, item);
                    if (choice != null && !PinnedRecipeSpec.matchesPinned(recipe, choice)) matches = false;
                    used.add(item.canonicalKey());
                }
                if (!matches || !used.contains(key) || !used.containsAll(required)) continue;
                var next = Cost.of(replay);
                if (next.score() >= score) continue;
                var changes = new LinkedHashMap<String, String>();
                trial.forEach((k, v) -> {
                    if (used.contains(k) && !v.equals(in.pins.get(k))) changes.put(k, v);
                });
                if (changes.isEmpty() || stop.getAsBoolean()) continue;
                score = next.score();
                best = new LinkedHashMap<>(relaxed);
                best.putAll(changes);
                offer(run, new Result(run.generation, in.id, in.version, changes, cost, next));
            }
        }
    }

    private static boolean feasible(ProductionPlan plan) {
        return plan.success && plan.rootTree != null && plan.missing.isEmpty() && plan.routeStationShortfalls.isEmpty();
    }

    private static String pin(RecipeStep recipe) {
        return PinnedRecipeSpec.encodeIndexedChoice(recipe.physical());
    }

    private static Map<String, String> complete(ProductionPlan plan, Map<String, String> rules, BooleanSupplier stop) {
        var result = new LinkedHashMap<String, String>();
        if (plan.rootTree == null) return result;
        var pending = new ArrayDeque<RecipeTreeNode>();
        pending.add(plan.rootTree);
        while (!pending.isEmpty()) {
            if (stop.getAsBoolean()) throw new CancellationException();
            var node = pending.remove();
            pending.addAll(node.children);
            var item = node == plan.rootTree ? plan.target : node.item;
            if (node.recipe == null || item == null || ProductionQueue.stockOnly(rules, item)
                    || ProductionQueue.lookupPinnedValue(rules, item) != null) continue;
            String pin = pin(node.recipe);
            if (pin != null && !pin.isBlank()) result.putIfAbsent(item.canonicalKey(), pin);
        }
        return result;
    }
}
