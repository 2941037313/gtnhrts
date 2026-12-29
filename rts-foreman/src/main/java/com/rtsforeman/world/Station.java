package com.rtsforeman.world;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * rtsforeman 自己的站点描述：gtnhrts {@code WorldStation} 里账本/遥测/适配桥真正用到的那部分字段。
 *
 * <p>2026-12-24 P1a：先是"字段子集 + 原生对象引用"的过渡形态（{@link #nativeStation} 指向产生它的 gtnhrts
 * WorldStation，注入 gtnhrts 注册表 / 权限检查时原样放回）；P1b 自有识别器上线后该字段为 null；P2 拆桥后
 * 连同引用一起删除。</p>
 */
public final class Station {

    /** 玩家随身携带并已绑定的 AE2 无线终端虚拟工作站坐标（零寻路距离）。 */
    public static final BlockPos3 AE2_WIRELESS_POS = new BlockPos3(0, -1000, 0);
    /** 虚拟随身/穿戴背包所使用的哨兵 Y 坐标。 */
    public static final int VIRTUAL_BACKPACK_Y = -1100;

    public final BlockPos3 pos;
    public final StationType type;
    public final String machineId;
    public final String displayName;
    public final int tier;
    public final int metaTileId;
    public final int configuredCircuit;
    public final int heatCapacity;
    public final boolean insideCleanroom;
    public final boolean underpowered;
    public final List<BlockPos3> inputBuses;
    public final List<BlockPos3> outputBuses;
    public final List<BlockPos3> inputHatches;
    public final List<BlockPos3> outputHatches;
    /**
     * P1a 过渡：产生这个 Station 的 gtnhrts WorldStation 对象（不序列化、不参与 equals，可不填）。
     * 只有 {@code com.rtsforeman.compat.gtnhrts} 会把它 cast 回 gtnhrts 类型。
     */
    public final transient Object nativeStation;

    public Station(BlockPos3 pos, StationType type, String machineId, String displayName, int tier,
                   int metaTileId, int configuredCircuit, int heatCapacity, boolean insideCleanroom,
                   boolean underpowered, List<BlockPos3> inputBuses, List<BlockPos3> outputBuses,
                   List<BlockPos3> inputHatches, List<BlockPos3> outputHatches, Object nativeStation) {
        this.pos = pos;
        this.type = type;
        this.machineId = machineId == null ? "" : machineId;
        this.displayName = displayName == null ? machineId : displayName;
        this.tier = tier;
        this.metaTileId = metaTileId;
        this.configuredCircuit = configuredCircuit;
        this.heatCapacity = Math.max(0, heatCapacity);
        this.insideCleanroom = insideCleanroom;
        this.underpowered = underpowered;
        this.inputBuses = inputBuses == null ? Collections.<BlockPos3>emptyList()
                : Collections.unmodifiableList(new ArrayList<BlockPos3>(inputBuses));
        this.outputBuses = outputBuses == null ? Collections.<BlockPos3>emptyList()
                : Collections.unmodifiableList(new ArrayList<BlockPos3>(outputBuses));
        this.inputHatches = inputHatches == null ? Collections.<BlockPos3>emptyList()
                : Collections.unmodifiableList(new ArrayList<BlockPos3>(inputHatches));
        this.outputHatches = outputHatches == null ? Collections.<BlockPos3>emptyList()
                : Collections.unmodifiableList(new ArrayList<BlockPos3>(outputHatches));
        this.nativeStation = nativeStation;
    }

    /** 简化构造：underpowered=false、buses 空、nativeStation=null（P1b 自有识别器 / 桥里构造占位时用）。 */
    public Station(BlockPos3 pos, StationType type, String machineId, String displayName,
                   int tier, int metaTileId, int configuredCircuit) {
        this(pos, type, machineId, displayName, tier, metaTileId, configuredCircuit,
                0, false, false,
                Collections.<BlockPos3>emptyList(), Collections.<BlockPos3>emptyList(),
                Collections.<BlockPos3>emptyList(), Collections.<BlockPos3>emptyList(), null);
    }

    public boolean isUnderpowered() {
        return underpowered;
    }

    /** 随身/穿戴的零走位虚拟存储坐标（AE2 无线终端 y=-1000；随身/穿戴背包 y=-1100）。 */
    public static boolean isZeroWalkVirtualStorage(BlockPos3 pos) {
        return AE2_WIRELESS_POS.equals(pos) || (pos != null && pos.y == VIRTUAL_BACKPACK_Y);
    }

    public static Station storage(BlockPos3 pos, String name) {
        return new Station(pos, StationType.STORAGE, "storage", name, 0, -1, -1, 0, false, false,
                Collections.<BlockPos3>emptyList(), Collections.<BlockPos3>emptyList(),
                Collections.<BlockPos3>emptyList(), Collections.<BlockPos3>emptyList(), null);
    }
}
