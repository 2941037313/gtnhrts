package com.rtsforeman.legacy.craftorder;

/**
 * 合成树工单里的一行缓存任务（docs/2026-12-24-craftorder-contract.md §2）。
 *
 * <p>字段全部 public、Gson 友好；{@code transient} 字段只在本进程运行期使用（不写入 JSON），
 * 用于把任务关联到实际的 ProductionQueue entry / BuildOrder。</p>
 */
public class CraftOrderTask {
    public static final String KIND_CRAFT = "CRAFT";
    public static final String KIND_PLACE = "PLACE";

    public static final String STATE_PENDING = "PENDING";
    public static final String STATE_RUNNING = "RUNNING";
    public static final String STATE_DONE = "DONE";
    public static final String STATE_FAILED = "FAILED";
    public static final String STATE_BLOCKED = "BLOCKED";
    public static final String STATE_SKIPPED = "SKIPPED";

    public static final String ORIGIN_INITIAL = "INITIAL";
    public static final String ORIGIN_REPAIR = "REPAIR";

    /** 1-based 工单编号 [1][2][3]… */
    public int seq;
    /** "CRAFT" | "PLACE" */
    public String kind;
    /** 展示："合成 熔炉 ×1" / "放置 熔炉" */
    public String title;
    /** CRAFT：物品 canonical key（有的话） */
    public String itemKey;
    /** 物品本地化名 */
    public String itemName;
    /** CRAFT 数量 */
    public int count;
    /**
     * CRAFT（根目标）：真正开始执行前的目标库存基线（在即将起队列条目前记录）；-1 = 未记录（旧工单/尚未开始）。
     * 目标 N = 新做 N 个 → 完成判定看「库存增量 >= count」，不是绝对库存。
     */
    public int startStock = -1;
    /** true = 根目标 CRAFT（×N = 新做 N 个）；false = 机器物品子树 CRAFT（库存已有即可跳过，保持旧口径）。 */
    public boolean root;
    /** PLACE / 机器相关：machineId（如 gt.recipe.furnace） */
    public String machineId;
    /** 机器名（如 蒸汽熔炉） */
    public String machineName;
    public int minTier;
    /** PLACE：BuildDeviceCatalog 的 device id */
    public String deviceId;
    /** PENDING / RUNNING / DONE / FAILED / BLOCKED / SKIPPED */
    public String state;
    /** 原因 / 说明 */
    public String detail;
    /** 是否被「同号修复」改写过 */
    public boolean repaired;
    /** "INITIAL" | "REPAIR" */
    public String origin;
    /** ISO 字符串或 long ms，展示用 */
    public String createdAt;

    // 底层引用和现场落盘。仿真对象、计时起点等 transient 字段只在本次会话使用。
    /** 当前任务对应的 ProductionQueue entryId（CRAFT）或 BuildOrder id（PLACE）。 */
    public String refId;
    public int produced;
    public boolean awaitingSpace;
    public int lastInventory = -1;
    public boolean completedByExecutor;
    public int repairAttempts;
    public String repair = "";
    public String executionError;
    public transient com.rtsforeman.legacy.production.recipe.RecipeTreeNode frozenStep;
    public transient Object planKey;
    public transient com.rtsforeman.legacy.production.recipe.FeasibilitySimulator.SimulationResult simulation;
    public int retries;
    public int planRevision;
    public String cachedPlan;
    public boolean explicitBuild;
    public int areaIndex = -1;
    public String areaIdentity = "";
    public String buildOptions;
    public boolean verifying;
    public boolean interrupted;
    public int deliveredAtLaunch;
    public int expectedOutput;
    public String parentKey;
    public transient long observedAt;
    /** RUNNING 开始时间（ms），用于超时判断；0 = 未知。 */
    public transient long stateSinceMs;
    /** PENDING 开始等待时间（ms）：预检发现还需待建机器时的宽限计时；0 = 未开始。 */
    public transient long ghostWaitSinceMs;

    public CraftOrderTask() {}

    public boolean isPending() {
        return STATE_PENDING.equals(state);
    }

    public boolean isTerminal() {
        return STATE_DONE.equals(state) || STATE_SKIPPED.equals(state)
                || STATE_FAILED.equals(state) || STATE_BLOCKED.equals(state);
    }

    @Override
    public String toString() {
        return "[" + seq + "] " + kind + " " + title + " (" + state + ")";
    }
}
