package com.rtsforeman.legacy.building.power;

import java.util.Objects;

/**
 * S4 P2：一次「结构 + 规格 + 连通 + 线损」验证的结论（纯数据，可 JSON 序列化）。
 *
 * <p>{@link Verdict#STRUCTURAL_OK} 只表示客户端同步数据上的结构验证通过，不是运行期「机器确实在吃电」
 * 的证据。{@code sourceActiveAt} 是管理器的附加实时证据（0 = 未确认/未知），不阻塞结论。</p>
 */
public final class PowerVerification {
    public enum Verdict {
        /** 线缆存在、规格一致、连接纯净、各线路连通且压降满足需求。 */
        STRUCTURAL_OK,
        /** 计划内的线缆缺失或计划连接面未连上，或线路图不连通。 */
        BROKEN_LINK,
        /** 线缆不是计划的规格（电压/安培/线损/绝缘不符），计划格被别的方块占用，或安培复核超限。 */
        SPEC_MISMATCH,
        /** 实际线损使末端可达 EU/t 低于需求。 */
        LOSS_TOO_HIGH,
        /** 有连接面连到了计划外的邻居（可能给别的机器送电或并网）。 */
        IMPURE_CONNECTION,
        /** 预留：源侧实时证据表明没有在工作（P5 运行期使用）；结构验证本身不会产出。 */
        SOURCE_SILENT,
        /** 缺少必要信息，不能下结论。 */
        UNKNOWN;

        public boolean ok() {
            return this == STRUCTURAL_OK;
        }
    }

    public final Verdict verdict;
    /** 复核后各线路末端可达 EU/t 之和。 */
    public final long deliveredEuT;
    public final int maxHops;
    /** 最近一次观察到源 active/producing 的时间（0 = 未确认/未知）；advisory，不阻塞。 */
    public final long sourceActiveAt;
    public final long checkedAt;
    public final String detail;

    public PowerVerification(Verdict verdict, long deliveredEuT, int maxHops, long sourceActiveAt,
                             long checkedAt, String detail) {
        this.verdict = verdict == null ? Verdict.UNKNOWN : verdict;
        this.deliveredEuT = Math.max(0L, deliveredEuT);
        this.maxHops = Math.max(0, maxHops);
        this.sourceActiveAt = Math.max(0L, sourceActiveAt);
        this.checkedAt = checkedAt;
        this.detail = detail == null ? "" : detail;
    }

    public static PowerVerification unknown(String detail, long checkedAt) {
        return new PowerVerification(Verdict.UNKNOWN, 0L, 0, 0L, checkedAt, detail);
    }

    public PowerVerification withSourceActiveAt(long activeAt) {
        if (activeAt == sourceActiveAt) return this;
        return new PowerVerification(verdict, deliveredEuT, maxHops, activeAt, checkedAt, detail);
    }

    public String summary() {
        StringBuilder sb = new StringBuilder(verdict.name());
        if (deliveredEuT > 0L || maxHops > 0) {
            sb.append(" delivered=").append(deliveredEuT).append("EU/t maxHops=").append(maxHops);
        }
        if (!detail.isEmpty()) sb.append(' ').append(detail);
        return sb.toString();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof PowerVerification)) return false;
        PowerVerification that = (PowerVerification) o;
        return deliveredEuT == that.deliveredEuT && maxHops == that.maxHops
                && sourceActiveAt == that.sourceActiveAt && checkedAt == that.checkedAt
                && verdict == that.verdict && detail.equals(that.detail);
    }

    @Override
    public int hashCode() {
        return Objects.hash(verdict, deliveredEuT, maxHops, sourceActiveAt, checkedAt, detail);
    }

    @Override
    public String toString() {
        return "PowerVerification{" + summary() + "}";
    }
}
