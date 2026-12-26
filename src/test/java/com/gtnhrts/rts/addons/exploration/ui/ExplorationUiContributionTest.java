package com.gtnhrts.rts.addons.exploration.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.DepositKind;
import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import com.gtnhrts.rts.api.exploration.OreEvidence;
import com.gtnhrts.rts.api.exploration.ScanResult;
import com.gtnhrts.rts.api.exploration.ScanScope;
import com.gtnhrts.rts.api.ui.MapProjection;
import com.gtnhrts.rts.api.ui.OverlayKind;
import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.UiCommand;
import com.gtnhrts.rts.api.ui.UiResult;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** Actual production behavior tests (rtsPureTest cannot see rtsAddons output). */
final class ExplorationUiContributionTest {
    private static final ScopeId SCOPE = ScopeId.solo("ExploreUIWorld");
    private static final String SCOPE_KEY = ScopeKey.of(SCOPE).value();
    private static final ScanScope DEFAULT_BOX = ScanScope.of(0, 64, 0, 15, 64, 15);

    @Test
    void predictionIsIndependentLayerOffByDefaultAndNeverOverwritesMeasured() {
        Deposit measured = deposit("measured", EvidenceGrade.MEASURED, 0, 0, 64, 0, 1, 4, 70, "sample-survey");
        Deposit predicted = predictionDeposit("predicted", 0, 0, 64, 0, 1, 0);
        FakeSource fake = new FakeSource(new SourceBuilder().deposits(measured, predicted).build());
        ExplorationPageModel model = new ExplorationPageModel(fake);
        ExplorationViewModel view = model.refresh("map-0");
        assertEquals(1, view.count(MarkerLayer.MEASURED));
        assertEquals(1, view.count(MarkerLayer.PREDICTED));
        assertEquals(2, view.storedMarkerCount());
        assertEquals(List.of("deposit:measured"), view.markers().stream().map(MapMarker::markerId).toList());
        assertFalse(view.predictionVisible());
        assertTrue(view.predictionMaybePresent());
        MapMarker measuredMarker = view.markers().get(0);
        assertTrue(measuredMarker.canInitiateMeasuredAction());
        assertEquals(MapMarker.Actionability.DISPLAY_ONLY, measuredMarker.actionability());
        assertEquals(EvidenceGrade.MEASURED, measuredMarker.grade());

        ExplorationViewModel withPrediction = model.setLayerVisible(MarkerLayer.PREDICTED, true);
        assertEquals(2, withPrediction.markers().size(), "same location keeps two independent records");
        MapMarker predictedMarker = withPrediction.markers().stream()
                .filter(m -> m.markerId().equals("deposit:predicted")).findFirst().orElseThrow();
        assertEquals(MarkerLayer.PREDICTED, predictedMarker.layer());
        assertEquals(EvidenceGrade.PREDICTED, predictedMarker.grade());
        assertEquals(MapMarker.Actionability.PREVIEW_ONLY, predictedMarker.actionability());
        assertFalse(predictedMarker.canInitiateMeasuredAction());
        assertTrue(predictedMarker.prediction());
        assertEquals(ExplorationUiKeys.LEGEND_PREDICTED, predictedMarker.labelKey());
        assertFalse(predictedMarker.provenance().contains("seed"));
        assertTrue(predictedMarker.provenance().contains("vein-model@1.2#digest-abc"));
        assertTrue(withPrediction.markers().stream().anyMatch(m -> m.markerId().equals("deposit:measured")));
        assertEquals(1, withPrediction.count(MarkerLayer.MEASURED));
        assertEquals(1, withPrediction.count(MarkerLayer.PREDICTED));
        assertEquals(1, fake.reads, "filter toggle only rebuilds display; no reread/write");
        assertEquals(1, withPrediction.radar().measuredCount(), "only the measured record contributes signal");
        assertEquals(0, withPrediction.radar().inferredCount());
        assertEquals(1, withPrediction.radar().predictedExcluded(), "prediction stays in its separate exclusion count");

        ExplorationViewModel offAgain = model.setLayerVisible(MarkerLayer.PREDICTED, false);
        assertEquals(1, offAgain.markers().size());
        assertEquals(1, offAgain.count(MarkerLayer.PREDICTED), "hidden layer still counts stored prediction separately");
    }

