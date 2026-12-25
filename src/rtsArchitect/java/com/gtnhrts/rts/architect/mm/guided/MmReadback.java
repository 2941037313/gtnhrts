package com.gtnhrts.rts.architect.mm.guided;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.BlockIdentity;
import com.gtnhrts.rts.api.build.BuildPlan;
import com.gtnhrts.rts.api.build.BuildStep;
import com.gtnhrts.rts.api.build.BuildWorldView;
import com.gtnhrts.rts.api.build.MmState;
import com.gtnhrts.rts.api.build.PlacementCell;
import com.gtnhrts.rts.api.core.CancelToken;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;

/**
 * Per-target world read-back plus observed MM evidence. UNLOADED/UNREADABLE are explicit unknown
 * evidence and are never converted to air or to a matched cell. This type has no write methods.
 */
public record MmReadback(String planId, String planHash, long worldRevision, long observedAtTick,
        MmState mmState, List<CellReading> cells, boolean interrupted, String interruptionDetail, String evidence) {
    public enum Status { MATCHED, MISMATCHED, UNREADABLE, UNLOADED }
    public record CellReading(GridPos pos, Status status, String blockId, int meta, Map<String,String> config) {
        public CellReading {
            Objects.requireNonNull(pos); Objects.requireNonNull(status);
            config = config == null ? Map.of() : Map.copyOf(config);
        }
        public boolean readable() { return status==Status.MATCHED || status==Status.MISMATCHED; }
        public boolean matched() { return status==Status.MATCHED; }
    }
    @FunctionalInterface public interface ConfigReader { Optional<Map<String,String>> configAt(GridPos pos); }
    public MmReadback {
        Objects.requireNonNull(planId); Objects.requireNonNull(planHash); Objects.requireNonNull(mmState);
        cells = List.copyOf(Objects.requireNonNull(cells)); interruptionDetail = interruptionDetail == null ? "" : interruptionDetail;
        evidence = evidence == null ? "" : evidence;
        if (worldRevision < 0 || observedAtTick < 0) throw new IllegalArgumentException("negative revision/tick");
    }
    public static MmReadback capture(BuildPlan plan, BuildWorldView world, MmState mmState, long observedAtTick, ConfigReader configReader) {
        return capture(plan,world,mmState,observedAtTick,configReader,CancelToken.none());
    }
    /** Long read-backs observe cancellation at every target cell; a cancelled read never yields partial evidence. */
    public static MmReadback capture(BuildPlan plan, BuildWorldView world, MmState mmState, long observedAtTick, ConfigReader configReader, CancelToken token) {
        Objects.requireNonNull(plan); Objects.requireNonNull(world); Objects.requireNonNull(mmState);
        CancelToken cancel=token==null?CancelToken.none():token;
        if (observedAtTick < 0) throw new IllegalArgumentException("observedAtTick must be >= 0");
        long revision = world.revision();
        Comparator<GridPos> order = Comparator.comparingInt(GridPos::x).thenComparingInt(GridPos::y).thenComparingInt(GridPos::z);
        LinkedHashMap<GridPos,PlacementCell> expected = new LinkedHashMap<>();
        for (BuildStep step:plan.steps()) for (PlacementCell cell:step.cells()) expected.put(cell.target(),cell);
        List<GridPos> positions = new ArrayList<>(expected.keySet()); positions.sort(order);
        List<CellReading> readings = new ArrayList<>();
        for (GridPos pos:positions) {
            if(cancel.isCancelled())throw new CancellationException("MM readback cancelled");
            PlacementCell want=expected.get(pos); boolean loaded=false;
            try { loaded=world.chunkLoaded(pos); } catch (RuntimeException ignored) { loaded=false; }
            if (!loaded) { readings.add(new CellReading(pos,Status.UNLOADED,null,0,Map.of())); continue; }
            BlockIdentity actual=null;
            try { actual=world.blockAt(pos); } catch (RuntimeException ignored) { actual=null; }
            if (actual==null) { readings.add(new CellReading(pos,Status.UNREADABLE,null,0,Map.of())); continue; }
            Optional<Map<String,String>> cfg;
            try { cfg=configReader==null?Optional.empty():configReader.configAt(pos); } catch (RuntimeException ignored) { cfg=Optional.empty(); }
            if (cfg==null || cfg.isEmpty() || cfg.get()==null) { readings.add(new CellReading(pos,Status.UNREADABLE,actual.blockId(),actual.meta(),Map.of())); continue; }
            Map<String,String> config=Map.copyOf(cfg.get());
            boolean match=actual.blockId().equals(want.expectedBlockId()) && actual.meta()==want.expectedMeta()
                    && config.equals(want.expectedConfig());
            readings.add(new CellReading(pos,match?Status.MATCHED:Status.MISMATCHED,actual.blockId(),actual.meta(),config));
        }
        long matched=readings.stream().filter(CellReading::matched).count();
        String evidence="readback plan="+plan.planId()+";planHash="+plan.planHash()+";worldRevision="+revision
                +";tick="+observedAtTick+";matched="+matched+";targets="+readings.size()+";mmDetected="+mmState.detected()
                +";mod="+mmState.modVersion()+";source="+mmState.source();
        return new MmReadback(plan.planId(),plan.planHash(),revision,observedAtTick,mmState,readings,false,"",evidence);
    }
    public MmReadback withInterrupted(String detail) {
        return new MmReadback(planId,planHash,worldRevision,observedAtTick,mmState,cells,true,detail == null ? "" : detail,evidence);
    }
}
