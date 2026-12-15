package com.gtnhrts.building.projection;

import com.gtnhrts.world.BlockPos3;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

/** Only explicit RTS settings. Never copy inventories, covers, ownership or arbitrary tile data. */
public final class BlueprintSetup {
    public final int circuit;
    public final boolean fluids, items;
    public final List<ForgeDirection> sides;
    private final List<GhostProjection> neighbors = new ArrayList<>();

    public BlueprintSetup(int circuit, boolean fluids, boolean items) {
        this.circuit = circuit;
        this.fluids = fluids;
        this.items = items;
        this.sides = Collections.emptyList();
    }

    public BlueprintSetup(List<ForgeDirection> sides) {
        this.circuit = -1;
        this.fluids = this.items = false;
        this.sides = Collections.unmodifiableList(new ArrayList<>(sides));
    }

    public boolean bind(BlockPos3 pos, Map<BlockPos3, GhostProjection> batch) {
        for (ForgeDirection d : sides) {
            GhostProjection other = batch.get(new BlockPos3(pos.x + d.offsetX, pos.y + d.offsetY, pos.z + d.offsetZ));
            if (other == null || !"gregtech:gt.blockmachines".equals(other.itemKey.registryId)) return false;
            neighbors.add(other);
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