    @Test
    void radarSeparatesScannedUnscannedUnloadedAndPartialWithoutCountingPredictions() {
        SourceBuilder b = new SourceBuilder();
        b.radar = new ExplorationViewSource.RadarInput(0, 64, 0, 2, List.of(
                new ExplorationViewSource.Probe(0, 0, true),
                new ExplorationViewSource.Probe(1, 0, true),
                new ExplorationViewSource.Probe(-1, 0, true),
                new ExplorationViewSource.Probe(0, 1, true),
                new ExplorationViewSource.Probe(2, 0, true),
                new ExplorationViewSource.Probe(1, 1, false),
                new ExplorationViewSource.Probe(3, 0, true)));
        ScanScope coveredBox = ScanScope.of(-1, 64, 0, 1, 64, 1);
        ScanResult complete = completeScan(coveredBox, 10L, 100L);
        b.scans = List.of(complete);
        b.deposits = List.of(
                deposit("m", EvidenceGrade.MEASURED, 0, 0, 64, 0, 1, 2, 90, "survey"),
                deposit("inf", EvidenceGrade.INFERRED, 0, 1, 64, 0, 1, 1, 90, "infer"),
                predictionDeposit("p", 0, 0, 64, 0, 1, 0));
        ExplorationViewModel view = new ExplorationPageModel(new FakeSource(b.build())).refresh("k");
        RadarView radar = view.radar();
        assertEquals(4, radar.scannedKnown());
        assertEquals(1, radar.unscanned());
        assertEquals(1, radar.unloaded());
        assertEquals(1, radar.measuredCount());
        assertEquals(1, radar.inferredCount());
        assertEquals(1, radar.predictedExcluded());
        assertFalse(radar.partial());
        assertFalse(radar.scannedEmpty());
        assertTrue(view.partial(), "unscanned/unloaded remains explicit, not complete or empty");
        assertEquals(5, radar.knownScannedUniverse());

        // An incomplete scan must not extend coverage; it marks radar partial.
        SourceBuilder partialBuilder = b.copy();
        partialBuilder.scans = List.of(complete, partialBudgetScan(ScanScope.of(-2, 64, -2, 2, 64, 2), 10L, 101L, 8));
        ExplorationViewModel partialView = new ExplorationPageModel(new FakeSource(partialBuilder.build())).refresh("k");
        assertTrue(partialView.radar().partial());
        assertEquals(4, partialView.radar().scannedKnown(), "only complete scan segments extend known coverage");
        assertEquals(1, partialView.radar().unscanned());
        assertEquals(1, partialView.radar().unloaded());
        assertFalse(partialView.radar().scannedEmpty());

        // Fully known scanned region with no measured/inferred signal: predictions never make signal.
        SourceBuilder empty = new SourceBuilder();
        empty.radar = new ExplorationViewSource.RadarInput(0, 64, 0, 1,
                List.of(new ExplorationViewSource.Probe(0, 0, true)));
        ScanScope full = ScanScope.of(0, 64, 0, 0, 64, 0);
        empty.scans = List.of(completeScan(full, 10L, 100L));
        empty.deposits = List.of(predictionDeposit("only-prediction", 0, 0, 64, 0, 1, 0));
        RadarView emptyRadar = new ExplorationPageModel(new FakeSource(empty.build())).refresh("k").radar();
        assertEquals(1, emptyRadar.scannedKnown());
        assertEquals(0, emptyRadar.unscanned());
        assertEquals(0, emptyRadar.unloaded());
        assertEquals(0, emptyRadar.measuredCount());
        assertEquals(0, emptyRadar.inferredCount());
        assertEquals(1, emptyRadar.predictedExcluded());
        assertTrue(emptyRadar.scannedEmpty(), "no-signal only for complete known scanned coverage");

        // No scans: loaded probes are unscanned, not empty.
        SourceBuilder unscanned = new SourceBuilder();
        unscanned.radar = new ExplorationViewSource.RadarInput(0, 64, 0, 1,
                List.of(new ExplorationViewSource.Probe(0, 0, true)));
        RadarView unscannedRadar = new ExplorationPageModel(new FakeSource(unscanned.build())).refresh("k").radar();
        assertEquals(0, unscannedRadar.scannedKnown());
        assertEquals(1, unscannedRadar.unscanned());
        assertFalse(unscannedRadar.scannedEmpty());
        assertFalse(unscannedRadar.partial());

        SourceBuilder tooWide = new SourceBuilder();
        tooWide.radar = new ExplorationViewSource.RadarInput(0, 64, 0, 65,
                List.of(new ExplorationViewSource.Probe(0, 0, true)));
        RadarView limited = new ExplorationPageModel(new FakeSource(tooWide.build())).refresh("k").radar();
        assertEquals(64, limited.radius());
        assertTrue(limited.radiusLimited());
        assertTrue(limited.partial());
    }

    @Test
    void routePreviewIsDisplayOnlyAndExplicitlyBreaksUnprojectableOrMissingRoutes() {
        ExplorationRoute route = new ExplorationRoute("route-1", 2L, 10L, ExplorationRoute.Walkability.UNKNOWN,
                List.of(new ExplorationRoute.Node(0, 64, 0), new ExplorationRoute.Node(1, 64, 0),
                        new ExplorationRoute.Node(2, 64, 0)), ExplorationUiKeys.TITLE_MAP, false);
        SourceBuilder b = new SourceBuilder();
        b.routes = List.of(route);
        ExplorationPageModel model = new ExplorationPageModel(new FakeSource(b.build()));
        model.refresh("k");
        MapProjection good = projection((x, y, z) -> new double[]{x * 10.0d, y + z});
        RoutePreview preview = model.previewRoute("route-1", good);
        assertEquals(3, preview.projectedCount());
        assertEquals(0, preview.breakCount());
        assertTrue(preview.drawsSegments());
        assertEquals(ExplorationUiKeys.ROUTE_UNKNOWN, preview.styleKey());
        assertFalse(preview.canStartOrExecute());
        assertFalse(preview.canStartOrExecute(), "preview never exposes start/execute");
        assertEquals(route.routeId(), model.lastRoutePreview().orElseThrow().routeId());

        MapProjection broken = projection((x, y, z) -> {
            if (x == 888) throw new IllegalStateException("outside frustum");
            return x == 1 ? null : new double[]{x, y};
        });
        RoutePreview interrupted = model.previewRoute("route-1", broken);
        assertEquals(2, interrupted.projectedCount());
        assertEquals(2, interrupted.breakCount());
        assertFalse(interrupted.drawsSegments(), "no segment across unprojectable node and never clamped");
        assertTrue(interrupted.points().get(1).projected() == false);

        ExplorationRoute previewOnly = new ExplorationRoute("route-preview", 1L, 10L,
                ExplorationRoute.Walkability.CONFIRMED, route.nodes(), ExplorationUiKeys.TITLE_MAP, true);
        b.routes = List.of(previewOnly);
        ExplorationViewModel pv = new ExplorationPageModel(new FakeSource(b.build())).refresh("k");
        RoutePreview previewRoute = RoutePreview.from(previewOnly, pv.worldRevision(), good);
        assertEquals(ExplorationUiKeys.ROUTE_PREVIEW_ONLY, previewRoute.styleKey());
        assertFalse(previewRoute.canStartOrExecute());
        RoutePreview missing = model.previewRoute("does-not-exist", good);
        assertTrue(missing.unavailable());
        assertFalse(missing.drawsSegments());
        assertEquals(ExplorationUiKeys.ROUTE_UNAVAILABLE, missing.styleKey());
        RoutePreview nullRoute = RoutePreview.none(ExplorationUiKeys.TITLE_MAP);
        assertTrue(nullRoute.unavailable());
        assertFalse(nullRoute.drawsSegments());
    }

