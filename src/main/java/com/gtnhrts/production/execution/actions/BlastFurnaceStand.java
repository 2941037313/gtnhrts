package com.gtnhrts.production.execution.actions;

import com.gtnhrts.world.BlockPos3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

/** 按实际触距和遮挡挑出能兼顾投料的站位。优先覆盖更多仓口，再选离最远仓口更近的位置。 */
final class BlastFurnaceStand {
    private BlastFurnaceStand() {}

    private record View(BlockPos3 stand, int visible, double farthest) {}

    static List<BlockPos3> shared(BlockPos3 target, List<BlockPos3> stands, List<BlockPos3> ports,
                                  List<BlockPos3> inputs, Function<BlockPos3, Predicate<BlockPos3>> viewFrom) {
        var row = ports.stream().filter(p -> p.y == target.y).toList();
        if (row.size() < 2 || !row.contains(target)) return List.of();
        var views = new ArrayList<View>();
        for (var stand : stands) {
            // 楼梯平台与仓口齐平时，眼睛已经高出仓口，可以从上方操作。
            if (stand.y < target.y) continue;
            var reachable = viewFrom.apply(stand);
            if (reachable == null || !reachable.test(target)) continue;
            int count = 1;
            boolean seesInput = inputs.contains(target);
            double farthest = stand.distSq(target);
            for (var port : row) {
                if (port.equals(target) || !reachable.test(port)) continue;
                count++;
                seesInput |= inputs.contains(port);
                farthest = Math.max(farthest, stand.distSq(port));
            }
            if (count > 1 && seesInput) views.add(new View(stand, count, farthest));
        }
        views.sort(Comparator.comparingInt(View::visible).reversed().thenComparingDouble(View::farthest));
        return views.stream().map(View::stand).toList();
    }
}
