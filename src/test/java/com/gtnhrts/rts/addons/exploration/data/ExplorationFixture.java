package com.gtnhrts.rts.addons.exploration.data;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.DepositKind;
import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import com.gtnhrts.rts.api.exploration.OreEvidence;
import com.gtnhrts.rts.api.exploration.ScanResult;
import com.gtnhrts.rts.api.exploration.ScanScope;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.core.scope.DataRoot;
import com.gtnhrts.rts.core.store.DataStoreImpl;
import com.gtnhrts.rts.core.store.KindRegistry;
import com.gtnhrts.rts.core.store.NioStoreFileOps;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/** Shared fixture for P117 r2Test DataStore and scan tests; no Minecraft client is started. */
final class ExplorationFixture {

    static final String ORE = "gt:iron_ore";
    static final String OTHER_ORE = "gt:copper_ore";
    static final ScanScope VEIN_BOX = ScanScope.of(0, 10, 0, 3, 13, 3);

    final ScopeId scope = ScopeId.solo("SurveyTestWorld");
    final ScopeId otherScope = ScopeId.solo("OtherSurveyWorld");
    final String scopeKey = ScopeKey.of(scope).value();
    final Clock clock = Clock.fixed(Instant.parse("2026-12-25T02:00:00Z"), ZoneOffset.UTC);
    final List<DiagnosticEvent> diagnostics = new ArrayList<>();
    final DataRoot root;
    final KindRegistry kinds = new KindRegistry();
    final DataStoreImpl store;
    final SurveyStoreImpl survey;

    ExplorationFixture(Path tempDir) {
        this.root = DataRoot.of(tempDir);
        SurveyStoreImpl.registerKind(kinds);
        this.store = new DataStoreImpl(root, kinds, new NioStoreFileOps(), clock, diagnostics::add, "survey-test");
        this.survey = new SurveyStoreImpl(store);
    }

    /** A fresh DataStore/service over the same root, used to prove persistence across instances. */
    SurveyStoreImpl reopen() {
        KindRegistry freshKinds = new KindRegistry();
        SurveyStoreImpl.registerKind(freshKinds);
        DataStoreImpl freshStore = new DataStoreImpl(root, freshKinds, new NioStoreFileOps(), clock,
                diagnostics::add, "survey-reopen");
        return new SurveyStoreImpl(freshStore);
    }

    static Deposit measured(String id, String ore, int samples, long first, long last) {
        return measured(id, ore, samples, first, last, VEIN_BOX);
    }

    static Deposit measured(String id, String ore, int samples, long first, long last, ScanScope bounds) {
        return new Deposit(id, DepositKind.VEIN, 0, bounds, ore, null, EvidenceGrade.MEASURED, samples,
                first, last, "world-snapshot", null, null, null, null, null, null);
    }

    static Deposit inferred(String id, String ore, int samples, long first, long last) {
        return new Deposit(id, DepositKind.VEIN, 0, VEIN_BOX, ore, null, EvidenceGrade.INFERRED, samples,
                first, last, "vein-rule", null, null, null, null, null, null);
    }

    static Deposit predicted(String id, String ore, long first, long last) {
        return predicted(id, ore, 0, VEIN_BOX, first, last);
    }

    static Deposit predicted(String id, String ore, int dimension, ScanScope bounds, long first, long last) {
        return new Deposit(id, DepositKind.VEIN, dimension, bounds, ore, null, EvidenceGrade.PREDICTED, 0,
                first, last, "seed-model:test", null, null, "test-model", "1.0", "model-digest-v1", null);
    }

    static OreEvidence measuredEvidence(String id, String depositId, BlockPos pos, String ore, long tick) {
        return measuredEvidence(0, id, depositId, pos, ore, tick);
    }

    static OreEvidence measuredEvidence(int dimension, String id, String depositId, BlockPos pos, String ore,
            long tick) {
        return new OreEvidence(id, depositId, dimension, pos, ore, EvidenceGrade.MEASURED,
                Confidence.OBSERVED, 1, tick, 7L, "world-snapshot", null);
    }

    static OreEvidence inferredEvidence(String id, String depositId, BlockPos pos, String ore, long tick) {
        return new OreEvidence(id, depositId, 0, pos, ore, EvidenceGrade.INFERRED, Confidence.ESTIMATED,
                1, tick, 7L, "vein-rule", null);
    }

    static OreEvidence depletionEvidence(String id, String depositId, BlockPos pos, String ore, long tick) {
        return new OreEvidence(id, depositId, 0, pos, ore, EvidenceGrade.DEPLETED, Confidence.CONFIRMED,
                0, tick, 8L, "player-recheck", null);
    }

    /** A complete result over VEIN_BOX (64 positions) with no hits. */
    ScanResult completeEmptyScan(long tick, long worldRevision) {
        return new ScanResult(scopeKey, 0, VEIN_BOX, tick, worldRevision, 64, 64, 64, 0, 0,
                false, true, List.of(), List.of());
    }
}