    @Test
    void scanPanelMapsP117FactsAndNeverShowsPartialAcceptedOrUnverifiedAsDone() {
        ScanResult complete = completeScan(DEFAULT_BOX, 10L, 100L);
        ScanPanelView done = ScanPanelView.fromResult("req-done", complete, List.of("deposit:a"));
        assertEquals(ScanStatus.DONE, done.status());
        assertTrue(done.completed());
        assertEquals(0, done.skipped());
        assertEquals(0, done.unloaded());
        assertFalse(done.budgetExhausted());
        assertEquals(ExplorationUiKeys.SCAN_DONE, done.messageKey());
        assertEquals(List.of("deposit:a"), done.resultMarkerIds());
        assertEquals(complete.hits().size(), done.hits());

        ScanResult budget = partialBudgetScan(ScanScope.of(0, 64, 0, 7, 64, 3), 10L, 101L, 8);
        ScanPanelView budgetView = ScanPanelView.fromResult("req-budget", budget, List.of());
        assertEquals(ScanStatus.PARTIAL, budgetView.status());
        assertFalse(budgetView.completed());
        assertTrue(budgetView.budgetExhausted());
        assertEquals(ExplorationUiKeys.SCAN_PARTIAL_BUDGET, budgetView.messageKey());
        assertFalse(budgetView.canRetry());

        ScanResult unloaded = partialUnloadedScan(ScanScope.of(0, 64, 0, 1, 64, 0));
        ScanPanelView unloadedView = ScanPanelView.fromResult("req-unloaded", unloaded, List.of());
        assertEquals(ScanStatus.PARTIAL, unloadedView.status());
        assertEquals(2, unloadedView.unloaded());
        assertEquals(ExplorationUiKeys.SCAN_PARTIAL_UNLOADED, unloadedView.messageKey());
        assertFalse(unloadedView.completed());

        ScanResult skipped = new ScanResult(SCOPE_KEY, 0, ScanScope.of(0, 64, 0, 1, 64, 0), 10L, 10L, 2, 2, 1, 1, 0,
                false, false, List.of(), List.of());
        ScanPanelView skippedView = ScanPanelView.fromResult("req-skip", skipped, List.of());
        assertEquals(ScanStatus.PARTIAL, skippedView.status());
        assertEquals(ExplorationUiKeys.SCAN_PARTIAL_SKIPPED, skippedView.messageKey());

        ScanPanelView accepted = ScanPanelView.accepted("req-pending", SCOPE_KEY, 0, DEFAULT_BOX, 64, 100L, true);
        assertEquals(ScanStatus.RUNNING, accepted.status());
        assertFalse(accepted.completed());
        assertEquals(ExplorationUiKeys.SCAN_ACCEPTED_PENDING, accepted.messageKey());
        ScanPanelView recheck = ScanPanelView.running("req-run", SCOPE_KEY, 0, DEFAULT_BOX, 64, 100L, true);
        assertEquals(ScanStatus.RUNNING, recheck.status());
        assertTrue(recheck.awaitingVerification());
        assertEquals(ExplorationUiKeys.SCAN_RUNNING_RECHECK, recheck.messageKey());
        assertFalse(recheck.completed(), "timeout/unknown stays RUNNING awaiting verification; no replay");
        ScanPanelView failed = ScanPanelView.failed("req-fail", SCOPE_KEY, 0, DEFAULT_BOX, 64,
                ExplorationUiKeys.SCAN_FAILED, 100L);
        assertEquals(ScanStatus.FAILED, failed.status());
        assertTrue(failed.canRetry());
        assertEquals(ExplorationUiKeys.SCAN_UNAVAILABLE, ScanPanelView.unavailable(ExplorationUiKeys.SCAN_UNAVAILABLE)
                .messageKey());

        // Even if an adapter hands us inconsistent DONE facts, assembly refuses to display DONE.
        ScanPanelView fakeDone = new ScanPanelView("req-bad", ScanStatus.DONE, SCOPE_KEY, 0, DEFAULT_BOX, 64, 1,
                0, 1, false, List.of(), ExplorationUiKeys.SCAN_DONE, 100L, false, false, false);
        SourceBuilder b = new SourceBuilder();
        b.scan = fakeDone;
        ExplorationViewModel view = new ExplorationPageModel(new FakeSource(b.build())).refresh("k");
        assertEquals(ScanStatus.PARTIAL, view.scan().status());
        assertFalse(view.scan().completed());
        assertEquals(ExplorationUiKeys.SCAN_PARTIAL_UNLOADED, view.scan().messageKey());
    }

