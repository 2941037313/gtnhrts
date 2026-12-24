package com.gtnhrts.rts.automation.world.fakes;

import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.automation.world.MachineClassifier;
import com.gtnhrts.rts.automation.world.MachineObservation;
import com.gtnhrts.rts.automation.world.RawBlock;
import com.gtnhrts.rts.automation.world.RawTile;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Position-keyed machine classifier double with call capture and injected failures. */
public final class FakeMachineClassifier implements MachineClassifier {

    private final Map<BlockPos, MachineObservation> observations = new LinkedHashMap<>();
    private final List<BlockPos> failing = new ArrayList<>();
    private final List<BlockPos> calls = new ArrayList<>();
    private final List<Long> ticks = new ArrayList<>();

    public FakeMachineClassifier put(int x, int y, int z, MachineObservation observation) {
        observations.put(new BlockPos(x, y, z), observation);
        return this;
    }

    public FakeMachineClassifier failAt(int x, int y, int z) {
        failing.add(new BlockPos(x, y, z));
        return this;
    }

    public FakeMachineClassifier clearFailures() {
        failing.clear();
        return this;
    }

    public List<BlockPos> calls() {
        return List.copyOf(calls);
    }

    public List<Long> ticks() {
        return List.copyOf(ticks);
    }

    @Override
    public Optional<MachineObservation> classify(RawBlock block, RawTile tile, long tick) {
        calls.add(tile.pos());
        ticks.add(tick);
        if (failing.contains(tile.pos())) {
            throw new IllegalStateException("injected classifier failure");
        }
        return Optional.ofNullable(observations.get(tile.pos()));
    }
}
