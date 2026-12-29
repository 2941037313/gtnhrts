package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * S4 P2：一张独立持久化的供电工单（单站点 / 一组 sinks）。
 *
 * <p>状态机：{@code PLANNING → PLACING → (CONNECTING) → VERIFYING → DONE}；任何非终态都可以因缺源/缺线/
 * 验证不通过进入 {@code BLOCKED}（可重试，不是终态），重试用尽后 {@code FAILED}；{@code CANCELLED} 也是
 * 可重试的终态（仅意味着这次执行被取消）。只有 {@link State#DONE} 是真正不可重试的终态；
 * {@code FAILED}/{@code CANCELLED} 可以显式重试回到 {@code PLANNING}（设计 6.1「上限后 FAILED（仍可从 UI 重来）」）。</p>
 *
 * <p>本类纯 Java（只用 {@link BlockPos3}），不依赖 MC/GT。JSON 读写由 {@link PowerTicketStore} 负责。</p>
 */
public final class PowerTicket {
    public enum State {
        PLANNING,
        PLACING,
        CONNECTING,
        VERIFYING,
        DONE,
        BLOCKED,
        FAILED,
        CANCELLED;

        /** DONE / FAILED / CANCELLED（FAILED 与 CANCELLED 仍可显式重试，但不占用调度）。 */
        public boolean isTerminal() {
            return this == DONE || this == FAILED || this == CANCELLED;
        }

        /** 非终态（含 BLOCKED：阻塞仍需保留预占/重试定时器）。 */
        public boolean isActive() {
            return !isTerminal();
        }
    }

    /** 自动规划尝试上限：1 次初始 + 3 次自动重试；用尽后 FAILED，手动 retry 重置。 */
    public static final int MAX_PLAN_ATTEMPTS = 4;
    /** BLOCKED 后自动重试的间隔。 */
    public static final long DEFAULT_RETRY_DELAY_MS = 10_000L;
    /** 内存预占在「无进展」多久后过期（管理器每 tick 刷新活跃 ticket 的预占）。 */
    public static final long RESERVATION_TTL_MS = 10L * 60_000L;

    private static final EnumMap<State, EnumSet<State>> LEGAL = new EnumMap<>(State.class);

    static {
        LEGAL.put(State.PLANNING, EnumSet.of(State.PLACING, State.BLOCKED, State.FAILED, State.CANCELLED));
        LEGAL.put(State.PLACING, EnumSet.of(State.CONNECTING, State.VERIFYING, State.BLOCKED,
                State.FAILED, State.CANCELLED, State.PLANNING));
        LEGAL.put(State.CONNECTING, EnumSet.of(State.VERIFYING, State.BLOCKED, State.FAILED,
                State.CANCELLED, State.PLANNING));
        LEGAL.put(State.VERIFYING, EnumSet.of(State.DONE, State.BLOCKED, State.FAILED, State.CANCELLED,
                State.PLANNING));
        LEGAL.put(State.BLOCKED, EnumSet.of(State.PLANNING, State.FAILED, State.CANCELLED));
        LEGAL.put(State.FAILED, EnumSet.of(State.PLANNING));
        LEGAL.put(State.CANCELLED, EnumSet.of(State.PLANNING));
        LEGAL.put(State.DONE, EnumSet.noneOf(State.class));
    }

    private final String id;
    private final String worldKey;
    private final int dim;
    private String ownerOrderId;
    private final List<PowerDemand> sinks;
    private final long createdAt;
    private long updatedAt;
    private State state;
    private int attempts;
    private long nextRetryAt;
    private String lastError = "";
    private String detail = "";
    private PowerPlan plan;
    private final Set<BlockPos3> placedCables = new LinkedHashSet<>();
    private PowerVerification verification;
    private BlockPos3 stationPos;
    private String recipeHint = "";
    private int recipeMinTier;
    /** 显式提供的配方原始 EU/t（-1 = 未知/不用）。 */
    private long recipeEut = -1L;

    /** 新建一张处于 {@code PLANNING} 的 ticket。 */
    public PowerTicket(String id, String worldKey, int dim, String ownerOrderId,
                       Collection<PowerDemand> sinks, BlockPos3 stationPos, long createdAt) {
        if (id == null || id.trim().isEmpty()) throw new IllegalArgumentException("ticket id must not be empty");
        this.id = id.trim();
        this.worldKey = worldKey == null ? "" : worldKey;
        this.dim = dim;
        this.ownerOrderId = ownerOrderId == null || ownerOrderId.trim().isEmpty() ? null : ownerOrderId.trim();
        List<PowerDemand> demandCopy = new ArrayList<>();
        if (sinks != null) for (PowerDemand d : sinks) if (d != null) demandCopy.add(d);
        this.sinks = Collections.unmodifiableList(demandCopy);
        this.stationPos = stationPos;
        this.createdAt = createdAt;
        this.updatedAt = createdAt;
        this.state = State.PLANNING;
    }

    /**
     * 从持久化数据恢复（绕过状态机，仅 {@link PowerTicketStore} 使用；调用方须保证数据合法）。
     */
    public static PowerTicket restore(String id, String worldKey, int dim, String ownerOrderId,
                                      List<PowerDemand> sinks, BlockPos3 stationPos, long createdAt, long updatedAt,
                                      State state, int attempts, long nextRetryAt, String lastError, String detail,
                                      PowerPlan plan, Collection<BlockPos3> placedCables,
                                      PowerVerification verification, String recipeHint, int recipeMinTier,
                                      long recipeEut) {
        PowerTicket t = new PowerTicket(id, worldKey, dim, ownerOrderId, sinks, stationPos, createdAt);
        t.state = state == null ? State.PLANNING : state;
        t.attempts = Math.max(0, attempts);
        t.nextRetryAt = Math.max(0L, nextRetryAt);
        t.lastError = lastError == null ? "" : lastError;
        t.detail = detail == null ? "" : detail;
        t.plan = plan;
        if (placedCables != null) for (BlockPos3 p : placedCables) if (p != null) t.placedCables.add(p);
        t.verification = verification;
        t.recipeHint = recipeHint == null ? "" : recipeHint;
        t.recipeMinTier = Math.max(0, recipeMinTier);
        t.recipeEut = Math.max(-1L, recipeEut);
        t.updatedAt = updatedAt != 0L ? updatedAt : createdAt;
        return t;
    }

    public static boolean isLegalTransition(State from, State to) {
        if (from == null || to == null) return false;
        EnumSet<State> set = LEGAL.get(from);
        return set != null && set.contains(to);
    }

    // ------------------------------------------------------------------
    //  getters
    // ------------------------------------------------------------------

    public String id() { return id; }
    public String worldKey() { return worldKey; }
    public int dim() { return dim; }
    public String ownerOrderId() { return ownerOrderId; }
    public List<PowerDemand> sinks() { return sinks; }
    public long createdAt() { return createdAt; }
    public long updatedAt() { return updatedAt; }
    public State state() { return state; }
    public boolean isTerminal() { return state.isTerminal(); }
    public int attempts() { return attempts; }
    public long nextRetryAt() { return nextRetryAt; }
    public String lastError() { return lastError; }
    public String detail() { return detail; }
    public PowerPlan plan() { return plan; }
    public Set<BlockPos3> placedCables() { return Collections.unmodifiableSet(new LinkedHashSet<>(placedCables)); }
    public PowerVerification verification() { return verification; }
    public BlockPos3 stationPos() { return stationPos; }
    public String recipeHint() { return recipeHint; }
    public int recipeMinTier() { return recipeMinTier; }
    public long recipeEut() { return recipeEut; }

    // ------------------------------------------------------------------
    //  state machine
    // ------------------------------------------------------------------

    public boolean canTransition(State to) {
        return isLegalTransition(state, to);
    }

    /**
     * 尝试状态流转；不合法时返回 false 且不做任何修改。合法时更新 detail 与 updatedAt。
     */
    public boolean transition(State to, String detail, long now) {
        if (!canTransition(to)) return false;
        this.state = to;
        this.detail = detail == null ? "" : detail;
        this.updatedAt = now;
        return true;
    }

    /** 进入 BLOCKED（保留计划/已放线缆/预占），记录错误码和下次自动重试时间。 */
    public boolean block(String errorCode, String message, long retryAtMs, long now) {
        if (!transition(State.BLOCKED, message, now)) return false;
        this.lastError = errorCode == null ? "" : errorCode;
        this.nextRetryAt = Math.max(0L, retryAtMs);
        return true;
    }

    /** 进入 FAILED（需要显式 retry 才会重新 PLANNING）。 */
    public boolean fail(String errorCode, String message, long now) {
        if (!transition(State.FAILED, message, now)) return false;
        this.lastError = errorCode == null ? "" : errorCode;
        this.nextRetryAt = 0L;
        return true;
    }

    /** 验证通过，进入 DONE（唯一真正不可重试的终态）。 */
    public boolean markDone(String message, long now) {
        if (!transition(State.DONE, message, now)) return false;
        this.lastError = "";
        this.nextRetryAt = 0L;
        return true;
    }

    /**
     * 显式重试：仅 BLOCKED / FAILED / CANCELLED 可以回到 PLANNING；重置自动尝试计数与定时器。
     */
    public boolean retry(String message, long now) {
        if (state != State.BLOCKED && state != State.FAILED && state != State.CANCELLED) return false;
        if (!transition(State.PLANNING, message == null ? "retry requested" : message, now)) return false;
        this.attempts = 0;
        this.nextRetryAt = 0L;
        this.lastError = "";
        return true;
    }

    /** 显式取消（仅非终态；由管理器负责移除未完成投影与释放预占）。 */
    public boolean cancel(String message, long now) {
        return transition(State.CANCELLED, message, now);
    }

    public int incrementAttempts(long now) {
        attempts++;
        updatedAt = now;
        return attempts;
    }

    public void resetAttempts(long now) {
        if (attempts != 0) {
            attempts = 0;
            updatedAt = now;
        }
    }

    // ------------------------------------------------------------------
    //  plan / progress / results（由管理器调用）
    // ------------------------------------------------------------------

    public void setPlan(PowerPlan plan, long now) {
        this.plan = plan;
        this.updatedAt = now;
    }

    public void setVerification(PowerVerification verification, long now) {
        this.verification = verification;
        this.updatedAt = now;
    }

    public void setStationPos(BlockPos3 stationPos) {
        this.stationPos = stationPos;
    }

    public void setOwnerOrderId(String ownerOrderId) {
        this.ownerOrderId = ownerOrderId == null || ownerOrderId.trim().isEmpty() ? null : ownerOrderId.trim();
    }

    public void setHints(String recipeHint, int minTier, long recipeEut) {
        this.recipeHint = recipeHint == null ? "" : recipeHint;
        this.recipeMinTier = Math.max(0, minTier);
        this.recipeEut = Math.max(-1L, recipeEut);
    }

    public void setLastError(String lastError, long now) {
        this.lastError = lastError == null ? "" : lastError;
        this.updatedAt = now;
    }

    public void setNextRetryAt(long nextRetryAt, long now) {
        this.nextRetryAt = Math.max(0L, nextRetryAt);
        this.updatedAt = now;
    }

    public void setDetail(String detail, long now) {
        this.detail = detail == null ? "" : detail;
        this.updatedAt = now;
    }

    /** 记入一格已落地的线缆；返回是否有变化。 */
    public boolean addPlacedCable(BlockPos3 pos, long now) {
        if (pos == null) return false;
        if (!placedCables.add(pos)) return false;
        updatedAt = now;
        return true;
    }

    public boolean removePlacedCable(BlockPos3 pos, long now) {
        if (pos == null || !placedCables.remove(pos)) return false;
        updatedAt = now;
        return true;
    }

    /** 只保留仍在（新）计划里的已落地格；返回是否有变化。 */
    public boolean retainPlacedCables(Collection<BlockPos3> keep, long now) {
        boolean changed = placedCables.retainAll(new LinkedHashSet<>(keep == null
                ? Collections.<BlockPos3>emptySet() : keep));
        if (changed) updatedAt = now;
        return changed;
    }

    public boolean clearPlacedCables(long now) {
        if (placedCables.isEmpty()) return false;
        placedCables.clear();
        updatedAt = now;
        return true;
    }

    @Override
    public String toString() {
        return "PowerTicket{" + id + " " + state + " sinks=" + sinks.size() + " attempts=" + attempts
                + " placed=" + placedCables.size() + (lastError.isEmpty() ? "" : " error=" + lastError) + "}";
    }
}
