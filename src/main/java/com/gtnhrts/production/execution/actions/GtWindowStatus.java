package com.gtnhrts.production.execution.actions;

import com.gtnhrts.building.projection.BlueprintMachineConfig.InitialSync;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.StationDiagnostics;
import com.gtnhrts.world.ControllerStatus;
import com.gtnhrts.world.MachineReading;
import com.gtnhrts.world.WorkshopObservations;
import com.gtnhrts.world.WorldStation;
import gregtech.api.recipe.check.CheckRecipeResult;
import gregtech.api.structure.error.StructureError;
import gregtech.api.util.shutdown.ShutDownReason;
import net.minecraft.inventory.Container;
import net.minecraft.nbt.NBTTagCompound;

import java.util.List;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** GUI 初值不是回执。只在已验证归属的窗口读取，独立同步的字段不必全部到齐。 */
record GtWindowStatus(Boolean formed, Integer errors, Boolean enabled, boolean active,
                      String structure, String shutdown, String result, String detail) {
    private static final String[] TOOLS = {"wrench", "screwdriver", "softMallet", "hardHammer", "solderingTool", "crowbar"};

    static MachineReading live(WorldStation station) {
        var observations = WorkshopObservations.get();
        observations.watch(station);
        var sample = observations.sample(station);
        return sample == null || sample.conflict() ? null : sample.current();
    }

    static GtWindowStatus read(InitialSync sync, Container window, WorldStation station, MachineReading live) {
        Integer errors = sync.received(window, "errorID") instanceof Integer i ? i : null;
        Boolean formed = flag(sync, window, "machine");
        Boolean enabled = flag(sync, window, "powerSwitch");
        Boolean active = flag(sync, window, "machineActive");
        String structure = "";
        if (sync.received(window, "structureErrors") instanceof List<?> list && !list.isEmpty()
                && list.get(0) instanceof StructureError error) {
            try { structure = java.util.Objects.toString(error.getDisplayString(), ""); }
            catch (RuntimeException | LinkageError ignored) { structure = String.valueOf(error.getId()); }
        }
        if (errors != null) {
            boolean fromCode = (errors & ControllerStatus.STRUCTURE_ERROR) == 0;
            if (formed == null || !fromCode) formed = fromCode;
        } else {
            int missing = missingTools(sync, window);
            if (missing != 0) errors = missing;
        }
        if (live != null) {
            if (enabled == null) enabled = live.work().allowed();
            if (active == null) active = live.work().active();
            if (formed == null && live.structure() != null && live.structure().incomplete() != null)
                formed = !live.structure().incomplete();
            // WAILA hasProblems 只能说明维护未满，不能据此补齐错误位或消耗胶带。
        }
        if (!structure.isBlank() && formed == null) formed = false;
        if (formed == null && Boolean.TRUE.equals(active)) formed = true;
        String shutdown = "";
        if (Boolean.TRUE.equals(flag(sync, window, "wasShutdown"))
                && sync.received(window, "shutdownReason") instanceof ShutDownReason reason) {
            try { shutdown = java.util.Objects.toString(reason.getDisplayString(), ""); }
            catch (RuntimeException | LinkageError ignored) { shutdown = String.valueOf(reason.getKey()); }
        }
        String result = null;
        if (sync.received(window, "checkRecipeResult") instanceof CheckRecipeResult check)
            result = recipeReport(check, station);
        return new GtWindowStatus(formed, errors, enabled, Boolean.TRUE.equals(active), structure,
                shutdown, result, sync.diagnostic(window) + " errorID=" + sync.received(window, "errorID")
                + " machine=" + formed + " switch=" + enabled + " active=" + active
                + " progress=" + sync.received(window, "progressTime") + "/" + sync.received(window, "maxProgressTime")
                + " shutdown=" + shutdown + " recipe=" + result);
    }

    private static Boolean flag(InitialSync sync, Container window, String name) {
        return sync != null && sync.received(window, name) instanceof Boolean b ? b : null;
    }

    private static int missingTools(InitialSync sync, Container window) {
        int missing = 0;
        for (int i = 0; i < TOOLS.length; i++)
            if (Boolean.FALSE.equals(flag(sync, window, TOOLS[i]))) missing |= 1 << i;
        return missing;
    }

    boolean repairConfirmed(InitialSync sync, Container window) {
        if (!Boolean.TRUE.equals(formed) || !maintenance()) return false;
        if (sync.received(window, "errorID") instanceof Integer id)
            return (id & ControllerStatus.STRUCTURE_ERROR) == 0 && (id & ControllerStatus.MAINTENANCE_ERRORS) != 0;
        return Boolean.TRUE.equals(flag(sync, window, "machine")) && missingTools(sync, window) != 0;
    }

    boolean maintenance() { return errors != null && (errors & ControllerStatus.MAINTENANCE_ERRORS) != 0; }

    boolean allBroken() {
        return errors != null && (errors & ControllerStatus.MAINTENANCE_ERRORS) == ControllerStatus.MAINTENANCE_ERRORS;
    }

    String problem() {
        if (Boolean.FALSE.equals(formed))
            return zhEn("GT 报告结构未成型，请检查控制器结构页 ", "GT reports incomplete structure. Check controller structure ") + structure;
        String repair = allBroken() ? zhEn("GT 六项维护全部失效，请检查维护仓",
                "All six maintenance checks failed. Check the maintenance hatch") : "";
        if (Boolean.FALSE.equals(enabled))
            return zhEn("工作开关已关闭，请核对后开启", "Switch off. Check and enable the machine")
                    + (shutdown.isBlank() ? "" : zhEn("，上次停机原因 ", ". Last shutdown: ") + shutdown)
                    + (repair.isEmpty() ? "" : " · " + repair);
        return repair;
    }

    // 只有现场扫描的电力高炉按 MTEMultiBlockBase 的剩余维护项放行。其他机型保留原检查。
    String problem(WorldStation station) {
        String problem = problem();
        if (!problem.isEmpty() || !maintenance() || station.blast != null) return problem;
        return zhEn("GT 报告维护故障，请检查维护仓", "GT reports maintenance faults. Check the maintenance hatch");
    }

    boolean changedResult(String previous) {
        return result != null && !result.isBlank() && previous != null && !result.equals(previous);
    }

    String switchConflict(MultiblockWindow window) {
        if (enabled != null || active || !problem().isEmpty()
                || !(window.tile() instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity gt)
                || gt.isAllowedToWork()) return "";
        return zhEn("方块显示禁止工作，窗口未收到开关读数，请核对原机工作开关",
                "Block reports work disabled, no GUI switch reading. Check the original switch");
    }

    String afterLoad(String previous) {
        if (changedResult(previous))
            return zhEn("投料后 GT 检查结果有变化，请核对配方和输入 · ",
                    "GT check changed after loading. Check recipe and inputs · ") + result;
        return zhEn("已检查输出，未见新产物，请核对原机输入、配方和输出路径",
                "Output checked, no new product. Check original inputs, recipe and output route")
                + (result == null || result.isBlank() ? "" : zhEn("，GT 显示（未确认属于本批）", ". GT display (batch unknown) ") + result);
    }

    boolean waiting(int ticks) {
        if (ticks < 8) return true;
        if (formed == null) return ticks < 60;
        return ticks < 20 && (maintenance() || !problem().isEmpty() || enabled == null);
    }

    // 保留 GT 报告的物理量。多安培的总功率、能源仓电压之和都不是单包电压。
    static String recipeReport(CheckRecipeResult check, WorldStation station) {
        if (check.wasSuccessful()) return "";
        String id = check.getID();
        try {
            if ("insufficient_voltage".equals(id) || "insufficient_power".equals(id)) {
                long required = check.writeToNBT(new NBTTagCompound()).getLong("required");
                if (required > 0) {
                    String need = "insufficient_voltage".equals(id)
                            ? zhEn("配方电压不足，需 ", "Insufficient recipe voltage, requires ")
                            + required + " V (" + StationDiagnostics.tier(RecipeStep.euToTier(required)) + ")"
                            : zhEn("配方功率不足，需 ", "Insufficient recipe power, requires ") + required + " EU/t";
                    return need + zhEn("，识别到的加工等级 ", ". Detected processing tier ")
                            + StationDiagnostics.tier(station.tier);
                }
            }
            return check.getDisplayString();
        } catch (RuntimeException | LinkageError ignored) {
            return id;
        }
    }

    static boolean stuttering(InitialSync sync, Container window, WorldStation station) {
        Boolean signal = flag(sync, window, "powerfail");
        if (signal != null) return signal;
        var reading = live(station);
        return reading != null && Boolean.TRUE.equals(reading.work().stuttering());
    }

    static String interruption(MachineReading.Work work) {
        if (work == null) return "";
        if (Boolean.TRUE.equals(work.ventBlocked()))
            return zhEn("蒸汽排气口被挡，请清空排气面", "Steam vent blocked. Clear the exhaust side");
        if (Boolean.TRUE.equals(work.outputBlocked()))
            return zhEn("输出仍堵塞，请检查导出方向和相邻容器", "Output still blocked. Check export side and destination");
        return "";
    }

    static String single(InitialSync sync, Container window, ActiveMachineRun run, boolean previous, boolean stopped) {
        var station = run.assignedStation;
        var sample = live(station);
        var work = sample == null ? null : sample.work();
        Boolean enabled = flag(sync, window, "powerSwitch");
        if (enabled == null && work != null) enabled = work.allowed();
        String prefix = station.displayName + " @" + station.pos + (previous
                ? zhEn(" · 原有加工尚未结束 · ", " · Previous batch pending · ")
                : " · " + run.collectedOutput + "/" + run.expectedHarvest() + " · ");
        com.gtnhrts.FailureLog.event(prefix + (sync == null ? "no GUI sample" : sync.diagnostic(window))
                + " switch=" + enabled + " work=" + work + " power=" + (sample == null ? null : sample.power())
                + " telemetry=" + WorkshopObservations.get().response(station.getTelemetryPos()));
        var interrupted = interruption(work);
        if (!interrupted.isEmpty()) return prefix + interrupted;
        if (!stopped && Boolean.FALSE.equals(enabled))
            return prefix + zhEn("工作开关已关闭，请检查开关和控制覆盖板", "Switch off. Check switch and control covers");
        Boolean stutter = flag(sync, window, "powerfail");
        if (Boolean.TRUE.equals(stutter) || stutter == null && work != null && Boolean.TRUE.equals(work.stuttering()))
            return prefix + (station.isBronzeSteam() || station.isHighPressureSteam()
                    ? zhEn("蒸汽机加工断续，请检查供汽量和管道", "Steam machine stuttering. Check steam supply and pipes")
                    : zhEn("GT 报告加工断续，请检查供能", "GT reports stuttering. Check energy supply"));
        if (Boolean.TRUE.equals(flag(sync, window, "hasError")))
            return prefix + zhEn("GT 报告故障，请查看机器界面", "GT reports an error. Check machine GUI");
        if (!station.isBronzeSteam() && !station.isHighPressureSteam() && sample != null
                && sample.power() != null && Long.valueOf(0).equals(sample.power().stored())
                && sample.power().capacity() != null && sample.power().capacity() > 0)
            return prefix + zhEn("机器储能为 0 EU，请检查供电和线缆", "Machine has 0 EU stored. Check power and cables");
        if (!previous && run.loadedOnce && (run.everSawActivity || run.sawActive || run.collectedOutput > 0)
                && !run.isComplete() && !run.hasRemainingInputsToLoad() && !run.progressing()) {
            var product = run.stage.recipe.primaryOutput;
            int amount = run.expectedHarvest() - run.collectedOutput;
            String unit = product.isFluid() ? " L" : "";
            return prefix + zhEn("机器曾运转，尚未收到 " + product.displayName + " ×" + amount + unit
                    + "，请核对自动输出去向或把产物放入背包后继续",
                    "Machine ran. Still missing " + product.displayName + " ×" + amount + unit
                    + ". Check auto-output or collect into your inventory and resume.");
        }
        int circuit = run.stage.recipe.requiredCircuit;
        if (sample == null && Boolean.TRUE.equals(enabled))
            return prefix + zhEn("工作开关已开，未收到有效的加工和储能读数，请检查机器界面",
                    "Switch is on. No current work or energy reading. Check the machine GUI")
                    + (circuit < 0 ? "" : zhEn("和电路 #", " and circuit #") + circuit);
        return prefix + zhEn("没有新产物，未读到具体故障，请核对配方和供能",
                "No new output or specific fault reported. Check recipe and supply")
                + (circuit < 0 ? "" : zhEn("和电路 #", " and circuit #") + circuit);
    }
}
