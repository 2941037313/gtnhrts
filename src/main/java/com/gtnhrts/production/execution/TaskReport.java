package com.gtnhrts.production.execution;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.function.Function;
import java.util.regex.Pattern;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** Player-facing facts captured before cancelling a step. Never retain a world, plan or live action here. */
public record TaskReport(State state, String task, String step, String reason, String advice, String detail) {
    public enum State {
        WORKING, WAITING, RETRYING, PAUSED, HELD, FAILED;

        public String label() {
            return switch (this) {
                case WORKING -> zhEn("进行中", "Working");
                case WAITING -> zhEn("等待中", "Waiting");
                case RETRYING -> zhEn("等待中", "Waiting");
                case PAUSED -> zhEn("已暂停", "Paused");
                case HELD -> zhEn("需要处理", "Action needed");
                case FAILED -> zhEn("需要处理", "Action needed");
            };
        }
    }

    public TaskReport {
        task = clean(task);
        step = clean(step);
        reason = clean(reason);
        advice = clean(advice);
        detail = clean(detail);
    }

    private static String clean(String s) {
        if (s == null || s.isBlank()) return "";
        if (s.indexOf('§') >= 0) s = s.replaceAll("§[0-9a-fA-Fk-oK-OrR]", "");
        return s.replace('\n', ' ').replace('\r', ' ').trim();
    }

    public boolean alert() { return state != State.WORKING; }

    public boolean stopped() { return state == State.HELD || state == State.FAILED; }

    public String heading() { return state.label() + " · " + task; }

    public String subtitle() {
        return reason.isEmpty() ? step : reason;
    }

    public static String amount(ItemKey key, int count) {
        if (key == null) return "";
        return key.displayName + (key.isFluid() || key.isSmelteryFluid() ? " " + count + " L" : " ×" + count);
    }

    static String position(BlockPos3 pos) {
        if (pos == null) return "";
        if (WorldStation.AE2_WIRELESS_POS.equals(pos)) return zhEn("AE2 无线终端", "AE2 wireless");
        if (WorldStation.isVirtualBackpackPos(pos)) return zhEn("随身背包", "Backpack");
        return pos.toString();
    }

    static String stage(ProductionPlan.PlannedStage stage, int total, WorldStation machine) {
        if (stage == null) return "";
        String product = amount(stage.recipe.primaryOutput, stage.expectedOutputCount);
        String where = machine == null ? RtsI18n.machineName(stage.recipe.machineId)
                : machine.displayName + " " + position(machine.pos);
        return "#" + (stage.stageIndex + 1) + "/" + total + " " + product + " · " + where;
    }

    private static String gapText(ProductionPlan.MissingRequirement gap) {
        if (gap.stationMissing || gap.item == null) return gap.reason;
        if (gap.unavailablePin() || gap.missingPattern()) return join(gap.item.displayName, gap.reason);
        return zhEn("缺 ", "Missing ") + amount(gap.item, gap.missingCount);
    }

    /** 恢复时显示这单实际缺的材料或机器，不把其他尝试过的路线当成确定缺口。 */
    static String resumeBlocker(ProductionPlan plan) {
        if (!plan.hasFailedRoute() || plan.missing.isEmpty()) return plan.availabilitySummary();
        String first = gapText(plan.missing.get(0));
        if (first == null || first.isBlank()) return plan.availabilitySummary();
        return join(amount(plan.target, plan.targetCount), first);
    }

