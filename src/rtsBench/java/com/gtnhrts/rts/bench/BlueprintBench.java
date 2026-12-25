package com.gtnhrts.rts.bench;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.archcore.blueprint.diff.*;
import com.gtnhrts.rts.archcore.blueprint.model.*;
import com.gtnhrts.rts.archcore.blueprint.transform.*;
import java.util.*;

/** B5 real P080 transform + P081 site diff on a fixed 10,000-cell blueprint. */
public final class BlueprintBench {
    private BlueprintBench() { }
    private static Blueprint fixture() {
        BlueprintBuilder b = BlueprintModel.builder().name("rts-bench-grid").sourceName("rts-bench")
                .format(BlueprintFormat.R2_JSON).formatVersion(1).sourceHash("sha256:" + "e".repeat(64))
                .size(100, 10, 10).anchor(new BlueprintAnchor(new Pivot(new GridPos(0, 0, 0)), Optional.empty()));
        for (int x = 0; x < 100; x++)
            for (int y = 0; y < 10; y++)
                for (int z = 0; z < 10; z++)
                    b.cell(new BlueprintCell(new GridPos(x, y, z), "bench:cell", 0, Map.of(), Map.of(), Map.of(), List.of()));
        Blueprint built = b.build();
        if (!built.issues().isEmpty() && !BlueprintModel.isValid(built))
            throw new AssertionError("B5 fixture invalid: " + built.issues());
        return built;
    }
    public static BenchmarkResult b5(int warmup, int measure, String env) {
        Blueprint blueprint = fixture();
        Transform rotateMirror = new Transform(Face.EAST, Face.UP, 1);
        WorldSiteView site = new WorldSiteView() {
            @Override public int dimension() { return 0; }
            @Override public long revision() { return 1L; }
            @Override public Optional<SiteCell> read(GridPos pos) { return Optional.of(SiteCell.emptyAir()); }
        };
        ProtectionPolicy allow = (pos, action, rev) -> new ProtectionVerdict(ProtectionDecision.ALLOW,
                ProtectionSource.PASSIVE, "bench-allow");
        AtomicBox checksum = new AtomicBox();
        Runnable workload = () -> {
            TransformedBlueprint transformed = BlueprintTransformer.transform(blueprint, rotateMirror,
                    TransformOptions.allowMirror());
            if (!transformed.valid()) throw new AssertionError("B5 transform invalid: " + transformed.issues());
            BlueprintDiff diff = BlueprintDiffer.diff(blueprint, TransformMath.identity(), new GridPos(0, 0, 0),
                    ArraySpecValidator.single(), site, allow, OccupancyView.none(), DiffPolicy.standard());
            if (diff.summary().total() <= 0)
                throw new AssertionError("B5 diff summary empty: " + diff.summary());
            checksum.value = transformed.cells().size() * 31 + diff.summary().total();
            if (checksum.value == 0) throw new AssertionError("B5 empty checksum");
        };
        return BenchmarkResult.measure(BenchmarkScenario.B5, warmup, measure, 10_000L, 0L,
                "real P080 BlueprintTransformer rotate+mirror and P081 BlueprintDiffer against empty-air site; 100x10x10=10,000 cells; single array only, 50k/array expansion not default; memory coarse", workload, workload);
    }
    private static final class AtomicBox { long value; }
}
