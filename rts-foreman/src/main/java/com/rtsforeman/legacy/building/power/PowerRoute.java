package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 一条从电源到 sink 的布线（不可变）。{@code cells} 是从源邻格到汇邻格的线缆格序列（不含机器格），
 * {@code hops == cells.size()}；{@code faceMask[i]} 是 cells[i] 需要的 6 面连接位（bitmask，含首尾，
 * 位方向是「从线缆格指向邻居」）。{@code sourceSide}/{@code sinkSide} 是从机器格指向相邻线缆格的方向。
 */
public final class PowerRoute {
    public final BlockPos3 sourcePos;
    /** 源格指向首根线缆格的方向（0..5）。 */
    public final int sourceSide;
    public final BlockPos3 sinkPos;
    /** 汇格指向末根线缆格的方向（0..5）。 */
    public final int sinkSide;
    public final List<BlockPos3> cells;
    /** 与 cells 等长；每格需要的连接面 bitmask（PowerDirs bit）。 */
    public final int[] faceMask;
    public final String cableId;
    public final int amps;
    public final int hops;
    /** 该路末端可送达的 EU/t = amps * max(0, sourceVoltage − hops*lossPerMeter)。 */
    public final long deliveredEuT;
    /** 是否有格子与其它 Route 共用（干线共享）。 */
    public final boolean sharesTrunk;
    /** 该 sink 的需求峰值 EU/t 与电压（便于验证/展示）。 */
    public final long euPerTick;
    public final int voltage;

    public PowerRoute(BlockPos3 sourcePos, int sourceSide, BlockPos3 sinkPos, int sinkSide, List<BlockPos3> cells,
                      int[] faceMask, String cableId, int amps, int hops, long deliveredEuT, boolean sharesTrunk,
                      long euPerTick, int voltage) {
        this.sourcePos = sourcePos;
        this.sourceSide = sourceSide;
        this.sinkPos = sinkPos;
        this.sinkSide = sinkSide;
        this.cells = Collections.unmodifiableList(new ArrayList<>(cells));
        this.faceMask = faceMask == null ? new int[0] : faceMask.clone();
        this.cableId = cableId;
        this.amps = amps;
        this.hops = hops;
        this.deliveredEuT = deliveredEuT;
        this.sharesTrunk = sharesTrunk;
        this.euPerTick = euPerTick;
        this.voltage = voltage;
    }

    public boolean covers(BlockPos3 pos) {
        return cells.contains(pos);
    }

    /** 该路线是否可达（送达 EU/t ≥ 需求，默认不允许欠压时）。 */
    public boolean meetsDemand() {
        return deliveredEuT >= euPerTick;
    }

    @Override
    public String toString() {
        return "PowerRoute{" + sourcePos + " -> " + sinkPos + " " + cableId + " " + amps + "A hops=" + hops
                + " delivered=" + deliveredEuT + "/" + euPerTick + (sharesTrunk ? " shared" : "") + "}";
    }
}