    static TaskReport planning(ItemKey target, int count, ProductionPlan plan, String fallback, boolean retained,
                               Function<RecipeStep, String> stationHint) {
        String title = amount(target, count);
        String phase = zhEn("正在检查配方、库存和机器", "Checking recipe, stock and stations");
        State state = retained ? State.HELD : State.FAILED;
        if (plan == null || plan.missing.isEmpty()) {
            String reason = fallback;
            if (plan != null && plan.hasUnavailableOutputRecipe()) {
                String note = clean(plan.rootTree.statusNote);
                reason = note.isEmpty() ? zhEn("没有匹配的成品配方", "No matching output recipe") : note;
            }
            return problem(state, title, phase, reason, "");
        }
        var distinct = new LinkedHashSet<String>();
        for (var gap : plan.missing) {
            String text = gapText(gap);
            if (text != null && !text.isBlank()) distinct.add(text);
        }
        var gaps = new ArrayList<>(distinct);
        var first = plan.missing.get(0);
        var branch = missingBranch(plan.rootTree, first, "");
        if (branch != null) {
            phase = branch.text;
            if (first.stationMissing && branch.recipe != null && branch.recipe.kind == RecipeStep.Kind.GT_MACHINE) {
                String why = clean(stationHint.apply(branch.recipe));
                if (!why.isBlank() && !distinct.contains(why)) gaps.add(0, why);
            }
        }
        String hint = first.unavailablePin() ? zhEn("打开合成树，重新选择配方", "Choose this recipe again in the tree")
                : first.stationMissing ? zhEn("确认工作区内有符合配方和电压要求的机器，然后刷新",
                "Check bindings, machine tier and recipe requirements, then replan")
                : zhEn("补齐材料，检查仓储是否允许取出，然后刷新再合成",
                "Restock or check storage access, then rescan the tree and start the order");
        return new TaskReport(state, title, phase, gaps.isEmpty() ? fallback : gaps.get(0), hint,
                gaps.size() > 1 ? String.join(" · ", gaps.subList(1, gaps.size())) : "");
    }

    private record Branch(String text, RecipeStep recipe) {}

    private static Branch missingBranch(RecipeTreeNode node, ProductionPlan.MissingRequirement gap, String parent) {
        if (node == null || node.item == null) return null;
        String here = node.item.displayName;
        if (node.recipe != null) here += " · " + RtsI18n.machineName(node.recipe.machineId);
        if (gap.item != null && gap.item.equals(node.item)
                && (gap.stationMissing ? node.isStationMissing() : node.missing && node.recipe == null))
            return new Branch(parent.isEmpty() ? here : parent + " → " + here, node.recipe);
        for (var child : node.children) {
            var found = missingBranch(child, gap, here);
            if (found != null) return found;
        }
        return null;
    }

    /** Known causes keep their original measurements. A symptom alone warrants a check, not a diagnosis. */
    public static TaskReport problem(State state, String task, String step, String raw, String detail) {
        return diagnose(state, task, step, raw, detail).report();
    }

    record Diagnosis(TaskReport report, String brief) {}

    // Controller reports start with the line/machine name and position. Only the observation
    // belongs to this attempt. Keep the original report, including historical readings, intact.
    private static String observation(String reason) {
        for (String suffix : new String[]{"GT 显示（未确认属于本批）", "GT display (batch unknown)",
                "，上次停机原因 ", ". Last shutdown:", " remainingItemsToLoad=", " 上次中断时，", " At the last interruption,"}) {
            int i = reason.indexOf(suffix);
            if (i >= 0) reason = reason.substring(0, i);
        }
        int at = reason.indexOf(" @(");
        int end = at < 0 ? -1 : reason.indexOf(") · ", at);
        return end < 0 ? reason : reason.substring(end + 4);
    }

    private static final Pattern VOLTAGE = Pattern.compile(
            "(?:配方电压不足，需 |Insufficient recipe voltage, requires )\\d+ V \\((\\w+) T\\d+\\)"
                    + "(?:，识别到的加工等级 |\\. Detected processing tier )(\\w+) T\\d+");
    private static final Pattern POWER = Pattern.compile(
            "(?:配方功率不足，需 |Insufficient recipe power, requires )(\\d+ EU/t)");

    static String voltage(String need, String current) {
        return zhEn("需 " + need + "，当前 " + current + "，请核对电压", "Need " + need + ", now " + current + ". Check tier");
    }

