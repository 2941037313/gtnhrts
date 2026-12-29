package com.rtsforeman.legacy.production.execution.actions;

import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/** 客户端没有 LP 路由表。只接受从目标抽屉可沿双向连接核实的、已完整加载的普通管网。 */
final class RequestTableNetwork {
    private RequestTableNetwork() {}

    enum Kind { PIPE, PROVIDER, TABLE, DRAWER, POWER }
    record Node(Kind kind, int sides) {
        boolean connected(ForgeDirection side) {
            return (sides & side.flag) != 0;
        }
    }

    static Kind pipeKind(String name) {
        return switch (name) {
            case "logisticspipes.pipes.PipeBlockRequestTable" -> Kind.TABLE;
            case "logisticspipes.pipes.PipeItemsProviderLogistics",
                 "logisticspipes.pipes.PipeItemsProviderLogisticsMk2",
                 "logisticspipes.pipes.PipeLogisticsChassiMk1", "logisticspipes.pipes.PipeLogisticsChassiMk2",
                 "logisticspipes.pipes.PipeLogisticsChassiMk3", "logisticspipes.pipes.PipeLogisticsChassiMk4",
                 "logisticspipes.pipes.PipeLogisticsChassiMk5" -> Kind.PROVIDER;
            case "logisticspipes.pipes.unrouted.PipeItemsBasicTransport",
                 "logisticspipes.pipes.PipeItemsBasicLogistics",
                 "logisticspipes.pipes.PipeItemsRequestLogistics",
                 "logisticspipes.pipes.PipeItemsRequestLogisticsMk2" -> Kind.PIPE;
            // 远程桥、主动合成和未知管道可能从不可见库存取料。
            default -> null;
        };
    }

    static BlockPos3 nearest(BlockPos3 source, BlockPos3 required, double x, double y, double z,
                             Function<BlockPos3, Node> lookup, Predicate<BlockPos3> readable) {
        Node drawer = lookup.apply(source);
        if (drawer == null || drawer.kind != Kind.DRAWER || !readable.test(source)) return null;
        BlockPos3 best = null;
        double distance = Double.POSITIVE_INFINITY;
        for (ForgeDirection side : ForgeDirection.VALID_DIRECTIONS) {
            BlockPos3 start = offset(source, side);
            Node pipe = lookup.apply(start);
            if (pipe == null || pipe.kind != Kind.PROVIDER || !pipe.connected(side.getOpposite())) continue;
            for (BlockPos3 table : inspect(start, lookup, readable)) {
                if (required != null && !required.equals(table)) continue;
                double d = table.distSq(x, y, z);
                if (d < distance) {
                    best = table;
                    distance = d;
                }
            }
        }
        return best;
    }

    private static Set<BlockPos3> inspect(BlockPos3 start, Function<BlockPos3, Node> lookup,
                                          Predicate<BlockPos3> readable) {
        Set<BlockPos3> visited = new HashSet<>();
        ArrayDeque<BlockPos3> queue = new ArrayDeque<>();
        Set<BlockPos3> tables = new HashSet<>();
        queue.add(start);
        visited.add(start);
        while (!queue.isEmpty()) {
            if (visited.size() > 2048) return Set.of();
            BlockPos3 pos = queue.removeFirst();
            Node node = lookup.apply(pos);
            if (node == null) return Set.of();
            if (node.kind == Kind.TABLE && readable.test(pos)) tables.add(pos);
            for (ForgeDirection side : ForgeDirection.VALID_DIRECTIONS) {
                if (!node.connected(side)) continue;
                BlockPos3 adjacent = offset(pos, side);
                Node other = lookup.apply(adjacent);
                if (other == null) return Set.of();
                if (other.kind == Kind.POWER) continue;
                if (other.kind == Kind.DRAWER) {
                    // LP 可任选供货端，不能只校验最初索引到的那个抽屉。
                    if (!readable.test(adjacent)) return Set.of();
                    continue;
                }
                if (!other.connected(side.getOpposite())) return Set.of();
                if (visited.add(adjacent)) queue.addLast(adjacent);
            }
        }
        return tables;
    }

    private static BlockPos3 offset(BlockPos3 p, ForgeDirection side) {
        return p.offset(side.offsetX, side.offsetY, side.offsetZ);
    }
}
