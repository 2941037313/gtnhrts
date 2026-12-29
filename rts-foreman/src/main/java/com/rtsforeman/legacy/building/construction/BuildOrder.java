package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.building.power.PowerTicket;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.Objects;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * 一条「建设订单」：区快照 + 设备 + 阶段/状态/选址/站点/错误信息，可完整序列化。
 *
 * <p>流程：{@code FLATTEN}（整平）→ {@code BUILD}（选址→放置→验证）。</p>
 * <pre>
 * QUEUED ──▶ FLATTENING ──▶ SITE_SEARCH ──▶ PLACING ──▶ VERIFYING ──▶ DONE
 *               │                │               │             │
 *               ├──(整平单)──────┼───────────────┴─────────────┴──▶ DONE
 *               ▼                ▼               ▼             ▼
 *             FAILED / CANCELLED ──(retry)──▶ QUEUED
 * </pre>
 *
 * <p>{@code deviceId} 为空表示只整平（UI 的「整平」按钮），整平完成后直接 DONE。</p>
 *
 * <p>S2 新增独立订单类别 {@link Kind#ROOF 顶棚}：只按选区 XZ 范围在固定高度铺一层方块，
 * 不整平、不需要设备（{@code deviceId} 为空、{@code count == 0}）。用 {@link #kind} 区分，
 * 老存档没有 {@code kind} 字段时按 {@code deviceId} 是否为空推断为 {@link Kind#BUILD}/{@link Kind#FLATTEN}。</p>
 *
 * <p>S4 P3：设备订单最后一步验证成功后进入 {@link Stage#POWER}：{@code VERIFYING → POWER_PLANNING →
 * POWER_WIRING → VERIFYING(供电工单验证) → DONE}，受阻则 {@code POWER_BLOCKED}（可重试/可跳过供电完成），
 * 工单失败/取消 → {@code FAILED}/{@code CANCELLED}。供电由独立 {@code PowerTicket} 执行，本类只保存
 * {@code powerTicketId} 并镜像其状态；老存档（无新字段）保持原语义，已是 DONE 的老订单不会回溯供电。</p>
 */
public final class BuildOrder {
    /** 订单类别（决定执行路径；与 {@link Stage} 无关）。 */
    public enum Kind {
        /** 整平 + 设备选址/放置/登记站点。 */
        BUILD,
        /** 只整平。 */
        FLATTEN,
        /** S2：顶棚（独立铺设一层，不整平、不需要设备）。 */
        ROOF
    }

    public enum Stage {
        /** 先整平场地。 */
        FLATTEN,
        /** 整平完成后再选址/放置设备。 */
        BUILD,
        /** S2：顶棚（独立施工，不走整平/设备流程）。 */
        ROOF,
        /** S4 P3：设备已全部建成并登记，正在自动供电（布线/验证）。 */
        POWER
    }

    public enum State {
        QUEUED,
        SITE_SEARCH,
        FLATTENING,
        /** S2：顶棚铺设/验收中。 */
        ROOFING,
        PLACING,
        /** S3：控制器已放好，正在搭建/核对整座多方块结构（StructureLib 原生 / GhostProjection 回退）。 */
        CONSTRUCTING,
        VERIFYING,
        /** S4 P3：供电工单规划中（选源/选线）。 */
        POWER_PLANNING,
        /** S4 P3：供电工单布线中（投影线缆/等待落地）。 */
        POWER_WIRING,
        /** S4 P3：供电受阻（缺源/缺线/验证不通过）；非终结，可重试或跳过供电完成。 */
        POWER_BLOCKED,
        DONE,
        FAILED,
        CANCELLED;

        public boolean isTerminal() {
            return this == DONE || this == FAILED || this == CANCELLED;
        }
    }

    /** {@link #targetY} 的哨兵值：由整平规划自动取地表众数。 */
    public static final int NO_TARGET_Y = Integer.MIN_VALUE;
    /** 非顶棚订单的 {@link #roofY} 哨兵值。 */
    public static final int NO_ROOF_Y = Integer.MIN_VALUE;
    /** 失败/取消后允许的手动重试次数上限。 */
    public static final int MAX_ATTEMPTS = 5;
    /** fillItem 为空时的语义：自动从默认填充材料中挑库存最合适的。 */
    public static final String AUTO_FILL_ITEM = "";
    /** S3 结构搭建模式：AUTO 自动选路、NATIVE 只走 StructureLib 原生、GHOST 只走逐格 GhostProjection。 */
    public static final String STRUCTURE_MODE_AUTO = "AUTO";
    public static final String STRUCTURE_MODE_NATIVE = "NATIVE";
    public static final String STRUCTURE_MODE_GHOST = "GHOST";

    /** 选址结果（坐标 + 水平朝向）。 */
    public static final class Site {
        public final BlockPos3 pos;
        public final ForgeDirection facing;

        public Site(BlockPos3 pos, ForgeDirection facing) {
            this.pos = Objects.requireNonNull(pos, "site pos");
            this.facing = facing == null ? ForgeDirection.UNKNOWN : facing;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Site)) return false;
            Site that = (Site) o;
            return pos.equals(that.pos) && facing == that.facing;
        }

        @Override
        public int hashCode() {
            return 31 * pos.hashCode() + facing.hashCode();
        }

        @Override
        public String toString() {
            return pos + "@" + facing;
        }
    }

    // ---- 不可变字段 ----
    public final String id;
    public final long createdAt;
    public final String worldId;
    public final int dim;
    public final String areaLabel;
    public final AreaBox box;
    /** 设备 ID；空串 = 只整平订单。 */
    public final String deviceId;
    public final int count;
    /** 用户指定 y0；{@link #NO_TARGET_Y} = 自动。 */
    public final int targetY;
    /** 用户指定填充材料注册 ID；{@link #AUTO_FILL_ITEM} = 自动。 */
    public final String fillItem;
    /** S1 批量布局（AUTO/ROW/GRID）；整平单无意义，恒为 AUTO。 */
    public final BatchSitePlanner.Layout layout;
    /** 订单类别（BUILD/FLATTEN/ROOF）。 */
    public final Kind kind;
    /** S2 顶棚高度（仅 ROOF；其它订单为 {@link #NO_ROOF_Y}）。 */
    public final int roofY;
    /** S2 顶棚材料注册 ID；{@link #AUTO_FILL_ITEM} = 自动（与整平共用默认材料顺序）。仅 ROOF 有意义。 */
    public final String roofItem;
    /** S3：是否为多方块结构订单（{@code device.multiblock} 的持久化镜像；老存档 false）。 */
    public final boolean structure;
    /** S3：结构蓝图 id（{@code "gt5u:" + itemKey.canonicalKey()}，与 extractor 的 blueprint.id 一致）；空=未记录。 */
    public final String structureId;
    /** S3：来源配方要求的最低等级（0=未知）；站点 tier 低于它 → 明确 FAILED。 */
    public final int requiredTier;
    /** S3：结构搭建模式（{@code AUTO}/{@code NATIVE}/{@code GHOST}）。 */
    public final String structureMode;
    /**
     * S3：显式指定的控制器朝向（NORTH/EAST/SOUTH/WEST）；空串 = 不指定 → 每个候选控制器「正面朝玩家」。
     * 指定了就只用该朝向（放不下就失败），不再按距离挑旋转。
     */
    public final String structureFacing;

    // ---- 可变状态字段 ----
    private Stage stage = Stage.FLATTEN;
    private State state = State.QUEUED;
    private int attempts;
    private Site site;
    private BlockPos3 stationPos;
    private String lastError = "";
    private String detail = "";
    private int resolvedY = NO_TARGET_Y;
    private int planCut;
    private int planFill;
    private int planSkip;
    private int progressDone;
    private int progressTotal;
    private long updatedAt;
    /** S1：本单待建的选址（第一个 = 当前 {@link #site}）；全部建成后清空。 */
    private List<Site> pendingSites = new ArrayList<>();
    /** S1：本单已经建成并确认站点的台数。 */
    private int sitesBuilt;
    /** S4 P3：本单已建成并确认站点的全部位置（批量订单共享一张供电工单的 sink 来源）。 */
    private List<Site> builtSites = new ArrayList<>();
    /** S4 P3：当前关联的供电工单 id；null = 尚未/不再关联。 */
    private String powerTicketId;
    /** S4 P3：供电工单最近一次镜像到订单的状态名（展示/存档；真正的状态在工单上）。 */
    private String powerTicketState = "";
    /** S4 P3：跳过供电/无 EU 需求时记下的警告文案。 */
    private String powerWarning = "";
    /** S4 P3：用户显式要求在设备建成后跳过自动供电。 */
    private boolean skipPower;

    public BuildOrder(String id, long createdAt, String worldId, int dim, String areaLabel, AreaBox box,
                      String deviceId, int count, int targetY, String fillItem) {
        this(id, createdAt, worldId, dim, areaLabel, box, deviceId, count, targetY, fillItem,
                BatchSitePlanner.Layout.AUTO);
    }

    public BuildOrder(String id, long createdAt, String worldId, int dim, String areaLabel, AreaBox box,
                      String deviceId, int count, int targetY, String fillItem,
                      BatchSitePlanner.Layout layout) {
        this(id, createdAt, worldId, dim, areaLabel, box, deviceId, count, targetY, fillItem, layout,
                null, NO_ROOF_Y, AUTO_FILL_ITEM);
    }

    /**
     * 完整构造（S2）：{@code kind == null} 时按 deviceId 是否为空推断 BUILD/FLATTEN（老调用/老存档兼容）。
     * ROOF 订单强制 deviceId=""、count=0、layout=AUTO。
     */
    public BuildOrder(String id, long createdAt, String worldId, int dim, String areaLabel, AreaBox box,
                      String deviceId, int count, int targetY, String fillItem,
                      BatchSitePlanner.Layout layout, Kind kind, int roofY, String roofItem) {
        this(id, createdAt, worldId, dim, areaLabel, box, deviceId, count, targetY, fillItem,
                layout, kind, roofY, roofItem, false, "", 0, STRUCTURE_MODE_AUTO);
    }

    /**
     * 完整构造（S3）：在 S2 的参数之后追加多方块字段（旧调用/老存档保持兼容）。
     * {@code structure == true} 时强制 count=1、layout=AUTO（S3 v1 一次只建 1 台控制器）。
     */
    public BuildOrder(String id, long createdAt, String worldId, int dim, String areaLabel, AreaBox box,
                      String deviceId, int count, int targetY, String fillItem,
                      BatchSitePlanner.Layout layout, Kind kind, int roofY, String roofItem,
                      boolean structure, String structureId, int requiredTier, String structureMode) {
        this(id, createdAt, worldId, dim, areaLabel, box, deviceId, count, targetY, fillItem,
                layout, kind, roofY, roofItem, structure, structureId, requiredTier, structureMode, "");
    }

    /**
     * 完整构造（S3 + 显式朝向）：{@code structureFacing} 为空 = 不指定（控制器正面朝玩家），
     * 否则必须是 NORTH/EAST/SOUTH/WEST（其它值/UNKNOWN 规范化为空）。
     */
    public BuildOrder(String id, long createdAt, String worldId, int dim, String areaLabel, AreaBox box,
                      String deviceId, int count, int targetY, String fillItem,
                      BatchSitePlanner.Layout layout, Kind kind, int roofY, String roofItem,
                      boolean structure, String structureId, int requiredTier, String structureMode,
                      String structureFacing) {
        if (id == null || id.trim().isEmpty()) throw new IllegalArgumentException("order id is required");
        if (box == null) throw new IllegalArgumentException("order box is required");
        String dev = deviceId == null ? "" : deviceId.trim();
        int cnt = Math.max(0, count);
        Kind resolvedKind = kind != null ? kind : (dev.isEmpty() ? Kind.FLATTEN : Kind.BUILD);
        boolean isStructure = structure && resolvedKind == Kind.BUILD;
        if (resolvedKind == Kind.ROOF) {
            dev = "";
            cnt = 0;
        }
        if (isStructure) cnt = 1;
        this.id = id.trim();
        this.createdAt = createdAt > 0L ? createdAt : System.currentTimeMillis();
        this.worldId = worldId == null ? "" : worldId;
        this.dim = dim;
        this.areaLabel = areaLabel == null ? "" : areaLabel;
        this.box = box;
        this.deviceId = dev;
        this.count = cnt;
        this.targetY = targetY;
        this.fillItem = normalizeFillItem(fillItem);
        this.layout = resolvedKind == Kind.ROOF || isStructure || layout == null
                ? BatchSitePlanner.Layout.AUTO : layout;
        this.kind = resolvedKind;
        this.roofY = resolvedKind == Kind.ROOF ? roofY : NO_ROOF_Y;
        this.roofItem = resolvedKind == Kind.ROOF ? normalizeFillItem(roofItem) : AUTO_FILL_ITEM;
        this.structure = isStructure;
        this.structureId = isStructure && structureId != null ? structureId.trim() : "";
        this.requiredTier = isStructure ? Math.max(0, requiredTier) : 0;
        this.structureMode = isStructure ? normalizeStructureMode(structureMode) : STRUCTURE_MODE_AUTO;
        this.structureFacing = isStructure ? normalizeStructureFacing(structureFacing) : "";
        this.updatedAt = this.createdAt;
        if (resolvedKind == Kind.ROOF) this.stage = Stage.ROOF;
    }

    public static BuildOrder create(String worldId, int dim, AreaBox box, String areaLabel,
                                    String deviceId, int count, Integer targetY, String fillItem) {
        return create(worldId, dim, box, areaLabel, deviceId, count, targetY, fillItem,
                BatchSitePlanner.Layout.AUTO);
    }

    public static BuildOrder create(String worldId, int dim, AreaBox box, String areaLabel,
                                    String deviceId, int count, Integer targetY, String fillItem,
                                    BatchSitePlanner.Layout layout) {
        return new BuildOrder(UUID.randomUUID().toString(), System.currentTimeMillis(),
                worldId, dim, areaLabel, box, deviceId, count,
                targetY == null ? NO_TARGET_Y : targetY, fillItem, layout);
    }

    public static BuildOrder createFlattenOnly(String worldId, int dim, AreaBox box, String areaLabel,
                                               Integer targetY, String fillItem) {
        return new BuildOrder(UUID.randomUUID().toString(), System.currentTimeMillis(),
                worldId, dim, areaLabel, box, "", 0,
                targetY == null ? NO_TARGET_Y : targetY, fillItem);
    }

    /**
     * S2：顶棚订单。在选区的 XZ 范围、{@code roofY} 高度铺一层方块；不整平、不需要设备。
     * {@code roofItem} 为空表示自动选材（圆石/泥土/石头中库存最合适的）。
     */
    public static BuildOrder createRoof(String worldId, int dim, AreaBox box, String areaLabel,
                                        int roofY, String roofItem) {
        return new BuildOrder(UUID.randomUUID().toString(), System.currentTimeMillis(),
                worldId, dim, areaLabel, box, "", 0, NO_TARGET_Y, "", BatchSitePlanner.Layout.AUTO,
                Kind.ROOF, roofY, roofItem);
    }

    /**
     * S3：多方块结构订单（一次 1 台控制器；count=1、layout=AUTO）。
     * {@code structureId} 来自 {@link BuildDevice#structureId()}，恢复时与重新提取的 blueprint.id 比较。
     */
    public static BuildOrder createStructure(String worldId, int dim, AreaBox box, String areaLabel,
                                             String deviceId, Integer targetY, String fillItem,
                                             String structureId, int requiredTier, String structureMode) {
        return createStructure(worldId, dim, box, areaLabel, deviceId, targetY, fillItem,
                structureId, requiredTier, structureMode, null);
    }

    /** S3：带显式控制器朝向（null/空 = 不指定 → 朝玩家）的多方块订单。 */
    public static BuildOrder createStructure(String worldId, int dim, AreaBox box, String areaLabel,
                                             String deviceId, Integer targetY, String fillItem,
                                             String structureId, int requiredTier, String structureMode,
                                             String structureFacing) {
        return new BuildOrder(UUID.randomUUID().toString(), System.currentTimeMillis(),
                worldId, dim, areaLabel, box, deviceId, 1,
                targetY == null ? NO_TARGET_Y : targetY, fillItem,
                BatchSitePlanner.Layout.AUTO, Kind.BUILD, NO_ROOF_Y, AUTO_FILL_ITEM,
                true, structureId, requiredTier, structureMode, structureFacing);
    }

    /** S3：规范化显式朝向；空/UNKNOWN/非法 → ""（= 不指定，按候选控制器「正面朝玩家」）。 */
    public static String normalizeStructureFacing(String raw) {
        if (raw == null) return "";
        String s = raw.trim().toUpperCase(java.util.Locale.ROOT);
        if ("NORTH".equals(s) || "EAST".equals(s) || "SOUTH".equals(s) || "WEST".equals(s)) return s;
        return "";
    }

    /** S3：规范化结构模式；未知/空 → AUTO。 */
    public static String normalizeStructureMode(String raw) {
        if (raw == null) return STRUCTURE_MODE_AUTO;
        String s = raw.trim().toUpperCase(java.util.Locale.ROOT);
        if (STRUCTURE_MODE_NATIVE.equals(s) || STRUCTURE_MODE_GHOST.equals(s)) return s;
        return STRUCTURE_MODE_AUTO;
    }

    /** 解析持久化的 kind；null/未知返回 null（调用方按 deviceId 推断，兼容老存档）。 */
    public static Kind parseKind(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        try {
            return Kind.valueOf(s.toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    public static String normalizeFillItem(String raw) {
        return raw == null ? AUTO_FILL_ITEM : raw.trim();
    }

    /**
     * S4 P3：供电工单状态 → 订单状态（纯映射）。DONE → DONE；BLOCKED → POWER_BLOCKED；
     * FAILED → FAILED（需 retryOrder 重试工单）；CANCELLED → CANCELLED；VERIFYING → VERIFYING；
     * PLANNING → POWER_PLANNING；PLACING/CONNECTING → POWER_WIRING。
     */
    public static State powerStateFor(PowerTicket.State ticketState) {
        if (ticketState == null) return null;
        switch (ticketState) {
            case PLANNING:
                return State.POWER_PLANNING;
            case PLACING:
            case CONNECTING:
                return State.POWER_WIRING;
            case VERIFYING:
                return State.VERIFYING;
            case BLOCKED:
                return State.POWER_BLOCKED;
            case FAILED:
                return State.FAILED;
            case CANCELLED:
                return State.CANCELLED;
            case DONE:
                return State.DONE;
            default:
                return null;
        }
    }

    public boolean isFlattenOnly() {
        return kind == Kind.FLATTEN;
    }

    /** S2：是否为顶棚订单（不整平、不需要设备）。 */
    public boolean isRoof() {
        return kind == Kind.ROOF;
    }

    /** S3：是否为多方块结构订单。 */
    public boolean isStructure() {
        return structure;
    }

    /** 是否为「整平 + 设备」的普通建设订单。 */
    public boolean isDeviceBuild() {
        return kind == Kind.BUILD;
    }

    /** 状态机是否允许从 {@code from} 迁移到 {@code to}。 */
    public static boolean isLegalTransition(State from, State to) {
        if (from == null || to == null) return false;
        if (from == to) return true;
        switch (from) {
            case DONE:
                return false;
            case CANCELLED:
                return to == State.QUEUED || to == State.POWER_PLANNING;
            case FAILED:
                return to == State.QUEUED || to == State.CANCELLED || to == State.POWER_PLANNING;
            case VERIFYING:
                return to != State.QUEUED;
            case PLACING:
                return to != State.QUEUED && to != State.DONE;
            case ROOFING:
                // 顶棚是独立流程：只允许完成 / 失败 / 取消（失败与取消由 markFailed/cancel 直接写入）。
                return to == State.DONE || to == State.FAILED || to == State.CANCELLED;
            case CONSTRUCTING:
                // S3：控制器已放好、结构未完成。可进入验收、回退重新放置/选址，或直接失败/取消；
                // 不允许绕过 VERIFYING 直接 DONE，也不允许回到 QUEUED。
                return to == State.VERIFYING || to == State.PLACING || to == State.FAILED
                        || to == State.CANCELLED;
            case POWER_PLANNING:
                // S4 P3：POWER_* 不得直接 DONE；DONE 只能从供电 VERIFYING（工单 DONE）到达。
                return to == State.POWER_WIRING || to == State.POWER_BLOCKED
                        || to == State.FAILED || to == State.CANCELLED;
            case POWER_WIRING:
                return to == State.VERIFYING || to == State.POWER_PLANNING || to == State.POWER_BLOCKED
                        || to == State.FAILED || to == State.CANCELLED;
            case POWER_BLOCKED:
                return to == State.POWER_PLANNING || to == State.FAILED || to == State.CANCELLED;
            case QUEUED:
            case FLATTENING:
            case SITE_SEARCH:
            default:
                if (to == State.QUEUED) return false;
                // 仅整平单可在整平阶段直接完成；普通订单必须先进入 VERIFYING。
                if (to == State.DONE) return from != State.SITE_SEARCH;
                return true;
        }
    }

    /** 按状态机迁移；非法迁移返回 false 且不改变任何字段。 */
    public boolean transition(State next, String detail) {
        if (next == null || !isLegalTransition(state, next)) return false;
        this.state = next;
        this.detail = detail == null ? "" : detail;
        this.updatedAt = System.currentTimeMillis();
        return true;
    }

    /** 整平完成并转入 BUILD 阶段（调用方随后 transition 到 SITE_SEARCH）。 */
    public void enterBuildStage() {
        this.stage = Stage.BUILD;
        this.updatedAt = System.currentTimeMillis();
    }

    public void setStage(Stage stage) {
        if (stage == null || this.stage == stage) return;
        this.stage = stage;
        this.updatedAt = System.currentTimeMillis();
    }

    /** 标记完成；记录站点坐标（仅整平单为 null）。 */
    public boolean markDone(BlockPos3 stationPos, String detail) {
        if (state == State.DONE || state == State.CANCELLED) return false;
        if (!isLegalTransition(state, State.DONE)) return false;
        this.state = State.DONE;
        this.stationPos = stationPos;
        this.lastError = "";
        this.detail = detail == null ? "" : detail;
        this.updatedAt = System.currentTimeMillis();
        return true;
    }

    /**
     * S4 P3：设备全部建成并登记后进入供电阶段（仅设备订单 BUILD，且当前处于 VERIFYING）。
     * 进入后 stage=POWER、state=POWER_PLANNING；真正的供电由 PowerTicketManager 的独立工单推进。
     */
    public boolean beginPowerStage(String detail) {
        if (kind != Kind.BUILD) return false;
        if (stage == Stage.POWER) return false;
        if (state != State.VERIFYING) return false;
        this.stage = Stage.POWER;
        this.updatedAt = System.currentTimeMillis();
        return transition(State.POWER_PLANNING, detail);
    }

    /**
     * S4 P3：把订单状态推进到与供电工单状态一致（只走合法迁移；必要时经过中间状态补齐，
     * 例如存档时订单在 POWER_PLANNING 而工单已 VERIFYING/DONE）。detail 为空时不覆盖原 detail。
     * 返回是否已到达 target。
     */
    public boolean syncPowerState(State target, String detail) {
        if (target == null) return false;
        for (int guard = 0; guard < 10 && state != target; guard++) {
            State next = isLegalTransition(state, target) ? target : powerMirrorBridge(state, target);
            if (next == null || !isLegalTransition(state, next)) break;
            // detail 为空 = 不覆盖原 detail（工单 DONE 通常带有验证摘要；仅迁移时保留旧文案）。
            transition(next, detail == null || detail.isEmpty() ? this.detail : detail);
        }
        if (state == target) {
            if (detail != null && !detail.isEmpty()) setDetail(detail);
            return true;
        }
        return false;
    }

    /** 镜像补齐用的中间状态（只在直接迁移不合法时使用）。 */
    private static State powerMirrorBridge(State from, State target) {
        switch (target) {
            case POWER_WIRING:
                if (from == State.VERIFYING) return State.POWER_PLANNING;
                return null;
            case VERIFYING:
                if (from == State.POWER_PLANNING) return State.POWER_WIRING;
                if (from == State.POWER_BLOCKED || from == State.FAILED || from == State.CANCELLED) {
                    return State.POWER_PLANNING;
                }
                return null;
            case DONE:
                if (from == State.POWER_PLANNING) return State.POWER_WIRING;
                if (from == State.POWER_WIRING) return State.VERIFYING;
                if (from == State.POWER_BLOCKED || from == State.FAILED || from == State.CANCELLED) {
                    return State.POWER_PLANNING;
                }
                return null;
            default:
                return null;
        }
    }

    /**
     * S4 P3：用户显式「跳过供电并完成」——只有供电阶段（POWER_PLANNING / POWER_WIRING / VERIFYING /
     * POWER_BLOCKED / FAILED）可用。绕过常规状态机直接写入 DONE（常规 transition 仍禁止 POWER_* → DONE），
     * 同时记录 powerWarning；不清理已放下的方块/站点。
     */
    public boolean skipPowerComplete(String detail, String warning) {
        if (stage != Stage.POWER) return false;
        if (state != State.POWER_PLANNING && state != State.POWER_WIRING && state != State.VERIFYING
                && state != State.POWER_BLOCKED && state != State.FAILED) return false;
        this.skipPower = true;
        this.state = State.DONE;
        this.lastError = "";
        this.detail = detail == null ? "" : detail;
        this.powerWarning = warning == null ? "" : warning;
        this.powerTicketState = "SKIPPED";
        this.updatedAt = System.currentTimeMillis();
        return true;
    }

    public boolean markFailed(String reason) {
        if (state == State.DONE || state == State.CANCELLED) return false;
        String msg = reason == null || reason.trim().isEmpty()
                ? RtsI18n.zhEn("未知错误", "Unknown error") : reason.trim();
        this.state = State.FAILED;
        this.lastError = msg;
        this.detail = msg;
        this.updatedAt = System.currentTimeMillis();
        return true;
    }

    public boolean cancel() {
        if (state == State.DONE || state == State.CANCELLED) return false;
        this.state = State.CANCELLED;
        this.detail = RtsI18n.zhEn("已取消", "Cancelled");
        this.updatedAt = System.currentTimeMillis();
        return true;
    }

    /** 手动重试：FAILED/CANCELLED → QUEUED，保留 stage/site，attempts+1。 */
    public boolean retry() {
        if (state != State.FAILED && state != State.CANCELLED) return false;
        if (attempts >= MAX_ATTEMPTS) return false;
        this.attempts++;
        this.state = State.QUEUED;
        this.lastError = "";
        this.detail = RtsI18n.zhEnf("重试 %d/%d", "Retry %d/%d", attempts, MAX_ATTEMPTS);
        this.updatedAt = System.currentTimeMillis();
        return true;
    }

    /**
     * S4 P3：供电阶段重试（不重建已建成设备）：POWER_BLOCKED / FAILED / CANCELLED / QUEUED → POWER_PLANNING。
     * 不增加建设重试次数（attempts 只记建设阶段的重试）；由 BuildOrderManager 同步重试关联的供电工单。
     */
    public boolean retryPower() {
        if (stage != Stage.POWER) return false;
        if (state != State.POWER_BLOCKED && state != State.FAILED && state != State.CANCELLED
                && state != State.QUEUED) return false;
        if (!isLegalTransition(state, State.POWER_PLANNING)) return false;
        this.state = State.POWER_PLANNING;
        this.lastError = "";
        this.detail = RtsI18n.zhEn("重试供电…", "Retrying power supply…");
        this.updatedAt = System.currentTimeMillis();
        return true;
    }

    public void setSite(Site site) {
        if (Objects.equals(this.site, site)) return;
        this.site = site;
        this.updatedAt = System.currentTimeMillis();
    }

    public void setStationPos(BlockPos3 stationPos) {
        if (Objects.equals(this.stationPos, stationPos)) return;
        this.stationPos = stationPos;
        this.updatedAt = System.currentTimeMillis();
    }

    /** S1：整批待建选址（第一个即当前 site）；null = 清空（重试时重新规划）。 */
    public void setPendingSites(List<Site> sites) {
        List<Site> next = sites == null ? new ArrayList<>() : new ArrayList<>(sites);
        if (next.equals(this.pendingSites)) return;
        this.pendingSites = next;
        this.updatedAt = System.currentTimeMillis();
    }

    public List<Site> getPendingSites() {
        return Collections.unmodifiableList(pendingSites);
    }

    public int getSitesBuilt() {
        return sitesBuilt;
    }

    /** 一台设备已建成并确认站点：从待建列表移除并计数（旧存档没有待建列表时只计数）。 */
    public void markSiteBuilt(Site built) {
        // 不能假设建好的那台一定是 pendingSites.get(0)：选了「当前可达的最近」之后，建好的可能是列表中间的。
        // （实测 bug：334 建好后没从 pending 移除 → 之后又被选一次、331 被当成不可用跳过 → 最后变成 AUTO 乱放。）
        if (built != null) pendingSites.remove(built);
        if (built != null && !builtSites.contains(built)) builtSites.add(built);
        sitesBuilt++;
        this.updatedAt = System.currentTimeMillis();
    }

    /** 持久化恢复 S1 批量字段（不做状态机校验）。 */
    void restoreBatch(List<Site> pendingSites, int sitesBuilt) {
        this.pendingSites = pendingSites == null ? new ArrayList<>() : new ArrayList<>(pendingSites);
        this.sitesBuilt = Math.max(0, Math.min(sitesBuilt, count));
    }

    /** S4 P3：持久化恢复供电字段（不做状态机校验；老存档缺失字段 → null/空/false）。 */
    void restorePower(String powerTicketId, List<Site> builtSites, boolean skipPower,
                      String powerTicketState, String powerWarning) {
        this.powerTicketId = powerTicketId == null || powerTicketId.trim().isEmpty() ? null : powerTicketId.trim();
        this.builtSites = builtSites == null ? new ArrayList<>() : new ArrayList<>(builtSites);
        this.skipPower = skipPower;
        this.powerTicketState = powerTicketState == null ? "" : powerTicketState;
        this.powerWarning = powerWarning == null ? "" : powerWarning;
    }

    /** S4 P3：全部已建成并确认站点的位置（只读快照；批量订单全部建成后即供电工单的 sink 来源）。 */
    public List<Site> getBuiltSites() {
        return Collections.unmodifiableList(new ArrayList<>(builtSites));
    }

    public boolean isPowerStage() {
        return stage == Stage.POWER;
    }

    /** 当前关联的供电工单 id；null = 未关联。 */
    public String getPowerTicketId() {
        return powerTicketId;
    }

    /** 关联/切换供电工单（id 为空/null = 解除关联）。内容不变时不触碰 updatedAt。 */
    public void setPowerTicketId(String powerTicketId) {
        String next = powerTicketId == null || powerTicketId.trim().isEmpty() ? null : powerTicketId.trim();
        if (Objects.equals(this.powerTicketId, next)) return;
        this.powerTicketId = next;
        this.updatedAt = System.currentTimeMillis();
    }

    /** 最近一次镜像的供电工单状态名（"" = 未知/未进入供电）。 */
    public String getPowerTicketState() {
        return powerTicketState;
    }

    public void setPowerTicketState(String powerTicketState) {
        String next = powerTicketState == null ? "" : powerTicketState.trim();
        if (next.equals(this.powerTicketState)) return;
        this.powerTicketState = next;
        this.updatedAt = System.currentTimeMillis();
    }

    /** 跳过供电/无 EU 需求时的警告文案（"" = 无警告）。 */
    public String getPowerWarning() {
        return powerWarning;
    }

    public void setPowerWarning(String powerWarning) {
        String next = powerWarning == null ? "" : powerWarning;
        if (next.equals(this.powerWarning)) return;
        this.powerWarning = next;
        this.updatedAt = System.currentTimeMillis();
    }

    /** 用户是否要求建成后跳过自动供电。 */
    public boolean isSkipPower() {
        return skipPower;
    }

    public void setSkipPower(boolean skipPower) {
        if (this.skipPower == skipPower) return;
        this.skipPower = skipPower;
        this.updatedAt = System.currentTimeMillis();
    }

    /** 写入供电工单给出的原因（不改变状态；DONE 时传空串清空）。 */
    public void setPowerError(String error) {
        String next = error == null ? "" : error;
        if (next.equals(this.lastError)) return;
        this.lastError = next;
        this.updatedAt = System.currentTimeMillis();
    }

    /** 记录本次执行计划（y0 + 初始挖/填/跳过数量），并把进度归零。 */
    public void recordPlan(int y0, int cut, int fill, int skip) {
        this.resolvedY = y0;
        this.planCut = Math.max(0, cut);
        this.planFill = Math.max(0, fill);
        this.planSkip = Math.max(0, skip);
        this.progressDone = 0;
        this.progressTotal = this.planCut + this.planFill;
        this.updatedAt = System.currentTimeMillis();
    }

    public void setProgress(int done, int total) {
        int safeTotal = Math.max(0, total);
        int safeDone = Math.max(0, Math.min(done, safeTotal));
        if (safeDone == progressDone && safeTotal == progressTotal) return;
        this.progressDone = safeDone;
        this.progressTotal = safeTotal;
        this.updatedAt = System.currentTimeMillis();
    }

    /** 更新进度描述（内容不变时不触碰 updatedAt，避免无意义落盘）。 */
    public void setDetail(String detail) {
        String next = detail == null ? "" : detail;
        if (next.equals(this.detail)) return;
        this.detail = next;
        this.updatedAt = System.currentTimeMillis();
    }

    /** 持久化恢复专用：直接写入所有可变字段，不做状态机校验。 */
    void restoreState(Stage stage, State state, int attempts, Site site, BlockPos3 stationPos,
                      String lastError, String detail, int resolvedY,
                      int planCut, int planFill, int planSkip,
                      int progressDone, int progressTotal, long updatedAt) {
        this.stage = kind == Kind.ROOF ? Stage.ROOF : (stage == null ? Stage.FLATTEN : stage);
        this.state = state == null ? State.QUEUED : state;
        this.attempts = Math.max(0, attempts);
        this.site = site;
        this.stationPos = stationPos;
        this.lastError = lastError == null ? "" : lastError;
        this.detail = detail == null ? "" : detail;
        this.resolvedY = resolvedY;
        this.planCut = Math.max(0, planCut);
        this.planFill = Math.max(0, planFill);
        this.planSkip = Math.max(0, planSkip);
        this.progressTotal = Math.max(0, progressTotal);
        this.progressDone = Math.max(0, Math.min(progressDone, this.progressTotal));
        this.updatedAt = updatedAt > 0L ? updatedAt : System.currentTimeMillis();
    }

    /** 让测试/调试可精确检查持久化时间戳之外的字段；不用于正常流程。 */
    void restoreUpdatedAt(long updatedAt) {
        this.updatedAt = updatedAt;
    }

    // ---- getters ----
    public Stage getStage() {
        return stage;
    }

    public State getState() {
        return state;
    }

    public int getAttempts() {
        return attempts;
    }

    public Site getSite() {
        return site;
    }

    public BlockPos3 getStationPos() {
        return stationPos;
    }

    public String getLastError() {
        return lastError;
    }

    public String getDetail() {
        return detail;
    }

    public int getResolvedY() {
        return resolvedY;
    }

    public int getPlanCut() {
        return planCut;
    }

    public int getPlanFill() {
        return planFill;
    }

    public int getPlanSkip() {
        return planSkip;
    }

    public int getProgressDone() {
        return progressDone;
    }

    public int getProgressTotal() {
        return progressTotal;
    }

    public long getUpdatedAt() {
        return updatedAt;
    }

    public boolean isTerminal() {
        return state.isTerminal();
    }

    /** UI 用中文/英文状态文案。 */
    public String getStateText() {
        switch (state) {
            case QUEUED:
                return RtsI18n.zhEn("排队中", "Queued");
            case SITE_SEARCH:
                return RtsI18n.zhEn("选址中", "Selecting site");
            case FLATTENING:
                return RtsI18n.zhEn("整平中", "Flattening");
            case ROOFING:
                return RtsI18n.zhEn("铺顶棚中", "Roofing");
            case PLACING:
                return RtsI18n.zhEn("放置中", "Placing");
            case CONSTRUCTING:
                return RtsI18n.zhEn("多方块搭建中", "Constructing multiblock");
            case VERIFYING:
                if (stage == Stage.POWER) return RtsI18n.zhEn("供电验证中", "Verifying power");
                return RtsI18n.zhEn("确认站点中", "Verifying station");
            case POWER_PLANNING:
                return RtsI18n.zhEn("供电规划中", "Planning power");
            case POWER_WIRING:
                return RtsI18n.zhEn("供电布线中", "Wiring power");
            case POWER_BLOCKED:
                return RtsI18n.zhEn("供电受阻", "Power blocked");
            case DONE:
                return RtsI18n.zhEn("已完成", "Done");
            case FAILED:
                return RtsI18n.zhEn("失败", "Failed");
            case CANCELLED:
                return RtsI18n.zhEn("已取消", "Cancelled");
            default:
                return state.name();
        }
    }

    @Override
    public String toString() {
        String what = isStructure() ? "<multiblock " + deviceId + ">"
                : isRoof() ? "<roof y=" + roofY + ">"
                : (isFlattenOnly() ? "<flatten-only>" : deviceId + "x" + count);
        return "BuildOrder{" + id + " " + what
                + " stage=" + stage + " state=" + state + " site=" + site + " station=" + stationPos + "}";
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof BuildOrder && id.equals(((BuildOrder) o).id));
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }
}
