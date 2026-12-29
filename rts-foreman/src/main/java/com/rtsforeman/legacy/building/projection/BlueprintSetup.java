package com.rtsforeman.legacy.building.projection;

import com.rtsforeman.legacy.world.BlockPos3;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

/** 施工时允许回放的设置。库存、电量、所有者和任意机器 NBT 均不写回世界。 */
public final class BlueprintSetup {
    public final int circuit;
    public final boolean fluids, items;
    public final Boolean working, muffled;
    public final ForgeDirection outputFacing;
    public final List<ForgeDirection> sides;
    /** 流体管禁入面的掩码。-1 代表旧蓝图或非流体管，不干预输入设置。 */
    public final int disabledInputs;
    public final List<BlueprintCover> covers;
    private final List<GhostProjection> neighbors = new ArrayList<>();

    public BlueprintSetup(int circuit, boolean fluids, boolean items, Boolean working, Boolean muffled,
                          ForgeDirection outputFacing, List<ForgeDirection> sides, List<BlueprintCover> covers) {
        this(circuit, fluids, items, working, muffled, outputFacing, sides, covers, -1);
    }

    public BlueprintSetup(int circuit, boolean fluids, boolean items, Boolean working, Boolean muffled,
                          ForgeDirection outputFacing, List<ForgeDirection> sides, List<BlueprintCover> covers,
                          int disabledInputs) {
        this.circuit = circuit;
        this.fluids = fluids;
        this.items = items;
        this.working = working;
        this.muffled = muffled;
        this.outputFacing = outputFacing;
        this.sides = Collections.unmodifiableList(new ArrayList<>(sides));
        this.disabledInputs = disabledInputs;
        this.covers = Collections.unmodifiableList(new ArrayList<>(covers));
    }

    // 同一坐标的重复投影只能复用相同的施工单，不能静默丢掉新过滤规则。
    public static boolean sameSettings(BlueprintSetup a, BlueprintSetup b) {
        if (a == b) return true;
        if (a == null || b == null || a.circuit != b.circuit || a.items != b.items || a.fluids != b.fluids
                || !java.util.Objects.equals(a.working, b.working) || !java.util.Objects.equals(a.muffled, b.muffled)
                || a.outputFacing != b.outputFacing || a.disabledInputs != b.disabledInputs
                || !a.sides.equals(b.sides) || a.covers.size() != b.covers.size()) {
            return false;
        }
        for (BlueprintCover cover : a.covers) {
            if (b.covers.stream().noneMatch(c -> c.side == cover.side && c.matches(cover.stack)
                    && c.config.equals(cover.config))) return false;
        }
        return true;
    }

    public boolean bind(BlockPos3 pos, Map<BlockPos3, GhostProjection> batch) {
        for (ForgeDirection d : sides) {
            GhostProjection other = batch.get(new BlockPos3(pos.x + d.offsetX, pos.y + d.offsetY, pos.z + d.offsetZ));
            if (other == null) return false;
            neighbors.add(other);
        }
        // 机械臂等设置依赖邻接库存的槽位数量，先放好同一蓝图里的邻居。
        for (BlueprintCover c : covers) {
            ForgeDirection d = c.side;
            GhostProjection other = batch.get(new BlockPos3(pos.x + d.offsetX, pos.y + d.offsetY, pos.z + d.offsetZ));
            if (other != null && !neighbors.contains(other)) neighbors.add(other);
        }
        return true;
    }

    public boolean ready(World world) {
        for (GhostProjection other : neighbors) {
            if (!ProjectionManager.matchesWorldBlock(world, other.pos, other.prototype)) return false;
        }
        return true;
    }
}