    static String machineAdvice(String observation, String key) {
        var voltage = VOLTAGE.matcher(observation);
        if (voltage.find()) return voltage(voltage.group(1), voltage.group(2));
        var power = POWER.matcher(observation);
        if (power.find()) return zhEn("功率不足，需 ", "Supply ") + power.group(1);
        if (contains(key, "结构未成型", "控制器报告未成型", "incomplete structure"))
            return zhEn("未成型，请检查结构", "Check incomplete structure");
        if (contains(key, "排气口被挡", "steam vent blocked"))
            return zhEn("排气受阻，请清空排气面", "Clear blocked steam vent");
        if (contains(key, "输出仍堵塞", "output still blocked"))
            return zhEn("输出堵塞，请清理出口", "Clear blocked output");
        if (contains(key, "工作开关已关闭", "机器开关已关闭", "switch off. check", "机器原本已关闭",
                "machine was already off", "复机后回读仍为关闭", "still switched off after restart"))
            return zhEn("已关机，请核对开关", "Off. Check work switch");
        if (contains(key, "禁止工作", "block reports work disabled", "未收到工作开关读数",
                "no switch reading", "未找到工作开关", "no switch found"))
            return zhEn("开关未读，请核对原机", "Verify machine switch");
        if (contains(key, "维护故障", "维护全部失效", "未找到维护仓", "maintenance faults",
                "maintenance checks failed", "missing maintenance hatch"))
            return zhEn("请检查维护仓", "Check maintenance hatch");
        if (contains(key, "未识别控制器状态控件", "unrecognized controller controls"))
            return zhEn("控件未识别，请核对控制器", "Unknown controls. Check UI");
        if (contains(key, "未收到成型或错误码读数", "no structure or error reading"))
            return zhEn("未读到成型状态，请复查", "No structure data. Recheck");
        if (contains(key, "控制器窗口或方块不匹配", "controller window or block mismatch"))
            return zhEn("窗口不符，请核对控制器", "Check controller window");
        if (contains(key, "控制器窗口已关闭", "controller window closed"))
            return zhEn("窗口已关，请重开控制器", "Reopen controller window");
        if (contains(key, "区块未加载", "chunk unloaded"))
            return zhEn("区块未加载，请靠近", "Move closer to load chunk");
        if (contains(key, "蒸汽不足", "low steam"))
            return zhEn("蒸汽不足，请检查供汽", "Low steam. Check supply");
        if (contains(key, "供能检查未通过", "power check failed", "供能余量", "power wait timed out",
                "蒸汽或电力供应不足", "insufficient steam or power"))
            return zhEn("请核对供能余量", "Check available power");
        if (contains(key, "加工断续", "gt reports stuttering"))
            return zhEn("加工断续，请检查供能", "Stuttering. Check supply");
        if (contains(key, "gt 报告故障", "gt reports an error"))
            return zhEn("GT 报错，请查看机器", "GT error. Check machine");
        if (contains(key, "未见新产物", "没有新产物", "no new product", "no new output"))
            return zhEn("未见产物，请核对配方和进出料", "No output. Check recipe and I/O");
        return "";
    }