    @Test
    void scopeAndDimensionFilteringSortingAndUnknownNeverBecomesKnownLayer() {
        Deposit zMeasured = deposit("z-measured", EvidenceGrade.MEASURED, 0, 5, 64, 9, 1, 1, 50, "survey");
        Deposit aMeasured = deposit("a-measured", EvidenceGrade.MEASURED, 0, 1, 64, 1, 1, 1, 60, "survey");
        Deposit highY = deposit("high-y", EvidenceGrade.INFERRED, 0, 1, 70, 1, 1, 1, 60, "infer");
        Deposit foreignDim = deposit("foreign-dim", EvidenceGrade.MEASURED, 1, 0, 64, 0, 1, 1, 60, "survey");
        Deposit unknown = new Deposit("unknown", DepositKind.VEIN, 0, ScanScope.at(new BlockPos(2, 64, 2)),
                "gt:ore", null, EvidenceGrade.UNKNOWN, 0, 0L, 0L, "adapter", null, null, null, null, null, null);
        OreEvidence evidence = new OreEvidence("sample-b", null, 0, new BlockPos(0, 64, 0), "gt:ore",
                EvidenceGrade.MEASURED, Confidence.OBSERVED, 1, 40L, 10L, "scan", null);
        OreEvidence foreignEvidence = new OreEvidence("sample-foreign", null, 2, new BlockPos(0, 64, 0), "gt:ore",
                EvidenceGrade.MEASURED, Confidence.OBSERVED, 1, 40L, 10L, "scan", null);
        ScanScope foreignBox = ScanScope.of(100, 64, 100, 101, 64, 100);
        SourceBuilder b = new SourceBuilder();
        b.deposits = List.of(zMeasured, highY, aMeasured, unknown, foreignDim);
        b.evidence = List.of(evidence, foreignEvidence);
        b.scans = List.of(completeScan(DEFAULT_BOX, 10L, 100L));
        ExplorationViewModel view = new ExplorationPageModel(new FakeSource(b.build())).refresh("k");
        assertEquals(3, view.count(MarkerLayer.MEASURED), "two dim0 measured deposits plus one measured evidence");
        assertEquals(1, view.count(MarkerLayer.INFERRED));
        assertEquals(0, view.count(MarkerLayer.PREDICTED));
        assertEquals(1, view.unknownCount(), "UNKNOWN is explicit but never a known layer marker");
        assertEquals(4, view.storedMarkerCount());
        assertTrue(view.markers().stream().noneMatch(m -> m.markerId().equals("deposit:unknown")));
        assertTrue(view.markers().stream().noneMatch(m -> m.markerId().contains("foreign")));
        assertTrue(view.markers().stream().noneMatch(m -> m.markerId().equals("evidence:sample-foreign")));
        // MEASURED layer first; y/z/x/markerId stable order, then INFERRED layer.
        List<String> ids = view.markers().stream().map(MapMarker::markerId).toList();
        assertEquals(List.of("evidence:sample-b", "deposit:a-measured", "deposit:z-measured", "deposit:high-y"), ids);
        assertEquals(new GridPos(0, 64, 0), view.radar().center());
        // scope/dimension facts from source not matching current dim/scope are ignored, no crash.
        assertEquals(10L, view.worldRevision());
    }

    @Test
    void scopeOrDimensionSwitchClearsSelectionPreviewAndStaleSourceRebuilds() {
        Deposit measured = deposit("m", EvidenceGrade.MEASURED, 0, 0, 64, 0, 1, 1, 50, "survey");
        ExplorationRoute route = new ExplorationRoute("route", 1L, 10L, ExplorationRoute.Walkability.CONFIRMED,
                List.of(new ExplorationRoute.Node(0, 64, 0), new ExplorationRoute.Node(1, 64, 0)),
                ExplorationUiKeys.TITLE_MAP, false);
        SourceBuilder b = new SourceBuilder();
        b.deposits = List.of(measured);
        b.routes = List.of(route);
        FakeSource fake = new FakeSource(b.build());
        ExplorationPageModel model = new ExplorationPageModel(fake);
        model.refresh("k0");
        model.selectMarker("deposit:m");
        model.setLayerVisible(MarkerLayer.PREDICTED, true);
        model.previewRoute("route", projection((x, y, z) -> new double[]{x, y}));
        assertEquals("deposit:m", model.filter().selectedMarkerId());
        assertTrue(model.lastRoutePreview().isPresent());

        SourceBuilder dim1 = new SourceBuilder().dimension(1);
        dim1.deposits = List.of(deposit("d1", EvidenceGrade.INFERRED, 1, 0, 64, 0, 1, 1, 51, "infer"));
        fake.current = dim1.build();
        ExplorationViewModel switched = model.refresh("k1");
        assertEquals(1, switched.dimension());
        assertEquals(1, switched.count(MarkerLayer.INFERRED));
        assertNull(model.filter().selectedMarkerId(), "dimension switch clears selection");
        assertFalse(model.filter().shows(MarkerLayer.PREDICTED), "prediction visibility resets safely off");
        assertTrue(model.lastRoutePreview().isEmpty(), "route preview cleared on dimension switch");
        assertEquals(ExplorationUiKeys.LEGEND_INFERRED, switched.markers().get(0).labelKey());

        // New revision with stale source: rebuilt view is stale, old route preview marked stale.
        SourceBuilder stale = new SourceBuilder();
        stale.worldRevision = 11L;
        stale.surveyRevision = 3L;
        stale.tick = 110L;
        stale.stale = true;
        stale.routes = List.of(route);
        fake.current = stale.build();
        ExplorationViewModel staleView = model.refresh("k2");
        assertTrue(staleView.stale());
        assertTrue(staleView.radar().stale());
        assertEquals(11L, staleView.worldRevision());
        assertTrue(staleView.markers().isEmpty(), "no old cached marker leaks into new revision");
        RoutePreview stalePreview = model.previewRoute("route", projection((x, y, z) -> new double[]{x, y}));
        assertTrue(stalePreview.stale());
        assertFalse(stalePreview.canStartOrExecute());
    }

