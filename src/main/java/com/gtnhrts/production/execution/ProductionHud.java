package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.actions.CraftStationAction;
import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.execution.actions.StorageDepositAction;
import com.gtnhrts.production.execution.actions.StorageFetchAction;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionTimeline;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.MachineReading;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorkshopObservations;
import com.gtnhrts.world.WorldStation;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** Immutable HUD facts. Times are in ticks, -1 means unknown. No action, world or inventory is retained. */
public record ProductionHud(String product, int received, int goal, boolean fluid, long orderTicks,
                            TaskReport.State state, String machine, BlockPos3 controller, String action,
                            int batch, boolean batchFluid, long batchTicks, boolean measured, ProductionWork work,
                            Move move, String power) {
    public enum Phase { FETCH, SEARCH, LOAD, CRAFT, COLLECT, STORE }
    public record Move(Phase phase, String route, ItemKey item, int done, int goal) {
        public boolean fluid() { return phase != Phase.STORE && item != null && liquid(item); }
    }
    record Activity(String text, Move move) {
        Activity(String text) { this(text, null); }
    }

    public ProductionHud(String product, int received, int goal, boolean fluid, long orderTicks,
                         TaskReport.State state, String machine, BlockPos3 controller, String action,
                         int batch, boolean batchFluid, long batchTicks, boolean measured, ProductionWork work) {
        this(product, received, goal, fluid, orderTicks, state, machine, controller, action,
                batch, batchFluid, batchTicks, measured, work, null, "");
    }

    public ProductionHud(String product, int received, int goal, boolean fluid, long orderTicks,
                         TaskReport.State state, String machine, BlockPos3 controller, String action,
                         int batch, boolean batchFluid, long batchTicks, boolean measured) {
        this(product, received, goal, fluid, orderTicks, state, machine, controller, action,
                batch, batchFluid, batchTicks, measured, null);
    }

    static boolean liquid(ItemKey item) { return item.isFluid() || item.isSmelteryFluid(); }

    static ProductionHud message(String name, int received, int goal, boolean fluid, TaskReport.State state,
                                 String machine, String action) {
        return new ProductionHud(name, received, goal, fluid, -1, state, machine, null, action, 0, false, -1, false);
    }

    ProductionHud completed() {
        return new ProductionHud(product, received, goal, fluid, 0, TaskReport.State.WORKING, "", null,
                goal > 0 && received < goal ? zhEn("本单已结束", "Order ended") : zhEn("已完成", "Completed"),
                0, false, -1, false);
    }

    // StationDiagnostics.explain lists the required tier first, then the accessible tier or
    // a single furnace's power and effective heat. Coil base heat is not effective heat.
    private static final Pattern TIER = Pattern.compile("([A-Za-z]+) T(\\d{1,2})\\b");
    private static final Pattern HEAT = Pattern.compile("(\\d+) K");
    private static final Pattern EFFECTIVE = Pattern.compile("(?:有效炉温 |Effective heat |检测到 |detected )(\\d+ K)");

    private static String stationAdvice(String reason) {
        boolean method = reason.startsWith("该做法需 ") || reason.startsWith("Method requires ");
        if (method) {
            var tier = TIER.matcher(reason);
            if (tier.find()) {
                String need = tier.group(1);
                int required = Integer.parseInt(tier.group(2));
                if (tier.find() && Integer.parseInt(tier.group(2)) < required)
                    return TaskReport.voltage(need, tier.group(1));
            }
        }
        var heat = HEAT.matcher(reason);
        if ((method || reason.startsWith("需炉温 ") || reason.startsWith("Heat required ")) && heat.find()) {
            var current = EFFECTIVE.matcher(reason);
            String need = heat.group(1) + " K";
            if (current.find() && !current.group(1).equals(need)) {
                boolean estimated = reason.contains("（推算）") || reason.contains("(calculated)");
                return zhEn("炉温需 " + need + (estimated ? "，当前约 " : "，当前 "),
                        "Heat " + need + (estimated ? ", now ~" : ", now ")) + current.group(1);
            }
            return zhEn("请核对炉温，需 ", "Check heat, need ") + need;
        }
        String specific = TaskReport.machineAdvice(reason, reason.toLowerCase(java.util.Locale.ROOT));
        return specific.isEmpty() ? zhEn("缺可用机器，请检查等级和工作区", "Check station tier and work area") : specific;
    }

    static String guidance(ProductionPlan plan, TaskReport report) {
        if (plan != null && !plan.success && !plan.missing.isEmpty()) {
            var gap = plan.missing.get(0);
            if (gap.stationMissing) return stationAdvice(report.reason());
            if (gap.unavailablePin() || gap.missingPattern()) return zhEn("缺可用配方，请重选", "Reselect the missing recipe");
            if (gap.item != null && (plan.rootTree == null || !plan.rootTree.hasUnverifiedBranch))
                return zhEn("请补充 ", "Restock ") + TaskReport.amount(gap.item, gap.missingCount);
        }
        if (plan != null && plan.rootTree != null && plan.rootTree.hasUnverifiedBranch)
            return zhEn("请核实库存和取料权限", "Verify stock and access");
        if (plan != null && plan.hasUnavailableOutputRecipe())
            return zhEn("缺可用配方，请重选", "Reselect the missing recipe");
        return TaskReport.diagnose(report.state(), report.task(), report.step(), report.reason(), "").brief();
    }

    static ProductionHud waiting(String product, int received, int goal, boolean fluid) {
        return message(product, received, goal, fluid, TaskReport.State.WORKING, "",
                zhEn("关窗后自动继续", "Close window to resume"));
    }

    record Visit(IExecutionStep step, WorldStation station, boolean load, boolean collect, boolean paused,
                 boolean ready, String review, ActiveMachineRun protection, WorldStation supply, boolean waiting) {}

    private record Cycle(WorldStation station, int amount, long left, long duration, boolean measured,
                         MachineReading reading, HudCycles.Estimate estimate) {
        Cycle(WorldStation station, int amount, long left, long duration, boolean measured, MachineReading reading) {
            this(station, amount, left, duration, measured, reading, null);
        }

        int quality() {
            if (left > 0) return measured ? 4 : 3;
            return ProductionWork.hasClock(reading) ? 2 : amount > 0 ? 1 : 0;
        }
    }

    // A light identifies the controller, never its output quantity. GT also sends 0/0 when
    // no cycle clock is available. A stale sample cannot renew the light or the last recipe.
    private static Cycle cycle(ActiveMachineRun run, WorldStation station, MachineReading.Sample sample,
                               long now, boolean lit) {
        var light = lit ? new Cycle(station, 0, -1, -1, false, null) : null;
        if (sample == null || run.hudSince() <= 0 || sample.current().observedMs() < run.hudSince()
                || !sample.current().recent(now)) return light;
        var current = sample.current();
        var w = current.work();
        if (current.interrupted() || sample.stalled()) return null;
        if (sample.conflict() || Boolean.FALSE.equals(w.active())) return null;
        if (!lit && !Boolean.TRUE.equals(w.active())) return null;
        long amount = 0;
        for (var output : current.expected())
            if (run.stage.recipe.primaryOutput.equals(output.key())) amount += output.amount();
        if (amount > Integer.MAX_VALUE || amount == 0 && !current.expected().isEmpty()) return null;
        if (!ProductionWork.hasClock(current))
            return new Cycle(station, (int) amount, -1, -1, false, current);

        var previous = sample.previous();
        // A reset starts a new clock. progressing() rejects pairs spanning two cycles.
        long elapsed = previous != null && previous.observedMs() >= run.hudSince()
                ? current.observedMs() - previous.observedMs() : 0;
        boolean measured = elapsed >= 50 && sample.progressing(now) && Boolean.TRUE.equals(previous.work().active())
                && current.expected().equals(previous.expected());
        // Packet timing only informs the ETA. Its expiry cannot invalidate a fresh GT reading.
        double msPerTick = measured ? (double) elapsed / (w.progress() - previous.work().progress()) : 50;
        double leftMs = (w.total() - w.progress()) * msPerTick - (now - current.observedMs());
        return new Cycle(station, (int) amount, leftMs > 0 ? (long) Math.ceil(leftMs / 50) : -1,
                Math.max(1, Math.round(w.total() * msPerTick / 50)), measured, current);
    }

    private record Processing(Cycle primary, long measuredOutput, long slowest, long round) {}

    // Keep display anchors even when the panel is hidden. Never subscribe, tick the job or update receipts.
    static void observePaused(ProductionJob job, ActiveMachineRun run, long now) {
        try {
            run.observeWorkshop(now);
            running(job, run, now, 0);
        } catch (RuntimeException | LinkageError ignored) {
            // Optional client telemetry must not interrupt manual transfers.
        }
    }

    private static Processing running(ProductionJob job, ActiveMachineRun run, long now, long tick) {
        if (run.checkingOldOutputs || run.isComplete() || !physical(run.assignedStation)
                || run.boundLine != null && !run.usesMachineIo()) return null;
        boolean paused = job.isUserPaused();
        boolean lit = !paused && run.litForHud(tick);
        if (!run.loadedOnce && run.uncollectedFedOutput() == 0) return null;
        Cycle best = null;
        long measuredOutput = 0, slowest = 0;
        var stations = run.parallel == null ? List.of(run.assignedStation) : run.parallel.members;
        for (var station : stations) {
            var sample = run.parallel == null && !run.usesMachineIo() ? run.lastSample()
                    : WorkshopObservations.get().sample(station);
            if (run.parallel == null && !run.usesMachineIo()) {
                var live = WorkshopObservations.get().sample(station);
                if (live != null && (sample == null || live.current().observedMs() >= sample.current().observedMs()))
                    sample = live;
            }
            var clock = WorkshopObservations.get().hudClock(station, sample);
            if (clock != null) sample = clock;
            Boolean signal = HudCycles.signal(station, !paused && sample == null && run.hudStopped());
            if (signal == null && lit && (stations.size() == 1 || station == run.litMember())) signal = true;
            var current = Boolean.FALSE.equals(signal) ? null
                    : cycle(run, station, sample, now, Boolean.TRUE.equals(signal));
            var estimate = job.hudCycles.update(run, station, sample,
                    current == null ? 0 : current.amount, current != null, signal, now);
            if (estimate != null && estimate.exhausted()) continue;
            if (estimate != null) current = new Cycle(station, estimate.amount(),
                    (estimate.period() - estimate.progress() + 49) / 50, estimate.period() / 50, false, null, estimate);
            if (current == null || paused && estimate == null && ProductionWork.hasClock(current.reading)
                    && now - current.reading.observedMs() >= (current.reading.work().total()
                    - current.reading.work().progress()) * 50L) continue;
            if (current.measured && current.left > 0) {
                measuredOutput += current.amount;
                slowest = Math.max(slowest, current.left);
            }
            if (best == null || current.quality() > best.quality()) best = current;
        }
        return best == null ? null : new Processing(best, measuredOutput, slowest,
                best.estimate == null ? job.hudCycles.observedRound(run, best.station) : best.estimate.round());
    }

    private static ProductionHud attention(String name, int received, int goal, boolean fluid, WorldStation station,
                                           String action) {
        return new ProductionHud(name, received, goal, fluid, -1, TaskReport.State.HELD,
                station == null ? "" : station.displayName, physical(station) ? station.getTelemetryPos() : null,
                action, 0, false, -1, false);
    }

    static String power(WorldStation station, MachineReading live) {
        if (station == null || station.type != StationType.GT_SINGLEBLOCK && station.type != StationType.GT_MULTIBLOCK
                || station.extraMachineIds.stream().anyMatch(id -> id.startsWith("gt:steam_"))) return "";
        String voltage = com.gtnhrts.production.recipe.StationDiagnostics.tierName(station.tier);
        if (station.type == StationType.GT_MULTIBLOCK) {
            voltage = zhEn("可跑 ", "Up to ") + voltage;
            for (var id : station.extraMachineIds) {
                if (id.startsWith("gt:supply=")) voltage = id.substring("gt:supply=".length());
            }
        }
        Long usage = live == null || live.power() == null ? null : live.power().usage();
        return usage != null && usage != 0 ? Math.abs(usage) + " EU/t · " + voltage : voltage;
    }

    static boolean physical(WorldStation s) {
        return s != null && s.type != StationType.STORAGE && s.type != StationType.PRODUCTION_LINE
                && s.getTelemetryPos() != null && !WorldStation.isZeroWalkVirtualStorage(s.getTelemetryPos());
    }

    static String pickup(ActiveMachineRun run, boolean ready) {
        var stage = run.stage;
        if (run.isComplete()) return zhEn("已收齐 ", "Received ")
                + TaskReport.amount(stage.recipe.primaryOutput, run.collectedOutput);
        int visible = 0;
        var observed = WorkshopObservations.get();
        var sample = observed.sample(run.assignedStation);
        var current = run.isMultiblock() ? WorkshopObservations.stock(run.bays(true, run.hudSince()))
                : sample != null && !sample.conflict() && sample.current().observedMs() >= run.hudSince()
                ? sample.current().outputs() : List.<MachineReading.Content>of();
        for (var item : current)
            if (stage.recipe.primaryOutput.equals(item.key())) visible = StageSupplies.add(visible, item.amount());
        if (visible > 0) return zhEn("输出可见 ", "In output ") + TaskReport.amount(stage.recipe.primaryOutput, visible)
                + zhEn(" · 已收 ", " · Got ") + run.collectedOutput + "/" + run.expectedHarvest();
        int pending = Math.min(run.expectedHarvest() - run.collectedOutput, run.uncollectedFedOutput());
        if (pending <= 0 && run.hasRemainingInputsToLoad()) {
            for (var need : run.getRemainingTopUpDeficits().entrySet())
                return zhEn("待投 ", "Load ") + TaskReport.amount(need.getKey(), need.getValue());
        }
        return (ready ? zhEn("待收取 ", "Collect ") : zhEn("核对产出 ", "Check output "))
                + TaskReport.amount(stage.recipe.primaryOutput, pending > 0 ? pending : run.expectedHarvest() - run.collectedOutput);
    }

    static ProductionHud capture(ProductionJob job, JobTiming timing, long tick, Visit visit, int prior,
                                 int goal, long now) {
        var plan = job.getPlan();
        var runs = new HashMap<Integer, ActiveMachineRun>();
        for (var run : job.recoveryRuns()) runs.put(run.stage.stageIndex, run);
        if (visit.step instanceof IExecutionStep.FluidCollector collector && collector.getRun() != null) {
            var run = collector.getRun();
            int i = run.stage.stageIndex;
            if (i >= 0 && i < plan.stages.size() && run.stage.recipe.primaryOutput.equals(plan.stages.get(i).recipe.primaryOutput))
                runs.putIfAbsent(i, run);
        }

        // One receipt per stage. The timing counter mirrors craft and machine receipts and survives
        // removal of a finished run. Never add its live copy a second time, or infer progress from stock.
        long confirmed = prior;
        for (var stage : plan.stages) {
            int i = stage.stageIndex;
            if (!stage.recipe.primaryOutput.matches(plan.target) || i <= plan.fluidCellBootstrapStageIndex) continue;
            var run = runs.get(i);
            if (run != null && (run.checkingOldOutputs || !run.stage.recipe.primaryOutput.matches(plan.target))) continue;
            int count = run == null ? timing.receipts(i) : Math.max(0, run.collectedOutput);
            // Atomic actions (e.g. a casting table) report receipt only by settling their stage.
            if (job.isStageCompleted(i) && count == 0 && !stage.recipe.isCraftingRecipe()
                    && !stage.recipe.isMachineRecipe() && !stage.recipe.isProductionLineRecipe())
                count = stage.expectedOutputCount;
            confirmed += Math.min(stage.expectedOutputCount, count);
        }
        if (plan.products.size() > 1 || plan.rootTree != null && plan.rootTree.isKitRoot()) goal = 0;
        int received = (int) Math.min(Integer.MAX_VALUE, confirmed);
        boolean fluid = liquid(plan.target);
        String name = plan.orderName();
        if (!visit.paused && visit.review == null && job.getState() != ProductionJob.State.RUNNING)
            return message(name, received, goal, fluid, TaskReport.State.PAUSED, "",
                    zhEn("正在核对收货", "Checking receipts"));

        var cycles = new HashMap<Integer, Processing>();
        int primary = -1;
        for (var entry : runs.entrySet()) {
            var run = entry.getValue();
            int index = entry.getKey();
            if (job.isStageCompleted(index)) continue;
            Processing current;
            try {
                current = running(job, run, now, tick);
            } catch (RuntimeException | LinkageError ignored) {
                continue; // One unavailable controller cannot hide other machines or receipts.
            }
            if (current == null) continue;
            cycles.put(index, current);
            // Prefer measured, then single-sample progress, then lights. Stable ties avoid flicker.
            var best = cycles.get(primary);
            if (best == null || current.primary.quality() > best.primary.quality()
                    || current.primary.quality() == best.primary.quality() && index < primary) primary = index;
        }

        var activityDetail = job.hudAction(visit);
        String detail = activityDetail.text();
        Move move = activityDetail.move();
        if (visit.review != null && primary < 0)
            return message(name, received, goal, fluid, TaskReport.State.HELD,
                    visit.station == null ? "" : visit.station.displayName,
                    detail.isBlank() ? zhEn("已暂停，请检查订单", "Paused. Check order") : detail);
        if (!visit.paused && visit.protection != null && visit.step == null && primary < 0)
            return attention(name, received, goal, fluid, visit.protection.assignedStation,
                    zhEn("产物危险，请备好防护", "Equip protection to collect"));

        if (!visit.paused && visit.waiting && primary < 0) return waiting(name, received, goal, fluid);

        if (!visit.paused && visit.supply != null && visit.step == null && runs.isEmpty())
            return new ProductionHud(name, received, goal, fluid, -1, TaskReport.State.WORKING,
                    visit.supply.displayName, physical(visit.supply) ? visit.supply.getTelemetryPos() : null,
                    zhEn("正在核对供料", "Checking supplies"), 0, false, -1, false);

        long eta = -1;
        try {
            eta = forecast(plan, timing, tick, runs, cycles);
        } catch (RuntimeException | LinkageError ignored) {
            // A bad estimate cannot hide a verified receipt or affect execution.
        }
        var station = visit.station;
        String action;
        int amount = 0;
        boolean batchFluid = false;
        long left = -1;
        boolean measured = false;
        ProductionWork work = null;
        MachineReading live = null;
        if (primary >= 0) {
            var cycle = cycles.get(primary).primary;
            var run = runs.get(primary);
            station = cycle.station;
            live = cycle.reading;
            // Estimated yields are useful for timing, but never report them as observed machine output.
            amount = cycle.estimate == null ? cycle.amount : 0;
            left = cycle.left;
            measured = cycle.measured;
            batchFluid = liquid(run.stage.recipe.primaryOutput);
            var activity = timing.observation(primary, tick);
            work = ProductionWork.capture(run, station, cycle.reading, measured, amount,
                    activity == null ? 0 : activity.working());
            if (cycle.estimate != null) work = work.project(run, cycle.estimate, now);
            action = zhEn("正在加工", "Processing");
        } else if (visit.step instanceof StorageFetchAction) {
            action = zhEn("正在取料", "Fetching materials");
        } else if (visit.step instanceof StorageDepositAction) {
            action = zhEn("正在存放物品", "Storing items");
        } else if (visit.step instanceof CraftStationAction) {
            action = zhEn("正在合成", "Crafting");
        } else if (visit.collect) {
            action = zhEn("正在收货", "Collecting output");
        } else if (visit.load || visit.step instanceof IExecutionStep.FluidCollector) {
            action = zhEn("正在投料", "Loading materials");
        } else {
            action = job.allStagesFinished() ? zhEn("正在收尾", "Finishing up")
                    : zhEn("正在备料", "Preparing materials");
            for (var entry : runs.entrySet()) {
                var run = entry.getValue();
                if (run.checkingOldOutputs || job.isStageCompleted(entry.getKey())
                        || !run.loadedOnce && run.fullyFedBatches() == 0) continue;
                station = run.assignedStation;
                action = pickup(run, visit.ready);
                if (move == null && detail.isBlank() && (run.isComplete() || !run.hasRemainingInputsToLoad()))
                    move = new Move(Phase.COLLECT, run.isComplete() ? zhEn("已收齐", "Received")
                            : visit.ready ? zhEn("待收取", "Collect") : zhEn("核对产出", "Check output"),
                            run.stage.recipe.primaryOutput, run.collectedOutput, run.expectedHarvest());
                break;
            }
        }
        if (!detail.isBlank()) action = detail;
        if (visit.paused && visit.review == null) action = zhEn("已暂停 · ", "Paused · ") + action;
        var state = visit.review != null ? TaskReport.State.HELD
                : visit.paused ? TaskReport.State.PAUSED : TaskReport.State.WORKING;
        return new ProductionHud(name, received, goal, fluid, eta, state,
                physical(station) ? station.displayName : "", physical(station) ? station.getTelemetryPos() : null,
                action, amount, batchFluid, left, measured, work, move, power(station, live));
    }

    private static long forecast(ProductionPlan plan, JobTiming timing, long tick, Map<Integer, ActiveMachineRun> runs,
                                 Map<Integer, Processing> cycles) {
        // Reuse the timeline's actual dependency and machine lanes. Charge only previously measured visits
        // at the same station. A future fetch route, retries, supply stalls and other orders are unknown.
        long[] left = new long[plan.stages.size()];
        var observed = new ProductionTimeline.Observation[left.length];
        for (var stage : plan.stages) {
            int i = stage.stageIndex;
            var observation = observed[i] = timing.observation(i, tick);
            if (observation != null && observation.completed()) continue;
            var run = runs.get(i);
            if (run != null && run.loadedOnce && !run.isComplete() && run.lastSample() != null
                    && run.lastSample().unreliable() && !cycles.containsKey(i)) return -1;
            WorldStation station = run != null ? run.assignedStation : stage.station;
            int parallel = run == null ? 1 : run.controllerCount();
            long duration = WorkshopTiming.duration(stage, station, parallel);
            long working = observation == null ? 0 : observation.working();
            int received = run == null ? timing.receipts(i) : run.collectedOutput;
            int target = Math.max(1, stage.expectedOutputCount);
            long outstanding = Math.max(0, target - received);
            if (run != null && (observation == null || observation.assigned() != station))
                observed[i] = new ProductionTimeline.Observation(false, observation == null ? 0 : observation.elapsed(),
                        working, received, station, parallel);
            long remaining = Math.min(duration - working, Math.round(duration * (outstanding / (double) target)));
            Processing active = cycles.get(i);
            if (active != null && active.primary.left > 0) {
                var cycle = active.primary;
                if (active.measuredOutput == outstanding && outstanding > 0 && stage.recipe.outputChance == 10000
                        && !stage.recipe.hasChancedInputs()) {
                    remaining = active.slowest;
                } else if (cycle.duration > 0 && stage.recipe.outputChance == 10000 && !stage.recipe.hasChancedInputs()) {
                    // The feed bounds extrapolation, never the order. Work, clock and pickups overlap.
                    long rounds = ProductionWork.rounds(run, cycle.amount);
                    long done = Math.max(working / cycle.duration, received / ((long) Math.max(1,
                            cycle.amount > 0 ? cycle.amount : run.primaryPerBatch()) * parallel));
                    done = Math.max(done, active.round);
                    remaining = Math.max(active.slowest, cycle.left) + Math.max(0, rounds - done - 1) * cycle.duration;
                } else remaining = Math.max(Math.max(active.slowest, cycle.left), remaining);
            }
            if (remaining <= 0 && outstanding > 0) return -1;
            long visits = 0;
            if (physical(station) && stage.runsIndependently()) {
                if (run == null || !run.loadedOnce || run.hasRemainingInputsToLoad())
                    visits += WorkshopTiming.measuredVisit(WorkshopTiming.Role.LOAD, station.pos);
                visits += WorkshopTiming.measuredVisit(WorkshopTiming.Role.COLLECT, station.pos);
            }
            if (remaining <= 0 && visits == 0 && outstanding == 0) return -1;
            left[i] = ProductionTimeline.add(Math.max(0, remaining), visits);
        }
        return new ProductionTimeline(plan, i -> observed[i], i -> left[i]).remainingTicks();
    }
}
