package com.gtnhrts.rts.automation.world;

import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;

/** Main-thread implementation of {@link WorldQuery}; read-only, stateless except for the shared revision tracker. */
public final class WorldQueryImpl implements WorldQuery {

    private final WorldReadSource source;
    private final WorldRevisionTracker tracker;
    private final WorldQueryPolicy policy;
    private final List<MachineClassifier> classifiers;
    private final WorldSnapshotAssembler assembler;
    private final LongSupplier tickSource;

    public WorldQueryImpl(WorldReadSource source, WorldRevisionTracker tracker,
            WorldQueryPolicy policy, List<MachineClassifier> classifiers,
            DiagnosticSink diagnostics, LongSupplier tickSource) {
        this.source = Objects.requireNonNull(source, "source");
        this.tracker = Objects.requireNonNull(tracker, "tracker");
        this.policy = Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(classifiers, "classifiers");
        List<MachineClassifier> copy = new ArrayList<>();
        for (MachineClassifier classifier : classifiers) {
            copy.add(Objects.requireNonNull(classifier, "classifier"));
        }
        this.classifiers = List.copyOf(copy);
        this.assembler = new WorldSnapshotAssembler(diagnostics);
        this.tickSource = Objects.requireNonNull(tickSource, "tickSource");
    }

    /** Convenience constructor for callers that do not need machine classification; tick defaults to 0. */
    public WorldQueryImpl(WorldReadSource source, WorldRevisionTracker tracker,
            WorldQueryPolicy policy, DiagnosticSink diagnostics) {
        this(source, tracker, policy, List.of(), diagnostics, () -> 0L);
    }

    /** Convenience constructor using the deterministic zero tick; classifiers are still applied. */
    public WorldQueryImpl(WorldReadSource source, WorldRevisionTracker tracker,
            WorldQueryPolicy policy, List<MachineClassifier> classifiers, DiagnosticSink diagnostics) {
        this(source, tracker, policy, classifiers, diagnostics, () -> 0L);
    }

    @Override
    public WorldSnapshot snapshot(ViewScope scope) {
        return assembler.snapshot(source, scope, policy, classifiers, tracker, tickSource.getAsLong());
    }

    @Override
    public long revision() {
        return tracker.current();
    }
}
