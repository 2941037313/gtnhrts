package com.gtnhrts.rts.addons.exploration.scan;

import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import com.gtnhrts.rts.api.exploration.OreEvidence;
import com.gtnhrts.rts.api.exploration.ScanRequest;
import com.gtnhrts.rts.api.exploration.ScanResult;
import com.gtnhrts.rts.api.exploration.ScanScope;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * Bounded read-only scan over an already captured world snapshot. No live world query, chunk
 * load/generation, seed input, persistence or background work occurs here. The caller decides
 * which block ids/tags are ore and persists the returned result through {@code SurveyStore}.
 */
public final class WorldOreScanner {

    private static final String TAG_UNLOADED = "rts:unloaded";
    private static final String TAG_READ_FAILED = "rts:read-failed";
    private final Predicate<BlockView> oreMatcher;

    public WorldOreScanner(Predicate<BlockView> oreMatcher) {
        this.oreMatcher = Objects.requireNonNull(oreMatcher, "oreMatcher");
    }

    public ScanResult scan(WorldSnapshot snapshot, ScanRequest request) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(request, "request");
        if (snapshot.dimension() != request.dimension()) {
            throw new IllegalArgumentException("snapshot dimension does not match the scan request");
        }
        Map<BlockPos, BlockView> byPosition = new HashMap<>();
        for (BlockView block : snapshot.blocks()) {
            if (block != null) {
                byPosition.putIfAbsent(block.pos(), block);
            }
        }
        ChunkActivityGate gate = new ChunkActivityGate(snapshot);
        ScanScope box = request.box();
        List<OreEvidence> hits = new ArrayList<>();
        TreeSet<String> diagnostics = new TreeSet<>();
        int considered = 0;
        int scanned = 0;
        int skipped = 0;
        int unloaded = 0;
        boolean budgetExhausted = false;
        scanLoop:
        for (long x = box.minX(); x <= box.maxX(); x++) {
            for (long y = box.minY(); y <= box.maxY(); y++) {
                for (long z = box.minZ(); z <= box.maxZ(); z++) {
                    if (considered >= request.maxBlocks()) {
                        budgetExhausted = true;
                        break scanLoop;
                    }
                    considered++;
                    BlockPos pos = new BlockPos((int) x, (int) y, (int) z);
                    if (!gate.isLoadedAt(pos)) {
                        unloaded++;
                        continue;
                    }
                    BlockView block = byPosition.get(pos);
                    if (block == null || !block.loaded()) {
                        unloaded++;
                        continue;
                    }
                    if (!readable(block)) {
                        skipped++;
                        continue;
                    }
                    boolean ore;
                    try {
                        ore = oreMatcher.test(block);
                    } catch (RuntimeException rejected) {
                        skipped++;
                        continue;
                    }
                    scanned++;
                    if (ore) {
                        hits.add(new OreEvidence(scanEvidenceId(snapshot, pos), null, snapshot.dimension(), pos,
                                block.blockId(), EvidenceGrade.MEASURED, Confidence.OBSERVED, 1,
                                snapshot.tick(), snapshot.revision(), block.observation().source(), null));
                    }
                }
            }
        }
        if (budgetExhausted) {
            diagnostics.add(ScanResult.DIAG_BUDGET_EXHAUSTED);
        }
        if (unloaded > 0) {
            diagnostics.add(ScanResult.DIAG_UNLOADED_SKIPPED);
        }
        if (skipped > 0) {
            diagnostics.add(ScanResult.DIAG_LOADED_UNREADABLE);
        }
        boolean complete = !budgetExhausted && skipped == 0 && unloaded == 0;
        return new ScanResult(ScopeKey.of(request.scope()).value(), request.dimension(), box, snapshot.tick(),
                snapshot.revision(), request.maxBlocks(), considered, scanned, skipped, unloaded,
                budgetExhausted, complete, hits, List.copyOf(diagnostics));
    }

    private static boolean readable(BlockView block) {
        return block.loaded() && !block.blockId().isEmpty() && !block.blockId().trim().isEmpty()
                && !block.tags().contains(TAG_UNLOADED) && !block.tags().contains(TAG_READ_FAILED);
    }

    private static String scanEvidenceId(WorldSnapshot snapshot, BlockPos pos) {
        return "scan:d" + snapshot.dimension() + ":" + pos.x() + ":" + pos.y() + ":" + pos.z()
                + ":r" + snapshot.revision() + ":t" + snapshot.tick();
    }
}
