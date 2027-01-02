package com.gtnhrts.production.execution;

import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.ProductionJob.StationSelectionPolicy;
import com.gtnhrts.production.execution.actions.MachineProcessAction;
import com.gtnhrts.production.execution.actions.IExecutionStep.PreLoadFailure;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.EnderIoMachine;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.world.World;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class MachineDispatch {
    /** 记录每台单方块机器输出槽上次产出的流体名称，用于流体槽亲和度调度（避免交叉污染）。 */
    private final Map<BlockPos3, String> stationLastOutputFluid = new HashMap<>();
    private ProductionPlan plan;
    private final Map<WorldStation, Set<BlockPos3>> destinations = new java.util.IdentityHashMap<>();
    private final boolean[] completedStages;
    private final Map<Integer, ActiveMachineRun> runningStages;
    private final java.util.function.Supplier<JobReservations> reservations;
    private List<ActiveMachineRun> peers = List.of();

    void queueMachines(List<ActiveMachineRun> peers) {
        this.peers = peers;
    }

    Iterable<ActiveMachineRun> allRuns() {
        if (peers.isEmpty()) return runningStages.values();
        var all = new java.util.ArrayList<>(runningStages.values());
        all.addAll(peers);
        return all;
    }

    MachineDispatch(ProductionPlan plan, boolean[] completedStages, Map<Integer, ActiveMachineRun> runningStages) {
        this(plan, completedStages, runningStages, () -> new JobReservations(plan, completedStages, runningStages));
    }

    MachineDispatch(ProductionPlan plan, boolean[] completedStages, Map<Integer, ActiveMachineRun> runningStages,
                    java.util.function.Supplier<JobReservations> reservations) {
        this.plan = plan;
        this.completedStages = completedStages;
        this.runningStages = runningStages;
        this.reservations = reservations;
    }

    void recordOutputFluid(BlockPos3 position, String fluid) {
        stationLastOutputFluid.put(position, fluid);
    }

    void usePlan(ProductionPlan current) {
        plan = current;
    }

    private boolean portConflict(WorldStation station, Set<BlockPos3> occupied, World world, RecipeStep recipe) {
        if (occupied.isEmpty()) return false;
        if (occupied.contains(station.pos) || occupied.contains(station.getTelemetryPos())
                || usesOccupiedPort(station, occupied)) return true;
        Set<BlockPos3> linked = destinations.computeIfAbsent(station, key -> {
            Set<BlockPos3> outputs = new HashSet<>();
            MachinePorts.addDestinations(world, key, outputs);
            return outputs;
        });
        if (Collections.disjoint(linked, occupied)) return false;
        ProductionLine proxy = station.type == StationType.PRODUCTION_LINE ? null
                : ProductionLineStore.get().findSingleMachineProxy(station.pos);
        return destinationConflict(linked, occupied, proxy, recipe);
    }

    /** 选机和投料前都按真实端口复核。只有明确共用的实体输出箱可以按产物分开计数。 */
    private boolean destinationConflict(Set<BlockPos3> linked, Set<BlockPos3> occupied,
                                        ProductionLine proxy, RecipeStep recipe) {
        for (BlockPos3 box : linked) {
            if (!occupied.contains(box)) continue;
            BlockPos3 partner = StorageAccessConfig.get().chestPartner(box);
            if (!outputOnly(proxy, box, partner) || !sharedOutputSafe(box, partner, recipe)) return true;
        }
        return false;
    }

    private boolean sharedOutputSafe(BlockPos3 box, BlockPos3 partner, RecipeStep recipe) {
        boolean found = false;
        var exclusive = new HashSet<BlockPos3>();
        for (var run : allRuns()) {
            MachinePorts.reserveExclusive(run, exclusive);
            if (exclusive.contains(box) || exclusive.contains(partner)) return false;
            if (run.usesExternalOutput() && outputOnly(run.boundLine, box, partner)) {
                var active = run.stage.recipe;
                if (couldSupply(active, recipe.primaryOutput) || couldSupply(recipe, active.primaryOutput)) return false;
                found = true;
            } else if (run.reservedDestinations.contains(box) || run.reservedDestinations.contains(partner)
                    || run.boundLine != null && (run.boundLine.isInputPort(box) || run.boundLine.isInputPort(partner)
                    || run.boundLine.isOutputPort(box) || run.boundLine.isOutputPort(partner))) {
                return false;
            }
        }
        return found;
    }

    private static boolean outputOnly(ProductionLine proxy, BlockPos3 pos, BlockPos3 partner) {
        if (proxy == null || proxy.mode != ProductionLine.Mode.SINGLE_MACHINE_PROXY
                || WorldStation.isZeroWalkVirtualStorage(pos) || proxy.conflictsWithBinding(pos, partner, true)) return false;
        for (var port : proxy.outputPorts) {
            if (port.pos.equals(pos) || port.pos.equals(partner))
                return !port.tank && StorageAccessConfig.get().isLinePortPermitted(proxy, port.pos);
        }
        return false;
    }

    BlockPos3 downstreamStation(ProductionPlan.PlannedStage s) {
        if (s == null) return null;
        for (int i = s.stageIndex + 1; i < plan.stages.size(); i++) {
            if (completedStages[i]) continue;
            ProductionPlan.PlannedStage cand = plan.stages.get(i);
            if (cand.dependsOn.contains(s.stageIndex) && cand.station != null) {
                return cand.station.pos;
            }
        }
        return null;
    }

    /** 运行期校验候选工作站是否同时通过机器黑名单与闭世界白名单准入。 */
    static boolean isStationRuntimePermitted(WorldStation ws, BlockPos3 feet) {
        return StorageAccessConfig.get().isPublicStationPermitted(ws, feet);
    }

    private record Deferred(long until, String reason) {}
    private final Map<BlockPos3, Deferred> retryAfter = new HashMap<>();
    private record Attempt(int stage, BlockPos3 pos) {}
    private record Failure(PreLoadFailure kind, String reason) {}
    private final Map<Attempt, Failure> failures = new HashMap<>();
    private final Set<Attempt> rechecks = new HashSet<>();

    void resetRoutes() {
        failures.clear();
        rechecks.clear();
    }

    boolean routeFailed(ProductionPlan.PlannedStage stage, BlockPos3 pos) {
        var failure = failures.get(new Attempt(stage.stageIndex, pos));
        return failure != null && failure.kind == PreLoadFailure.NO_PATH;
    }

    boolean excluded(ProductionPlan.PlannedStage stage, BlockPos3 pos) {
        return failures.containsKey(new Attempt(stage.stageIndex, pos));
    }

    String stationProblem(ProductionPlan.PlannedStage stage) {
        for (var entry : failures.entrySet())
            if (entry.getKey().stage == stage.stageIndex && entry.getValue().kind != PreLoadFailure.NO_PATH)
                return entry.getValue().reason;
        return "";
    }

    boolean excludeUnreachable(ActiveMachineRun run, BlockPos3 feet, List<WorldStation> stations,
                               StorageAccessConfig access) {
        return excludeUnreachable(run, run.assignedStation, feet, stations, access);
    }

    boolean excludeUnreachable(ActiveMachineRun run, WorldStation failed, BlockPos3 feet,
                               List<WorldStation> stations, StorageAccessConfig access) {
        return retryBeforeLoad(run, failed, PreLoadFailure.NO_PATH, "", tick, feet, stations, access);
    }

    boolean retryBeforeLoad(ActiveMachineRun run, WorldStation failed, PreLoadFailure kind, String reason,
                            long now, BlockPos3 feet, List<WorldStation> stations, StorageAccessConfig access) {
        var stage = run.stage;
        var key = new Attempt(stage.stageIndex, failed.pos);
        // 在原窗口重读之后再给同一工序一次调度回访。并联只记录实际出问题的控制器。
        if (kind == PreLoadFailure.UNREAD && rechecks.add(key)) {
            defer(failed.pos, now, reason);
            return true;
        }
        failures.put(key, new Failure(kind, reason));
        // 备选机暂时忙碌也可以等待，但不允许靠失效的旧计划绕过工作区和插槽限制。
        for (WorldStation station : stations) {
            if (!excluded(stage,station.pos) && access.isPublicStationPermitted(station,feet)
                    && StationSelectionPolicy.canPeerStationExecuteStage(station,stage)) return true;
        }
        return false;
    }

    private long tick;
    boolean waitingForPeer;
    private ProductionPlan.PlannedStage blockedStage;
    private WorldStation blockedCandidate;
    private boolean blockedByPort;
    private BlockPos3 waitingForCycle;
    private int cycleDeadline;

    // 等到常规上限时只给当前这炉一次收尾时间。重复的运行灯、共用口和下一炉都不能续期。
    int waitLimit(int elapsed, int limit) {
        if (elapsed <= limit) waitingForCycle = null;
        if (blockedCandidate == null || blockedByPort || waitingForReading() != null) return limit;
        var observations = com.gtnhrts.world.WorkshopObservations.get();
        observations.watch(blockedCandidate);
        if (elapsed == limit) {
            var sample = observations.sample(blockedCandidate);
            long left = sample == null ? -1 : sample.remainingTicks(System.currentTimeMillis());
            if (left > 0) {
                waitingForCycle = blockedCandidate.pos;
                cycleDeadline = (int) Math.min(Integer.MAX_VALUE, limit + left + 20L);
            }
        }
        return blockedCandidate.pos.equals(waitingForCycle) ? cycleDeadline : limit;
    }

    String waitingForReading() {
        if (blockedCandidate == null || blockedStage == null) return null;
        var deferred = retryAfter.get(blockedCandidate.pos);
        return deferred != null && rechecks.contains(new Attempt(blockedStage.stageIndex, blockedCandidate.pos))
                ? deferred.reason : null;
    }

    TaskReport waitReport(String target, int stages, long remaining, boolean timedOut) {
        if (blockedStage == null || blockedCandidate == null) return null;
        var reading = waitingForReading();
        if (reading != null)
            return new TaskReport(timedOut ? TaskReport.State.HELD : TaskReport.State.WAITING, target,
                    TaskReport.stage(blockedStage, stages, blockedCandidate), reading,
                    timedOut ? RtsI18n.zhEn("请核对原机界面", "Check the original GUI")
                            : RtsI18n.zhEn("稍后回访原机", "Rechecking the original machine shortly"), "");
        var deferred = retryAfter.get(blockedCandidate.pos);
        String reason = deferred != null ? deferred.reason()
                : blockedByPort ? RtsI18n.zhEn("共用的输入或输出端口仍被占用", "A shared input or output port is occupied")
                : RtsI18n.zhEn("可用机器仍有运行信号", "Compatible machine still signals activity");
        reason = TaskReport.join(reason, blockedCandidate.displayName + " @" + blockedCandidate.pos);
        String hint = blockedByPort ? RtsI18n.zhEn("等待共用输出箱的同类产物收完，或核对共墙控制器和总线绑定",
                "Wait for matching output to be collected or check shared controller buses")
                : RtsI18n.zhEn("检查这台机器是否在加工其他订单，确认输入和输出没有堵塞",
                "Check other jobs on this machine and whether its inputs or outputs are blocked");
        String clock = timedOut ? RtsI18n.zhEn("等待空闲机器超时", "Machine wait timed out")
                : RtsI18n.zhEn("还有 " + remaining + " 秒超时", "Timeout in " + remaining + "s");
        return new TaskReport(timedOut ? TaskReport.State.HELD : TaskReport.State.WAITING, target,
                TaskReport.stage(blockedStage, stages, blockedCandidate), reason, hint, clock);
    }

    long nextRetry(long wake) {
        for (var wait : retryAfter.values()) wake = Math.min(wake, wait.until());
        return wake;
    }

    void beginDispatch(long now) {
        tick = now;
        destinations.clear();
        waitingForPeer = false;
        blockedStage = null;
        blockedCandidate = null;
        retryAfter.values().removeIf(wait -> wait.until() <= now);
    }

    void defer(BlockPos3 pos, long failureTick, String reason) {
        // 多联机器逐个开窗核对可能已超过 60 tick。退避从发现占用开始。
        retryAfter.put(pos, new Deferred(failureTick + 60, reason));
    }

    void deferOccupied(WorldStation station, long failureTick, String reason) {
        if (station.type == StationType.GT_SINGLEBLOCK || station.type == StationType.VANILLA_FURNACE
                || station.type == StationType.ENDER_IO) {
            // 给走到备用机、等待开窗和取料留出时间，避免最近的一台反复抢回工序。
            retryAfter.put(station.pos, new Deferred(failureTick + 200, reason));
        } else {
            defer(station.pos, failureTick, reason);
        }
    }

    long retryDelay(BlockPos3 pos) {
        var deferred = retryAfter.get(pos);
        return deferred == null ? 0L : Math.max(0L, deferred.until() - tick);
    }

    /** 只在写故障报告时展开，标明是哪台控制器占用了共用端口。 */
    String waitDetails() {
        if (blockedStage == null || blockedCandidate == null) return "";
        var text = new StringBuilder("等待工序 #").append(blockedStage.stageIndex + 1)
                .append(" recipe=").append(blockedStage.recipe.recipeId)
                .append(" 候选机器=").append(blockedCandidate.displayName).append('@').append(blockedCandidate.pos);
        var ports = new HashSet<BlockPos3>();
        if (blockedCandidate.type == StationType.GT_MULTIBLOCK) reservePorts(blockedCandidate, ports);
        World world = Minecraft.getMinecraft().theWorld;
        for (var station : StationRegistry.get().getStations()) {
            if (!station.pos.equals(blockedCandidate.pos) && !usesOccupiedPort(station, ports)) continue;
            BlockPos3 p = station.getTelemetryPos();
            text.append("\n  控制器=").append(station.pos).append(" 任务占用=").append(isOccupied(station.pos))
                    .append(" 退避剩余tick=").append(retryDelay(station.pos));
            if (world != null && world.blockExists(p.x, p.y, p.z)) {
                var tile = world.getTileEntity(p.x, p.y, p.z);
                if (tile instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity gt) {
                    text.append(" active=").append(gt.isActive()).append(" GUI进度=").append(gt.getProgress())
                            .append('/').append(gt.getMaxProgress()).append(" 判为运行=").append(GtMachineInspector.isMachineActive(tile));
                }
            }
            if (station.type == StationType.GT_MULTIBLOCK) {
                text.append(" 输入总线=").append(station.inputBuses).append(" 输出总线=").append(station.outputBuses)
                        .append(" 输入仓=").append(station.inputHatches).append(" 输出仓=").append(station.outputHatches);
            }
        }
        return text.toString();
    }

    boolean spare(ActiveMachineRun run) {
        var mc = Minecraft.getMinecraft();
        var feet = com.gtnhrts.navigation.control.InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        var access = StorageAccessConfig.get();
        var stations = StationRegistry.get().getStations();
        var ports = occupiedMultiblockPorts(stations, mc.theWorld);
        for (var peer : stations) {
            if (peer.pos.equals(run.assignedStation.pos) || portConflict(peer, ports, mc.theWorld, run.stage.recipe)
                    || isOccupied(peer.pos) || retryAfter.containsKey(peer.pos) || excluded(run.stage, peer.pos)
                    || !access.isPublicStationPermitted(peer, feet)
                    || !StationSelectionPolicy.canPeerStationExecuteStage(peer, run.stage)) continue;
            var pos = peer.getTelemetryPos();
            if (mc.theWorld.getTileEntity(pos.x, pos.y, pos.z) != null && !running(peer, mc.theWorld)) return true;
        }
        return false;
    }

    private boolean mayTakeOver(WorldStation station) {
        return !retryAfter.containsKey(station.pos)
                && (station.type == StationType.GT_SINGLEBLOCK || station.type == StationType.VANILLA_FURNACE
                    || station.type == StationType.ENDER_IO)
                && ProductionLineStore.get().findSingleMachineProxy(station.pos) == null;
    }

    private boolean externallyBusy(WorldStation station, World world) {
        if (retryAfter.containsKey(station.pos)) return true;
        return RtsConfig.avoidBusyMachines && running(station, world);
    }

    private static boolean running(WorldStation station, World world) {
        if (world == null || (station.type != StationType.GT_SINGLEBLOCK
                && station.type != StationType.GT_MULTIBLOCK && station.type != StationType.VANILLA_FURNACE
                && station.type != StationType.ENDER_IO)) return false;
        BlockPos3 p = station.getTelemetryPos();
        if (!world.blockExists(p.x, p.y, p.z)) return false;
        var tile = world.getTileEntity(p.x, p.y, p.z);
        if (station.type == StationType.ENDER_IO) return EnderIoMachine.active(tile);
        return tile instanceof net.minecraft.tileentity.TileEntityFurnace furnace
                ? furnace.furnaceCookTime > 0 && furnace.getStackInSlot(0) != null
                : GtMachineInspector.isMachineActive(tile);
    }

    /**
     * 相对于玩家实时脚下坐标 {@code feet}，在 {@link StationRegistry} 中动态查找任何空闲的兼容站点，
     * 优先复用已打开的工作台，其余站点按配方兼容性、占用情况
     * 和机器速度排序。
     */
    WorldStation findFree(ProductionPlan.PlannedStage s, BlockPos3 feet, BlockPos3 openCraftingStationPos) {
        if (s == null) return null;
        if (!s.recipe.isMachineRecipe()) {
            BlockPos3 activeOpenCraft = (openCraftingStationPos != null
                    && HeadlessContainerHelper.getOpenServerContainer(Minecraft.getMinecraft()) != null)
                    ? openCraftingStationPos
                    : null;
            Set<BlockPos3> occupied = reservedRunPorts();
            WorldStation selected = StationSelectionPolicy.selectNearestNonMachineStation(
                    StationRegistry.get().getStations(), s, feet, activeOpenCraft, occupied);
            if (selected != null && s.recipe.isProductionLineRecipe()
                    && portConflict(selected, occupied, Minecraft.getMinecraft().theWorld, s.recipe)) return null;
            // 旧计划可能仍引用刚被保护的工作台。
            return selected != null && isStationRuntimePermitted(selected, feet) ? selected : null;
        }
        World liveWorld = Minecraft.getMinecraft() != null ? Minecraft.getMinecraft().theWorld : null;
        return findMachine(s, feet, liveWorld, StationRegistry.get().getStations(), StorageAccessConfig.get());
    }

    /** 管道也可能把副产物送进共用箱，任一方向可能计入对方收货时都要错开。 */
    private static boolean couldSupply(RecipeStep recipe, ItemKey target) {
        if (recipe.primaryOutput.matches(target)) return true;
        for (var extra : recipe.extraOutputs) {
            if (extra.item.matches(target)) return true;
        }
        // 同一份装液物品可能同时按物品和按流体计数。
        return target.isFluid() || recipe.producesFluid();
    }

    WorldStation findMachine(ProductionPlan.PlannedStage s, BlockPos3 feet, World liveWorld,
                             List<WorldStation> allStations, StorageAccessConfig access) {
        if (s.station == null) return null;
        String wantTankFluid = MachineProcessAction.getActualOutputTankFluid(s.recipe);
        String wantInFluid = firstStageConsumedFluidName(s);
        int maxCompatibleRank = 0;
        WorldStation busyCandidate = null;
        int topRankTotalCount = 0;
        // A single-block plan can actually be dispatched to a compatible multiblock and vice versa.
        Set<BlockPos3> busyPorts = occupiedMultiblockPorts(allStations, liveWorld);
        Set<BlockPos3> waitingPorts = new HashSet<>();
        // 第一轮只用空闲机确定淘汰线。忙机即使更快也不能淘汰可用的低级机。
        Set<BlockPos3> fallback = new HashSet<>();
        for (WorldStation stAll : allStations) {
            if (excluded(s, stAll.pos) || !access.isPublicStationPermitted(stAll, feet)) continue;
            if (!StationSelectionPolicy.canPeerStationExecuteStage(stAll, s)) continue;
            if (isOccupied(stAll.pos)) {
                // 其他订单仍在用这台机器时保留等待语义，不把它报成工作站消失。
                if (busyCandidate == null || stAll.pos.equals(s.station.pos)) busyCandidate = stAll;
                ProductionRecorder.observe(r -> r.choice(s.stageIndex, "OCCUPIED", ProductionSnapshot.pos(stAll.pos)));
                continue;
            }
            if (portConflict(stAll, busyPorts, liveWorld, s.recipe)) waitingPorts.add(stAll.pos);
            if (waitingPorts.contains(stAll.pos) || externallyBusy(stAll, liveWorld)) {
                if (!waitingPorts.contains(stAll.pos) && mayTakeOver(stAll)) fallback.add(stAll.pos);
                ProductionRecorder.observe(r -> r.choice(s.stageIndex,
                        waitingPorts.contains(stAll.pos) ? "PORT_CONFLICT" : "EXTERNAL_BUSY", ProductionSnapshot.pos(stAll.pos)));
                if (busyCandidate == null || stAll.pos.equals(s.station.pos)) busyCandidate = stAll;
                continue;
            }
            int r = stAll.getMachineSpeedRank();
            if (r > maxCompatibleRank) {
                maxCompatibleRank = r;
                topRankTotalCount = 1;
            } else if (r == maxCompatibleRank) {
                topRankTotalCount++;
            }
        }
        boolean retireLowerTiers = (topRankTotalCount >= ProductionPlanner.ENOUGH_TOP_TIER_PEERS)
                || (maxCompatibleRank >= 100);
        int minAllowedRank = retireLowerTiers ? maxCompatibleRank : Math.min(maxCompatibleRank, 10);
        BlockPos3 downstreamPos = downstreamStation(s);

        WorldStation best = null;
        double bestScore = Double.MAX_VALUE;
        for (WorldStation cand : allStations) {
            if (excluded(s, cand.pos) || isOccupied(cand.pos) || !access.isPublicStationPermitted(cand, feet)) continue;
            // 运行期动态挑选空闲并行机器时，严格执行包含 primaryOutputSlotIndex < getItemOutputSlots() 在内的全量物理容量校验，
            // 严禁在 HV 通用研磨机忙碌时将黄石榴石/荧石等副产物研磨阶段转派给单输出槽 LV/MV 研磨机或蒸汽研磨机多方块。
            if (!StationSelectionPolicy.canPeerStationExecuteStage(cand, s)) {
                continue;
            }
            // 一旦基地内已有通电/蒸汽动力机器则淘汰原版熔炉；一旦同型最高等级机器达到 >=4 台则淘汰低等级旧机器。
            if (waitingPorts.contains(cand.pos)) continue;
            if (fallback.contains(cand.pos)) {
                if (topRankTotalCount > 0) continue;
            } else if (cand.getMachineSpeedRank() < minAllowedRank || externallyBusy(cand, liveWorld)) continue;
            boolean sameType = cand.type == s.station.type;
            boolean circuitMatch = s.recipe.requiredCircuit >= 0 && cand.configuredCircuit == s.recipe.requiredCircuit;
            double tankAffinity = 0.0;
            if (cand.type == StationType.GT_SINGLEBLOCK && wantTankFluid != null) {
                String prevFluid = stationLastOutputFluid.get(cand.pos);
                if (prevFluid == null || prevFluid.equalsIgnoreCase(wantTankFluid)) {
                    tankAffinity = -200.0;
                } else {
                    // 强烈规避向装有不同残留流体的机器派发任务（如氢气 vs 氯气），防止流体交叉污染。
                    tankAffinity = 800.0;
                }
            }
            if (cand.type == StationType.GT_SINGLEBLOCK && liveWorld != null) {
                String curInFluid = GtMachineInspector.getSingleblockInputFluidName(liveWorld, cand.pos);
                if (curInFluid != null && !curInFluid.isEmpty()) {
                    if (wantInFluid != null && curInFluid.equalsIgnoreCase(wantInFluid)) {
                        // 优先命中输入槽已由管道注入或留存同名工艺流体的空闲机器
                        tankAffinity -= 220.0;
                    } else if (wantInFluid != null) {
                        // 强烈规避抢占已接有其他常备工艺流体的单方块机器，保护管道供水工位
                        tankAffinity += 800.0;
                    }
                }
            }
            double dist = feet != null ? Math.sqrt(cand.pos.distSq(feet)) : 0.0;
            double downstreamTieBreak = downstreamPos != null ? 0.12 * Math.sqrt(cand.pos.distSq(downstreamPos)) : 0.0;
            // 只要高等级/高速机器空闲就强烈优先选用，同时在设备升级过渡期允许空闲的低等级动力机器协同分担。
            double score = -cand.getMachineSpeedRank() * 25.0
                    + (sameType ? 0.0 : 50.0)
                    + (circuitMatch ? -20.0 : 0.0)
                    + (cand.type == StationType.GT_MULTIBLOCK && cand.pos.equals(s.station.pos) ? -32.0 : 0.0)
                    + tankAffinity
                    - cand.tier * 5.0
                    + dist
                    + downstreamTieBreak;
            ProductionRecorder.observe(r -> r.station(s.stageIndex, cand, score));
            if (score < bestScore) {
                bestScore = score;
                best = cand;
            }
        }
        if (best == null && busyCandidate != null) {
            waitingForPeer = true;
            blockedStage = s;
            blockedCandidate = busyCandidate;
            // Occupied ports also include the candidate's own ports while it is running or cooling down.
            blockedByPort = waitingPorts.contains(busyCandidate.pos) && !externallyBusy(busyCandidate, liveWorld);
        }
        return best;
    }

    /** 相互共用物料口的机器合并派发。共用外壳、线圈、能源仓的机器仍可独立调度。 */
    void assignParallelGroup(ActiveMachineRun run, BlockPos3 feet) {
        run.parallel = planGroup(run.stage, run.assignedStation, feet);
        if (run.parallel != null) {
            com.gtnhrts.GtnhRtsMod.LOG.info("[Multiblock] {} batches across {} controllers, input buses={}, hatches={}",
                    run.stage.batches, run.parallel.members.stream().map(s -> s.pos).collect(java.util.stream.Collectors.toList()),
                    run.parallel.buses, run.parallel.hatches);
        }
    }

    MultiblockBatch planGroup(ProductionPlan.PlannedStage stage, WorldStation assigned, BlockPos3 feet) {
        if (assigned == null || assigned.type != StationType.GT_MULTIBLOCK
                || stage.recipe.isTreeFarm() || !stage.recipe.supplied().isEmpty() || stage.batches < 1
                || ProductionLineStore.get().findSingleMachineProxy(assigned.pos) != null) return null;
        boolean canSplit = MultiblockBatch.canSplitInputs(stage);
        // 产液高炉的共用进料可能被任一控制器先取走。只合并同一整套进料，不能沿共用出口扩到另一侧。
        if (stage.recipe.primaryOutput.isFluid()) {
            if (!stage.recipe.primaryFluidInTank() || !"gt.recipe.blastfurnace".equals(stage.recipe.machineId)
                    || !assigned.isBlastFurnace() || !canSplit || !ActiveMachineRun.hasSolidBatchLimit(stage)
                    || stage.recipe.outputChance < 10000 || stage.recipe.inventoryOnlyContainer() != null) return null;
            canSplit = false;
        }
        World world = Minecraft.getMinecraft().theWorld;
        var stations = StationRegistry.get().getStationsOfType(StationType.GT_MULTIBLOCK);
        var busy = occupiedMultiblockPorts(stations, world);
        var group = new java.util.ArrayList<WorldStation>();
        group.add(assigned);
        for (int next = 0; next < group.size(); next++) {
            WorldStation member = group.get(next);
            for (WorldStation other : stations) {
                if (!member.sharesMaterialPortWith(other) || group.stream().anyMatch(s -> s.pos.equals(other.pos))) continue;
                if (!canSplit && !MultiblockBatch.sameFeeds(assigned, other)) continue;
                if (ProductionLineStore.get().findSingleMachineProxy(other.pos) != null
                        || excluded(stage, other.pos) || !isStationRuntimePermitted(other, feet)
                        || !StationSelectionPolicy.canPeerStationExecuteStage(other, stage)
                        || externallyBusy(other, world) || isOccupied(other.pos) || portConflict(other, busy, world, stage.recipe)
                        || !GtMachineInspector.bindingLive(world, other.pos)) continue;
                group.add(other);
            }
        }
        // Do not request fractional pours. Reduce the number of independently fed
        // machines before fetching, retaining all peers that share the same feeds.
        while (group.size() > 1) {
            MultiblockBatch batch = new MultiblockBatch(stage, group);
            if (!batch.needsSingleFeed(stage)) {
                if (!batch.independentBlastFeeds || batch.allocateBlastFeeds(stage, Minecraft.getMinecraft(), reservations.get()))
                    return batch;
                group.removeIf(s -> !MultiblockBatch.sameFeeds(assigned, s));
                continue;
            }
            int index = group.size() - 1;
            while (index > 0 && MultiblockBatch.sameFeeds(assigned, group.get(index))) index--;
            if (index <= 0) break;
            group.remove(index);
        }
        return null;
    }

    private Set<BlockPos3> occupiedMultiblockPorts(List<WorldStation> stations, World world) {
        Set<BlockPos3> ports = reservedRunPorts();
        ports.addAll(MachinePorts.conflictingRoles(stations));
        for (WorldStation other : stations) {
            if (other.type == StationType.GT_MULTIBLOCK && externallyBusy(other, world)) reservePorts(other, ports);
        }
        return ports;
    }

    void bindPorts(ActiveMachineRun run, World world, List<WorldStation> stations) {
        MachinePorts.bind(run, world, stations);
        run.otherRunPorts.addAll(reservedRunPorts());
        if (destinationConflict(run.reservedDestinations, run.otherRunPorts, run.boundLine, run.stage.recipe))
            throw new ClickReceipts.Hold("工作站的收发箱仍由其他工序占用，请核对端口");
    }

    Set<BlockPos3> reservedRunPorts() {
        Set<BlockPos3> ports = new HashSet<>();
        for (ActiveMachineRun run : allRuns()) MachinePorts.reserve(run, ports);
        return ports;
    }

    static void reservePorts(WorldStation station, Set<BlockPos3> ports) {
        ports.addAll(station.inputBuses);
        ports.addAll(station.outputBuses);
        ports.addAll(station.inputHatches);
        ports.addAll(station.outputHatches);
    }

    static boolean usesOccupiedPort(WorldStation station, Set<BlockPos3> ports) {
        return !ports.isEmpty() && (!Collections.disjoint(ports, station.inputBuses)
                || !Collections.disjoint(ports, station.outputBuses)
                || !Collections.disjoint(ports, station.inputHatches)
                || !Collections.disjoint(ports, station.outputHatches));
    }

    boolean isOccupied(BlockPos3 pos) {
        if (pos == null) return false;
        for (ActiveMachineRun r : allRuns()) {
            if (r.parallel != null && r.parallel.members.stream().anyMatch(m -> m.pos.equals(pos))) return true;
            if (r.assignedStation != null && pos.equals(r.assignedStation.pos)) {
                return true;
            }
        }
        return false;
    }

    private static String firstStageConsumedFluidName(ProductionPlan.PlannedStage s) {
        if (s == null) return null;
        for (Map.Entry<ItemKey, Integer> e : s.consumedInputs.entrySet()) {
            if (e.getKey() != null && e.getKey().isFluid() && e.getValue() != null && e.getValue() > 0) {
                return e.getKey().getFluidName();
            }
        }
        return null;
    }
}
