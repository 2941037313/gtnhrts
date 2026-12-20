package com.gtnhrts.world;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 只在控制器没有同步完整的仓室清单时使用。每次扫描只读取一次邻机的绑定和朝向。 */
final class MultiblockNeighbors {
    private final List<Neighbor> controllers = new ArrayList<>();
    private final Set<BlockPos3> boundPorts = new HashSet<>();

    private record Neighbor(BlockPos3 pos, int[] bounds) {}

    void add(BlockPos3 pos, int[] bounds, Set<BlockPos3> ports) {
        controllers.add(new Neighbor(pos, bounds));
        boundPorts.addAll(ports);
    }

    boolean bound(BlockPos3 port) { return boundPorts.contains(port); }

    boolean conflicts(BlockPos3 self, BlockPos3 port, boolean transfersItemsOrFluids) {
        // 已知绑定比控制器距离更可靠，也适用于超出估算轮廓的大型结构。
        if (boundPorts.contains(port)) return true;
        double ownDistance = port.distSq(self);
        for (Neighbor neighbor : controllers) {
            if (!GtMachineInspector.MultiblockEnvelopePolicy.isWithinEnvelope(
                    neighbor.bounds, port.x, port.y, port.z)) continue;
            double otherDistance = port.distSq(neighbor.pos);
            // 两侧都可能投料的共享边界不能猜。能源仓和维护仓沿用原有的距离判定。
            if (otherDistance < ownDistance || (transfersItemsOrFluids && otherDistance == ownDistance)) return true;
        }
        return false;
    }
}
