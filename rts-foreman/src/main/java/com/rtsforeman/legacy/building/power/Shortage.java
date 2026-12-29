package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.Objects;

/**
 * 供电规划的短缺/诊断条目。除 {@link Code#CABLE_STOCK} 外均为阻塞（all-or-nothing：有阻塞短缺则 routes 为空）。
 */
public final class Shortage {
    public enum Code {
        /** 搜索半径内无可用电源。 */
        NO_SOURCE,
        /** 有源但可用安培不够。 */
        SOURCE_AMPS,
        /** 只有更低电压的源（MVP 不做升压多 A）。 */
        SOURCE_VOLTAGE_LOW,
        /** 源电压高于 sink 可承受电压：需要降压变压器（本版不自动造）。 */
        NEEDS_TRANSFORMER,
        /** A* 无路（只经过空气/允许格的线缆路径不存在）。 */
        NO_ROUTE,
        /** 长度/线损不达标：换更低损耗线或靠近电源。 */
        TOO_LONG_LOSS,
        /** 没有满足 V/A 的绝缘线缆。 */
        NO_CABLE_SPEC,
        /** 库存/可合成不足（仅警示，不阻塞）。 */
        CABLE_STOCK,
        /** 多方块能源仓总 A 不够（由调用方/探针产生，规划器本身不产出）。 */
        HATCH_AMPS,
        /** 源/路径所在区块未加载（或端点不在规划网格内）。 */
        UNLOADED,
        /** 最短可行路超过 maxRouteLength。 */
        ROUTE_TOO_LONG,
        /** A* 展开节点数超过 maxNodes。 */
        NODE_LIMIT,
        /** 本 ticket 线缆格数超过 maxCablePerTicket。 */
        CABLE_LIMIT,
        /** S4 蒸汽：搜索半径内没有可用的锅炉/蒸汽罐。 */
        NO_STEAM_SOURCE,
        /** S4 蒸汽：锅炉/蒸汽罐的可用 L/t 不够。 */
        STEAM_SOURCE_LT,
        /** S4 蒸汽：没有耐热 ≥ 蒸汽温度、气密且吞吐量足够的单通道流体管道。 */
        NO_STEAM_PIPE,
        /** S4 蒸汽：管道库存/可合成不足（仅警示，不阻塞）。 */
        STEAM_PIPE_STOCK,
        /** S4 蒸汽：本 ticket 管道格数超过 maxPipePerTicket。 */
        STEAM_PIPE_LIMIT
    }

    public final Code code;
    /** 出问题的 sink（可为 null，例如 CABLE_STOCK）。 */
    public final BlockPos3 sinkPos;
    /** 相关的源（可为 null）。 */
    public final BlockPos3 sourcePos;
    public final long needed;
    public final long have;
    public final String detail;

    public Shortage(Code code, BlockPos3 sinkPos, BlockPos3 sourcePos, long needed, long have, String detail) {
        this.code = Objects.requireNonNull(code, "code");
        this.sinkPos = sinkPos;
        this.sourcePos = sourcePos;
        this.needed = needed;
        this.have = have;
        this.detail = detail == null ? "" : detail;
    }

    public Shortage(Code code, BlockPos3 sinkPos, String detail) {
        this(code, sinkPos, null, 0L, 0L, detail);
    }

    /** 只有 CABLE_STOCK / STEAM_PIPE_STOCK 是警示（不阻塞）；其余都阻塞。 */
    public boolean blocking() {
        return code != Code.CABLE_STOCK && code != Code.STEAM_PIPE_STOCK;
    }

    /** 便于 UI/日志的一行摘要："CODE 需要=.. 已有=.. detail"。 */
    public String summary() {
        StringBuilder sb = new StringBuilder(code.name());
        if (needed != 0 || have != 0) sb.append(" need=").append(needed).append(" have=").append(have);
        if (sinkPos != null) sb.append(" sink=").append(sinkPos);
        if (sourcePos != null) sb.append(" source=").append(sourcePos);
        if (!detail.isEmpty()) sb.append(' ').append(detail);
        return sb.toString();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Shortage)) return false;
        Shortage that = (Shortage) o;
        return code == that.code && needed == that.needed && have == that.have
                && Objects.equals(sinkPos, that.sinkPos) && Objects.equals(sourcePos, that.sourcePos)
                && detail.equals(that.detail);
    }

    @Override
    public int hashCode() {
        return Objects.hash(code, sinkPos, sourcePos, needed, have, detail);
    }

    @Override
    public String toString() {
        return "Shortage{" + summary() + "}";
    }
}
