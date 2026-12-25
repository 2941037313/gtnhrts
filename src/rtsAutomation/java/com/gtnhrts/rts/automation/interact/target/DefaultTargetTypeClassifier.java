package com.gtnhrts.rts.automation.interact.target;

import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.MachineView;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.Optional;

/** MachineView.machineId first, then loaded non-air BlockView.blockId; never inventories contents. */
public final class DefaultTargetTypeClassifier implements TargetTypeClassifier {
    @Override
    public Optional<String> expectedType(WorldSnapshot view, BlockPos target) {
        if (view == null || target == null) return Optional.empty();
        try {
            for (MachineView machine : view.machines()) {
                if (machine.pos().dimension() == view.dimension() && machine.pos().pos().equals(target)
                        && !machine.machineId().isEmpty()) {
                    return Optional.of(machine.machineId());
                }
            }
            for (BlockView block : view.blocks()) {
                if (!block.pos().equals(target)) continue;
                if (!block.loaded() || block.blockId().isEmpty() || block.tags().contains("rts:air")) {
                    return Optional.empty();
                }
                return Optional.of(block.blockId());
            }
            return Optional.empty();
        } catch (RuntimeException unavailable) {
            return Optional.empty();
        }
    }
}
