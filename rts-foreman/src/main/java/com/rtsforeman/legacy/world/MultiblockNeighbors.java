package com.rtsforeman.legacy.world;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 只在控制器没有同步完整的仓室清单时使用。每次扫描只读取一次邻机的绑定和朝向。 */
final class MultiblockNeighbors {
    private final List<Neighbor> controllers = new ArrayList<>();
    private final Set<BlockPos3> boundPorts = new HashSet<>();

    enum BlastFrame { NOT_BLAST_FURNACE, INCOMPLETE, VERIFIED }

    private record Neighbor(BlockPos3 pos, int[] bounds, boolean blastFurnace, String type, Set<BlockPos3> ports) {}

    void add(BlockPos3 pos, int[] bounds, Set<BlockPos3> ports, boolean blastFurnace) {
        add(pos, bounds, ports, blastFurnace, "");
    }

    void add(BlockPos3 pos, int[] bounds, Set<BlockPos3> ports, boolean blastFurnace, String type) {
        controllers.add(new Neighbor(pos, bounds, blastFurnace, type, ports));
        boundPorts.addAll(ports);
    }

    /** 只接受同型、同层、相邻两面重合的仓。默认的大范围搜索框不代表机壳。 */
    boolean sharedWall(BlockPos3 self, int[] own, String type, BlockPos3 port) {
        boolean shared = false;
        for (var neighbor : controllers) {
            int[] other = neighbor.bounds;
            boolean inside = other != null && other.length == 6
                    && GtMachineInspector.MultiblockEnvelopePolicy.isWithinEnvelope(other, port.x, port.y, port.z);
            if (inside && type.equals(neighbor.type) && self.y == neighbor.pos.y
                    && ((own[0] == other[1] && port.x == own[0]) || (own[1] == other[0] && port.x == own[1])
                    || (own[4] == other[5] && port.z == own[4]) || (own[5] == other[4] && port.z == own[5]))) {
                shared = true;
            } else if (neighbor.ports.contains(port)) {
                return false;
            }
        }
        return shared;
    }

    boolean bound(BlockPos3 port) { return boundPorts.contains(port); }

    boolean hasBlastFurnace() {
        for (Neighbor neighbor : controllers) if (neighbor.blastFurnace) return true;
        return false;
    }

    boolean conflicts(BlockPos3 self, BlockPos3 port, boolean transfersItemsOrFluids, BlastFrame frame) {
        // 已知绑定比控制器距离更可靠，也适用于超出估算轮廓的大型结构。
        if (boundPorts.contains(port)) return true;
        double ownDistance = port.distSq(self);
        for (Neighbor neighbor : controllers) {
            if (!GtMachineInspector.MultiblockEnvelopePolicy.isWithinEnvelope(
                    neighbor.bounds, port.x, port.y, port.z)) continue;
            // 已核实的工业高炉能使用本炉结构上的共用仓室，控制器的远近不决定归属。
            // 炉体未同步完整时不猜共墙接口。其他机型、能源仓和维护仓沿用原有判定。
            if (transfersItemsOrFluids && neighbor.blastFurnace && frame != BlastFrame.NOT_BLAST_FURNACE) {
                if (frame == BlastFrame.INCOMPLETE) return true;
                continue;
            }
            double otherDistance = port.distSq(neighbor.pos);
            if (otherDistance < ownDistance || (transfersItemsOrFluids && otherDistance == ownDistance)) return true;
        }
        return false;
    }
}
