package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 一条从锅炉/蒸汽罐到用汽 sink 的管道布线（不可变）。
 *
 * <p>{@code cells} 是从源邻格到汇邻格的管道格序列（不含机器格），{@code hops == cells.size()}；
 * {@code faceMask[i]} 是 cells[i] 需要的 6 面连接位（bitmask，方向 = 从管道格指向邻居）。
 * {@code sourceSide}/{@code sinkSide} 是从机器格指向相邻管道格的方向。{@code pipeId} 对应
 * {@link SteamPipeSpec#id}；{@code litersPerTick} 是该路的稳态流量（= 该 sink 的需求 L/t）。</p>
 */
public final class SteamRoute {
    public final BlockPos3 sourcePos;
    public final int sourceSide;
    public final BlockPos3 sinkPos;
    public final int sinkSide;
    public final List<BlockPos3> cells;
    public final int[] faceMask;
    public final String pipeId;
    public final long litersPerTick;
    public final int hops;
    public final boolean sharesTrunk;

    public SteamRoute(BlockPos3 sourcePos, int sourceSide, BlockPos3 sinkPos, int sinkSide, List<BlockPos3> cells,
                      int[] faceMask, String pipeId, long litersPerTick, int hops, boolean sharesTrunk) {
        this.sourcePos = sourcePos;
        this.sourceSide = sourceSide;
        this.sinkPos = sinkPos;
        this.sinkSide = sinkSide;
        this.cells = Collections.unmodifiableList(new ArrayList<>(cells));
        this.faceMask = faceMask == null ? new int[0] : faceMask.clone();
        this.pipeId = pipeId;
        this.litersPerTick = litersPerTick;
        this.hops = hops;
        this.sharesTrunk = sharesTrunk;
    }

    public boolean covers(BlockPos3 pos) {
        return cells.contains(pos);
    }

    @Override
    public String toString() {
        return "SteamRoute{" + sourcePos + " -> " + sinkPos + " " + pipeId + " " + litersPerTick + "L/t hops=" + hops
                + (sharesTrunk ? " shared" : "") + "}";
    }
}