    static Diagnosis diagnose(State state, String task, String step, String raw, String detail) {
        String reason = clean(raw);
        String observation = observation(reason);
        String key = observation.toLowerCase(Locale.ROOT);
        String brief = machineAdvice(observation, key);
        String hint;
        if (!brief.isEmpty()) {
            hint = brief;
        } else if (key.startsWith("timed out opening gui of ")
                && contains(key, "storage", "储物容器", "输入口", "输出口", " input port", " output port")) {
            detail = join(detail, reason);
            reason = zhEn("等待储物容器打开超时", "Storage did not open in time");
            brief = zhEn("容器打不开，请检查权限", "Check storage access");
            hint = zhEn("检查距离、遮挡和开箱权限，靠近容器后重试",
                    "Check reach, obstruction and permissions, then retry nearby");
        } else if (contains(key, "输入槽无法接收", "input slot cannot accept")) {
            brief = zhEn("投料受阻，请清理输入槽", "Clear blocked inputs");
            hint = zhEn("检查输入槽的空间、过滤和锁定设置，排除堵塞后继续",
                    "Check input space, filters and locks, then resume");
        } else if (contains(key, "待补原料未到背包", "missing top-up in inventory")) {
            int end = observation.indexOf("，已投 ");
            if (end < 0) end = observation.indexOf(", loaded ");
            int start = key.startsWith("待补原料未到背包 ") ? "待补原料未到背包 ".length()
                    : key.startsWith("missing top-up in inventory ") ? "missing top-up in inventory ".length() : -1;
            brief = start >= 0 && end > start ? zhEn("请核对取料 ", "Check supply of ") + observation.substring(start, end)
                    : zhEn("原料未取到，请核对库存", "Check input availability");
            hint = zhEn("检查剩余原料和仓储取出权限，补齐后继续",
                    "Check available stock and storage access, then resupply and resume");
        } else if (key.contains("ae2") && contains(key, "wireless", "无线", "terminal", "终端")) {
            detail = join(detail, reason);
            reason = key.contains("missing linked")
                    ? zhEn("背包里没有已绑定的 AE2 无线终端", "Linked AE2 wireless terminal missing")
                    : zhEn("无法访问 AE2 无线终端", "AE2 wireless terminal inaccessible");
            brief = zhEn("终端离线，请检查连接", "Check terminal link");
            hint = zhEn("检查终端绑定、电量、无线覆盖范围和网络权限", "Check linking, charge, range and network access");
        } else if (contains(key, "no valid path", "cannot path", "out of reach", "out of front pickup reach", "path execution", "pathfinder", "navigation", "unreachable",
                "no path", "pathing", "failed to reach", "寻路", "路线受阻", "不可达", "无法到达", "无法靠近", "入口")) {
            brief = zhEn("无法靠近，请清理通道", "Clear blocked access");
            hint = zhEn("检查通道是否够高、门能否打开，目标旁是否有地方站立",
                    "Check standing space, headroom and doors. Move closer and retry");
            if (contains(key, "out of reach", "out of front pickup reach")) {
                detail = join(detail, reason);
                reason = zhEn("距离还是太远，请再靠近一点", "Near the target but out of reach");
            } else if (key.contains("no valid path")) {
                detail = join(detail, reason);
                reason = zhEn("找不到路，请检查通道", "No usable path to the target");
            } else if (key.contains("path execution stalled")) {
                detail = join(detail, reason);
                reason = zhEn("前方有障碍，或已偏离路线", "Movement repeatedly stalled or left the route");
            }
        } else if (contains(key, "timed out waiting for", "unable to collect", "zero-progress collect", "chanced_shortfall[")) {
            detail = join(detail, reason);
            reason = key.contains("chanced_shortfall[") ? zhEn("概率产物未达到计划数量", "Chance output below target")
                    : zhEn("等待时间过长，产物还没收齐", "Timed out before all output was collected");
            brief = zhEn("未收齐，请检查输出", "Check missing output");
            hint = zhEn("核对输出槽、总线、管道抽取和实际产量", "Check output slots, buses, extraction and yield");
        } else if (contains(key, "programmed circuit", "电路不匹配")) {
            brief = zhEn("请核对电路编号", "Check circuit number");
            hint = zhEn("检查机器是否支持编程电路，并核对电路编号", "Verify circuit support and configuration number");
        } else if (contains(key, "背包空间", "背包已满", "空格不足", "背包满", "inventory full", "inventory space", "free slots")) {
            brief = zhEn("背包已满，请腾出空位", "Free inventory space");
            hint = zhEn("腾出背包空间，或找一个能存放物品的容器", "Free inventory slots or provide writable storage");
        } else if (contains(key, "空单元", "空容器", "empty cell", "empty fluid", "empty container")) {
            if (key.contains("out of empty fluid cells")) {
                detail = join(detail, reason);
                reason = zhEn("空单元快用完了，产物还没收齐", "Collection stalled with few empty cells");
            }
            brief = zhEn("缺空容器，请补充", "Supply empty containers");
            hint = zhEn("准备兼容的空容器，并检查输出仓能否取液", "Supply compatible empty containers and check hatch access");
        } else if (contains(key, "电压不足", "供电不足", "电力不足", "insufficient voltage", "underpowered")) {
            brief = zhEn("请核对供能和电压", "Check power and tier");
            hint = zhEn("核对配方电压、接线、能源仓或蒸汽供应", "Check recipe tier, wiring, energy hatches or steam supply");
        } else if (contains(key, "gui", "界面", "打开", "open container", "window", "交互")) {
            if (key.contains("timed out opening gui") || key.contains("gui closed")) {
                detail = join(detail, reason);
                reason = key.contains("gui closed") ? zhEn("操作期间机器界面被关闭", "Machine UI closed during interaction")
                        : zhEn("等待机器界面打开超时", "Machine UI did not open in time");
            }
            brief = zhEn("打不开，请检查交互面", "Check access face");
            hint = zhEn("检查交互面、遮挡和访问权限，确认能手动打开目标", "Check the face, obstruction and permission to open the target");
        } else if (contains(key, "输出", "产物", "output", "collect", "收料")) {
            brief = zhEn("收货受阻，请检查输出", "Check blocked output");
            hint = zhEn("检查输出总线和输出仓是否选对、是否有空位，产物有没有被管道抽走",
                    "Check output bindings, free space and any pipes extracting the product");
        } else if (contains(key, "tool", "工具", "耐久")) {
            brief = zhEn("请检查工具和耐久", "Check tool durability");
            hint = zhEn("检查所需工具、耐久度和采掘等级", "Check tools, durability and harvest level");
        } else if (contains(key, "仓储未能核实", "storage not verified", "没有可读取的匹配库存", "no readable matching stock")) {
            brief = zhEn("库存未核实，请检查取料权限", "Verify stock and access");
            hint = zhEn("请核对仓储是否可读，再刷新库存", "Check storage access and rescan stock");
        } else if (contains(key, "材料", "原料", "缺少", "miss", "input", "ingredient", "取料", "库存", "ae2")) {
            if (key.startsWith("missing ") && reason.contains(": "))
                reason = zhEn("缺少 ", "Missing ") + reason.substring(reason.indexOf(": ") + 2);
            brief = zhEn("取料受阻，请核对库存", "Check available stock");
            hint = zhEn("检查材料种类、数量、仓储权限和背包空位", "Check item variants, stock, storage access and free slots");
        } else if (contains(key, "机器", "工作站", "station", "machine", "配方", "recipe", "tier")) {
            brief = zhEn("请核对配方和机器等级", "Check recipe and tier");
            hint = zhEn("核对配方、机器等级和工作范围，然后刷新设备", "Check the recipe, tier and bindings, then rescan stations");
        } else {
            brief = zhEn("生产中断，请查看订单", "Stopped. Check order");
            hint = zhEn("检查上一步和目标位置，若反复出现请保留失败日志", "Check the last step and target. Keep the failure log if this recurs");
        }
        if (reason.isBlank()) reason = zhEn("没有收到具体失败原因", "No failure reason was reported");
        return new Diagnosis(new TaskReport(state, task, step, reason, hint, detail), brief);
    }

    private static boolean contains(String text, String... keys) {
        for (String key : keys) if (text.contains(key)) return true;
        return false;
    }

    static String join(String a, String b) {
        if (a == null || a.isBlank()) return b;
        return b == null || b.isBlank() ? a : a + " · " + b;
    }

    TaskReport retry(int count) {
        return new TaskReport(State.RETRYING, task, step, reason,
                zhEn("第 " + count + " 次检查库存和配方，稍后自动继续",
                        "Rechecking stock and recipe, attempt " + count + ". No action needed"), detail);
    }
}