    @Test
    void markerCapsKeepFullLayerCountsAndDropLowestPriorityBeyondLimit() {
        List<Deposit> deposits = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            deposits.add(deposit(String.format("measured-%03d", i), EvidenceGrade.MEASURED, 0, i % 20, 64,
                    i / 20, 1, 1, 10L + i, "survey"));
        }
        for (int i = 0; i < 230; i++) {
            deposits.add(deposit(String.format("inferred-%03d", i), EvidenceGrade.INFERRED, 0, i % 20, 64,
                    i / 20, 1, 1, 10L + i, "infer"));
        }
        for (int i = 0; i < 10; i++) deposits.add(predictionDeposit("pred-" + i, 0, i, 64, i, 1, i));
        ExplorationViewModel view = ExplorationPageModel.assemble(new SourceBuilder().deposits(deposits).build(),
                EvidenceFilter.defaults().withLayer(MarkerLayer.PREDICTED, true));
        assertEquals(300, view.count(MarkerLayer.MEASURED));
        assertEquals(230, view.count(MarkerLayer.INFERRED));
        assertEquals(10, view.count(MarkerLayer.PREDICTED));
        assertEquals(540, view.storedMarkerCount(), "full total retained, never fake displayed total");
        assertTrue(view.markersLimited());
        assertEquals(496, view.markers().size(), "256 measured + 230 inferred + 10 predicted within global 512 cap");
        assertEquals(256, view.markers().stream().filter(m -> m.layer() == MarkerLayer.MEASURED).count());
        assertEquals(230, view.markers().stream().filter(m -> m.layer() == MarkerLayer.INFERRED).count());
        assertEquals(10, view.markers().stream().filter(m -> m.layer() == MarkerLayer.PREDICTED).count(),
                "all remaining predicted markers fit after measured/inferred priority");
        assertTrue(view.markers().get(0).markerId().startsWith("deposit:measured-"));
    }

    @Test
    void missingUnavailableOrThrowingSourceProducesPlaceholderNeverFabricatedData() {
        ExplorationPageModel empty = new ExplorationPageModel(key -> Optional.empty());
        ExplorationViewModel none = empty.refresh("none");
        assertTrue(none.unavailable());
        assertEquals(ExplorationUiKeys.UNAVAILABLE, none.unavailableReason());
        assertTrue(none.markers().isEmpty());
        assertTrue(none.radar().stale() && none.radar().partial());
        assertEquals(ScanStatus.UNAVAILABLE, none.scan().status());
        assertTrue(none.partial());
        assertFalse(none.predictionVisible());
        ExplorationPageModel boom = new ExplorationPageModel(key -> {
            throw new IllegalStateException("adapter failed");
        });
        ExplorationViewModel error = boom.refresh("boom");
        assertTrue(error.unavailable());
        assertEquals(ExplorationUiKeys.ERROR_PLACEHOLDER, error.unavailableReason());
        assertEquals(0, error.visibleMarkerCount());
        SourceBuilder unavailable = new SourceBuilder().unavailableReason(ExplorationUiKeys.SCAN_UNAVAILABLE);
        ExplorationViewModel blocked = new ExplorationPageModel(new FakeSource(unavailable.build())).refresh("x");
        assertTrue(blocked.unavailable());
        assertEquals(ExplorationUiKeys.SCAN_UNAVAILABLE, blocked.unavailableReason());
    }

    @Test
    void filterSelectionDoesNotModifyStoredCountsAndIsClearedWhenSelectedMarkerHidden() {
        Deposit measured = deposit("m", EvidenceGrade.MEASURED, 0, 0, 64, 0, 1, 1, 50, "survey");
        Deposit inferred = deposit("i", EvidenceGrade.INFERRED, 0, 1, 64, 0, 1, 1, 50, "infer");
        FakeSource fake = new FakeSource(new SourceBuilder().deposits(measured, inferred).build());
        ExplorationPageModel model = new ExplorationPageModel(fake);
        ExplorationViewModel initial = model.refresh("k");
        assertEquals(2, initial.storedMarkerCount());
        ExplorationViewModel selected = model.selectMarker("deposit:m");
        assertEquals("deposit:m", selected.filter().selectedMarkerId());
        ExplorationViewModel hid = model.setLayerVisible(MarkerLayer.MEASURED, false);
        assertFalse(hid.filter().shows(MarkerLayer.MEASURED));
        assertNull(hid.filter().selectedMarkerId(), "hiding selected layer clears selection");
        assertEquals(List.of("deposit:i"), hid.markers().stream().map(MapMarker::markerId).toList());
        assertEquals(2, hid.storedMarkerCount());
        assertEquals(1, hid.count(MarkerLayer.MEASURED), "filter only display; independent layer count intact");
        assertEquals(1, hid.count(MarkerLayer.INFERRED));
        assertEquals(1, fake.reads, "filter/select/rebuild does not read source or mutate data");
        ExplorationViewModel reset = model.resetFilter();
        assertTrue(reset.filter().shows(MarkerLayer.MEASURED));
        assertTrue(reset.filter().shows(MarkerLayer.INFERRED));
        assertTrue(reset.filter().shows(MarkerLayer.DEPLETED));
        assertFalse(reset.filter().shows(MarkerLayer.PREDICTED));
        assertEquals(2, reset.markers().size());
        assertEquals(1, fake.reads);
    }

    @Test
    void moduleDefaultsOffRegistersNothingAndRollsBackOnHostRejection() {
        FakeRegistration port = new FakeRegistration();
        ExplorationPageModel pageModel = new ExplorationPageModel(new FakeSource(new SourceBuilder().build()));
        ExplorationMapPage mapPage = new ExplorationMapPage(pageModel);
        ExplorationScanPage scanPage = new ExplorationScanPage(pageModel, new ExplorationActions(cmd -> Optional.empty()));
        List<DiagnosticEvent> diags = new ArrayList<>();
        ExplorationUiModule module = new ExplorationUiModule(port, List::of, mapPage, scanPage, diags::add);
        assertEquals(ExplorationUiModule.State.DISABLED, module.state());
        assertFalse(module.enabled());
        assertTrue(port.events.isEmpty(), "default module off registers zero pages/overlays/commands");
        assertTrue(module.setEnabled(false));
        assertTrue(port.events.isEmpty());

        port.rejectPage = true;
        assertFalse(module.setEnabled(true));
        assertEquals(ExplorationUiModule.State.BLOCKED, module.state());
        assertTrue(port.events.stream().anyMatch(e -> e.startsWith("registerPage:")));
        assertTrue(diags.stream().anyMatch(d -> d.reasonCode().endsWith(".diag.contribution-rejected")));
        assertTrue(port.pages.isEmpty());
        assertTrue(port.overlays.isEmpty());
        assertTrue(port.commands.isEmpty());

        port.rejectCommand = true;
        port.rejectPage = false;
        assertFalse(module.setEnabled(true));
        assertEquals(ExplorationUiModule.State.BLOCKED, module.state());
        assertTrue(port.pages.isEmpty(), "partial page registration rolled back when command handler missing");
        assertTrue(port.events.stream().anyMatch(e -> e.startsWith("unregisterPage:")));
        assertTrue(port.commands.isEmpty());
        assertTrue(diags.stream().anyMatch(d -> d.reasonCode().endsWith(".diag.handler-unavailable")));
    }

    @Test
    void moduleEnabledRegistersNeutralContributionsAndDisableUnregistersWithoutReload() {
        FakeRegistration port = new FakeRegistration();
        FakeSource fake = new FakeSource(new SourceBuilder()
                .deposits(deposit("m", EvidenceGrade.MEASURED, 0, 0, 64, 0, 1, 1, 50, "survey")).build());
        ExplorationPageModel pageModel = new ExplorationPageModel(fake);
        ExplorationMapPage mapPage = new ExplorationMapPage(pageModel);
        ExplorationActions actions = new ExplorationActions(cmd -> Optional.empty());
        ExplorationScanPage scanPage = new ExplorationScanPage(pageModel, actions);
        MapProjection projection = projection((x, y, z) -> new double[]{x * 2.0d, y});
        Supplier<List<ExplorationOverlayContribution>> overlaySupplier = () -> pageModel.current()
                .map(v -> ExplorationOverlayContribution.from(v, projection)).orElse(List.of());
        List<DiagnosticEvent> diags = new ArrayList<>();
        ExplorationUiModule module = new ExplorationUiModule(port, overlaySupplier, mapPage, scanPage, diags::add);
        assertTrue(module.setEnabled(true));
        assertEquals(ExplorationUiModule.State.ACTIVE, module.state());
        assertEquals(2, port.pages.size());
        assertEquals(ExplorationUiModule.MAP_PAGE_ID, port.pages.get(0).page());
        assertEquals(ExplorationUiModule.SCAN_PAGE_ID, port.pages.get(1).page());
        assertEquals(ExplorationUiKeys.TITLE_MAP, port.pages.get(0).titleKey());
        assertEquals(ExplorationUiKeys.TITLE_SCAN, port.pages.get(1).titleKey());
        assertEquals(mapPage, port.pages.get(0).pageObject());
        assertEquals(scanPage, port.pages.get(1).pageObject());
        assertEquals(1, port.commands.size());
        assertEquals(ExplorationActions.COMMAND_SCAN_REQUEST, port.commands.get(0).type());
        assertEquals(ExplorationUiModule.MODULE_ID, port.commands.get(0).owner());
        assertTrue(port.commands.get(0).requiresConfirm());
        assertFalse(port.commands.get(0).dangerous());
        assertEquals(0, fake.reads, "enabling registers contributions only; no auto scan/read");
        assertTrue(port.overlays.isEmpty(), "no view yet => no overlays fabricated");

        pageModel.refresh("k");
        module.refreshOverlays();
        assertFalse(port.overlays.isEmpty());
        assertTrue(port.overlays.keySet().stream().anyMatch(id -> id.equals("exploration:radar")));
        assertTrue(port.overlays.keySet().stream().anyMatch(id -> id.contains("marker:deposit:m")));
        assertTrue(port.overlays.keySet().stream().allMatch(id -> id.startsWith("exploration:")));
        for (Map.Entry<String, ExplorationUiModule.OverlayDescriptor> e : port.overlays.entrySet()) {
            assertEquals(ExplorationUiModule.MODULE_ID, e.getValue().owner());
            assertFalse(e.getValue().passThrough());
            assertFalse(e.getValue().snapshot().isEmpty());
        }
        int readsBeforeDisable = fake.reads;
        assertTrue(module.setEnabled(false));
        assertEquals(ExplorationUiModule.State.DISABLED, module.state());
        assertTrue(port.pages.isEmpty());
        assertTrue(port.overlays.isEmpty());
        assertTrue(port.commands.isEmpty());
        assertEquals(readsBeforeDisable, fake.reads, "disable never reloads or scans");
        module.refreshOverlays();
        assertTrue(port.overlays.isEmpty());
        assertTrue(module.setEnabled(true));
        assertEquals(2, port.pages.size());
        assertEquals(0, port.overlays.size(), "re-enable does not reload old view/overlays automatically");
        assertEquals(readsBeforeDisable, fake.reads);
    }

    @Test
    void overlayContributionsUseLegalOverlayKindsSafeDataAndNeverLeakPredictedIntoMeasured() {
        Deposit measured = deposit("measured", EvidenceGrade.MEASURED, 0, 0, 64, 0, 1, 2, 90, "survey");
        Deposit predicted = predictionDeposit("predicted", 0, 0, 64, 0, 1, 0);
        ExplorationRoute route = new ExplorationRoute("r1", 1L, 10L, ExplorationRoute.Walkability.CONFIRMED,
                List.of(new ExplorationRoute.Node(0, 64, 0), new ExplorationRoute.Node(1, 64, 0)),
                ExplorationUiKeys.TITLE_MAP, false);
        SourceBuilder b = new SourceBuilder();
        b.deposits = List.of(measured, predicted);
        b.routes = List.of(route);
        b.radar = new ExplorationViewSource.RadarInput(0, 64, 0, 2,
                List.of(new ExplorationViewSource.Probe(0, 0, true)));
        ExplorationMapPage page = new ExplorationMapPage(new ExplorationPageModel(new FakeSource(b.build())));
        page.refresh("k");
        EnumSet<OverlayKind> legal = EnumSet.of(OverlayKind.MAP_REGION, OverlayKind.MAP_MARKER,
                OverlayKind.MAP_LABEL, OverlayKind.MAP_PATH);
        MapProjection projection = projection((x, y, z) -> new double[]{x * 3.0d, z * 3.0d});
        List<ExplorationOverlayContribution> defaultOverlays = page.overlays(projection);
        assertFalse(defaultOverlays.isEmpty());
        assertTrue(defaultOverlays.stream().allMatch(c -> legal.contains(c.kind())));
        assertTrue(defaultOverlays.stream().allMatch(c -> c.owner().equals(ExplorationUiModule.MODULE_ID)));
        assertTrue(defaultOverlays.stream().allMatch(c -> !c.passThrough()));
        assertTrue(defaultOverlays.stream().noneMatch(c -> c.id().contains("predicted")),
                "prediction hidden by default never appears in marker/label overlay");
        ExplorationOverlayContribution region = defaultOverlays.stream()
                .filter(c -> c.kind() == OverlayKind.MAP_REGION).findFirst().orElseThrow();
        assertEquals(1, region.data().get("measuredCount"));
        assertEquals(1, region.data().get("predictedExcluded"));
        assertTrue(defaultOverlays.stream().anyMatch(c -> c.kind() == OverlayKind.MAP_MARKER));
        assertTrue(defaultOverlays.stream().anyMatch(c -> c.kind() == OverlayKind.MAP_LABEL));
        ExplorationOverlayContribution path = defaultOverlays.stream()
                .filter(c -> c.kind() == OverlayKind.MAP_PATH).findFirst().orElseThrow();
        assertEquals("r1", path.data().get("routeId"));
        assertEquals(ExplorationUiKeys.ROUTE_CONFIRMED, path.data().get("styleKey"));
        assertEquals(1, path.data().get("segmentCount"));
        for (ExplorationOverlayContribution c : defaultOverlays) {
            for (Map.Entry<String, Object> e : c.data().entrySet()) {
                String key = e.getKey().toLowerCase(java.util.Locale.ROOT);
                assertFalse(key.contains("seed") || key.contains("token") || key.contains("position")
                        || key.contains("coords") || key.contains("confirm"), key);
                assertNotNull(e.getValue());
                assertTrue(e.getValue() instanceof String || e.getValue() instanceof Number
                        || e.getValue() instanceof Boolean || e.getValue() instanceof Enum<?>, key);
            }
        }
        ExplorationMapPage predictedOn = page;
        predictedOn.setLayerVisible(MarkerLayer.PREDICTED, true);
        List<ExplorationOverlayContribution> withPrediction = predictedOn.overlays(projection);
        assertTrue(withPrediction.stream().anyMatch(c -> c.id().equals("exploration:marker:deposit:predicted")));
        ExplorationOverlayContribution pMarker = withPrediction.stream()
                .filter(c -> c.id().equals("exploration:marker:deposit:predicted")).findFirst().orElseThrow();
        assertEquals(MarkerLayer.PREDICTED, pMarker.data().get("layer"));
        assertEquals(MapMarker.Actionability.PREVIEW_ONLY, pMarker.data().get("actionability"));
        assertEquals(1, withPrediction.stream().filter(c -> c.kind() == OverlayKind.MAP_REGION).findFirst()
                .orElseThrow().data().get("measuredCount"));
        // Unprojectable route emits no path overlay rather than fake straight/clamped geometry.
        MapProjection broken = projection((x, y, z) -> null);
        assertTrue(page.overlays(broken).stream().noneMatch(c -> c.kind() == OverlayKind.MAP_PATH));
    }

    @Test
    void scanPageOnlySubmitsUiCommandAndDisablesRunningOrReusedRequestRetry() {
        FakeSource fake = new FakeSource(new SourceBuilder().build());
        ExplorationPageModel model = new ExplorationPageModel(fake);
        List<UiCommand> submitted = new ArrayList<>();
        ExplorationActions actions = new ExplorationActions(command -> {
            submitted.add(command);
            return Optional.of(new UiResult(command.requestId(), true, "OK", "accepted", true, "rev-2", null));
        });
        ExplorationScanPage page = new ExplorationScanPage(model, actions);
        assertTrue(page.canSubmit("k"));
        assertEquals(1, fake.reads);
        Optional<UiResult> result = page.requestScan("k", "req-1", SCOPE, 0, DEFAULT_BOX, 64);
        assertTrue(result.isPresent());
        assertTrue(result.get().ok());
        assertTrue(result.get().pending());
        assertEquals(1, submitted.size());
        UiCommand command = submitted.get(0);
        assertEquals("req-1", command.requestId());
        assertEquals(ExplorationActions.COMMAND_SCAN_REQUEST, command.type());
        assertEquals(SCOPE_KEY, command.args().get("scope"));
        assertEquals(0, command.args().get("dimension"));
        assertEquals(64, command.args().get("maxBlocks"));
        assertNull(command.confirmToken());
        assertFalse(command.dryRun());
        assertTrue(page.scanPanel().completed() == false);
        assertEquals(ScanStatus.IDLE, page.scanPanel().status(), "ok accepted does not mutate source view to DONE");
        // Invalid request shape returns empty and never reaches transport.
        assertTrue(page.requestScan("k", "bad", SCOPE, 0, DEFAULT_BOX, 0).isEmpty());
        assertEquals(1, submitted.size());

        SourceBuilder running = new SourceBuilder();
        running.scan = ScanPanelView.running("req-live", SCOPE_KEY, 0, DEFAULT_BOX, 64, 100L, false);
        fake.current = running.build();
        assertFalse(page.canSubmit("k"));
        assertTrue(page.requestScan("k", "dup", SCOPE, 0, DEFAULT_BOX, 64).isEmpty());
        assertTrue(page.retryScan("k", "new-id", SCOPE, 0, DEFAULT_BOX, 64).isEmpty(),
                "running scan cannot be replayed");
        assertEquals(1, submitted.size());

        SourceBuilder partial = new SourceBuilder();
        partial.scan = ScanPanelView.fromResult("req-old", partialBudgetScan(DEFAULT_BOX, 10L, 120L, 10), List.of());
        fake.current = partial.build();
        assertTrue(page.canRetry("k", "new-id"));
        assertFalse(page.canRetry("k", "req-old"), "retry must use new requestId");
        assertTrue(page.retryScan("k", "req-old", SCOPE, 0, DEFAULT_BOX, 64).isEmpty());
        assertEquals(1, submitted.size());
        Optional<UiResult> retry = page.retryScan("k", "req-new", SCOPE, 0, DEFAULT_BOX, 64);
        assertTrue(retry.isPresent());
        assertEquals(2, submitted.size());
        assertEquals("req-new", submitted.get(1).requestId());
        assertTrue(fake.reads >= 4, "every page action re-reads the current view first");
    }

    private static Deposit deposit(String id, EvidenceGrade grade, int dim, int x, int y, int z, int size,
            int samples, long tick, String source) {
        boolean predicted = grade == EvidenceGrade.PREDICTED;
        return new Deposit(id, DepositKind.VEIN, dim, ScanScope.of(x, y, z, x + size - 1, y + size - 1, z + size - 1),
                "gt:ore", null, grade, samples, Math.max(0L, tick - 1L), tick, source, null, null,
                predicted ? "vein-model" : null, predicted ? "1.2" : null, predicted ? "digest-abc" : null,
                grade == EvidenceGrade.DEPLETED ? "depleted-reason" : null);
    }

    private static Deposit predictionDeposit(String id, int dim, int x, int y, int z, int size, int samples) {
        return deposit(id, EvidenceGrade.PREDICTED, dim, x, y, z, size, samples, 90L, "prediction-model");
    }

    private static ScanResult completeScan(ScanScope box, long worldRevision, long tick) {
        long volume = box.volume();
        int n = Math.toIntExact(volume);
        return new ScanResult(SCOPE_KEY, 0, box, tick, worldRevision, n, n, n, 0, 0, false, true,
                List.of(), List.of());
    }

    private static ScanResult partialBudgetScan(ScanScope box, long worldRevision, long tick, int maxBlocks) {
        return new ScanResult(SCOPE_KEY, 0, box, tick, worldRevision, maxBlocks, maxBlocks, maxBlocks, 0, 0, true,
                false, List.of(), List.of(ScanResult.DIAG_BUDGET_EXHAUSTED));
    }

    private static ScanResult partialUnloadedScan(ScanScope box) {
        int n = Math.toIntExact(box.volume());
        return new ScanResult(SCOPE_KEY, 0, box, 100L, 10L, n, n, 0, 0, n, false, false, List.of(),
                List.of(ScanResult.DIAG_UNLOADED_SKIPPED));
    }

    @FunctionalInterface
    private interface ScreenMapping {
        double[] map(int x, int y, int z);
    }

    private static MapProjection projection(ScreenMapping mapping) {
        return new MapProjection() {
            @Override
            public double[] worldToScreen(double x, double y, double z) {
                return mapping.map((int) x, (int) y, (int) z);
            }

            @Override
            public double[] screenToWorld(double sx, double sy, double anchorY) {
                return new double[]{sx, anchorY, sy};
            }
        };
    }

    private static final class FakeSource implements ExplorationViewSource {
        SourceView current;
        int reads;

        FakeSource(SourceView current) {
            this.current = current;
        }

        @Override
        public Optional<SourceView> read(String viewKey) {
            reads++;
            return Optional.ofNullable(current);
        }
    }

    private static final class SourceBuilder {
        String scopeKey = SCOPE_KEY;
        int dimension = 0;
        long worldRevision = 10L;
        long surveyRevision = 2L;
        long tick = 100L;
        List<Deposit> deposits = List.of();
        List<OreEvidence> evidence = List.of();
        List<ScanResult> scans = List.of();
        List<ExplorationRoute> routes = List.of();
        ExplorationViewSource.RadarInput radar = new ExplorationViewSource.RadarInput(0, 64, 0, 0, List.of());
        ScanPanelView scan = ScanPanelView.idle(DEFAULT_BOX);
        boolean stale;
        String unavailableReason;

        SourceBuilder deposits(Deposit... values) {
            this.deposits = List.of(values);
            return this;
        }

        SourceBuilder deposits(List<Deposit> values) {
            this.deposits = List.copyOf(values);
            return this;
        }

        SourceBuilder dimension(int value) {
            this.dimension = value;
            return this;
        }

        SourceBuilder unavailableReason(String value) {
            this.unavailableReason = value;
            return this;
        }

        SourceBuilder copy() {
            SourceBuilder b = new SourceBuilder();
            b.scopeKey = scopeKey;
            b.dimension = dimension;
            b.worldRevision = worldRevision;
            b.surveyRevision = surveyRevision;
            b.tick = tick;
            b.deposits = deposits;
            b.evidence = evidence;
            b.scans = scans;
            b.routes = routes;
            b.radar = radar;
            b.scan = scan;
            b.stale = stale;
            b.unavailableReason = unavailableReason;
            return b;
        }

        ExplorationViewSource.SourceView build() {
            return new ExplorationViewSource.SourceView(scopeKey, dimension, worldRevision, surveyRevision, tick,
                    deposits, evidence, scans, routes, radar, scan, stale, unavailableReason);
        }
    }

    private static final class FakeRegistration implements ExplorationUiModule.RegistrationPort {
        final List<String> events = new ArrayList<>();
        final List<ExplorationUiModule.PageDescriptor> pages = new ArrayList<>();
        final Map<String, ExplorationUiModule.OverlayDescriptor> overlays = new java.util.LinkedHashMap<>();
        final List<ExplorationUiModule.CommandDescriptor> commands = new ArrayList<>();
        boolean rejectPage;
        boolean rejectCommand;
        boolean rejectOverlay;

        @Override
        public boolean registerPage(ExplorationUiModule.PageDescriptor descriptor) {
            events.add("registerPage:" + descriptor.page().value());
            if (rejectPage) return false;
            pages.add(descriptor);
            return true;
        }

        @Override
        public void unregisterPage(PageId page) {
            events.add("unregisterPage:" + page.value());
            pages.removeIf(p -> p.page().equals(page));
        }

        @Override
        public boolean registerOverlay(ExplorationUiModule.OverlayDescriptor descriptor) {
            events.add("registerOverlay:" + descriptor.id());
            if (rejectOverlay) return false;
            overlays.put(descriptor.id(), descriptor);
            return true;
        }

        @Override
        public void unregisterOverlay(String id) {
            events.add("unregisterOverlay:" + id);
            overlays.remove(id);
        }

        @Override
        public boolean registerCommand(ExplorationUiModule.CommandDescriptor descriptor) {
            events.add("registerCommand:" + descriptor.type());
            if (rejectCommand) return false;
            commands.add(descriptor);
            return true;
        }

        @Override
        public void unregisterCommand(String type) {
            events.add("unregisterCommand:" + type);
            commands.removeIf(c -> c.type().equals(type));
        }
    }
}
