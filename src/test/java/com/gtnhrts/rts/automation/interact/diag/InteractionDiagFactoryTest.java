package com.gtnhrts.rts.automation.interact.diag;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.interact.*;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.world.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class InteractionDiagFactoryTest {
    private static final long TICK = 42L;
    private static WindowEvidence healthy(WindowIdentity identity, boolean synced, CursorView cursor, Observation obs, SessionState state) {
        return WindowEvidenceBuilder.build("s1", WindowEvidenceBuilderTest.TARGET, identity,
                WindowEvidenceBuilderTest.snapshot(identity, synced, cursor, obs), state, null, null, obs.observedAtTick());
    }
    private static WindowEvidence healthy() {
        return healthy(WindowEvidenceBuilderTest.goodIdentity(), true, WindowEvidenceBuilderTest.emptyCursor(),
                WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED), SessionState.CONFIRMED);
    }
    private static InteractionDiagFacts facts(String explicit, InteractionDiagPhase phase, WindowEvidence window,
            ClickReceipt click, CloseReceipt close, Observation observation, ControlOwner owner, long tick) {
        return new InteractionDiagFacts("s1", "op1", phase, explicit, window, click, close, observation, owner, tick, Map.of());
    }
    private static ClickReceipt click(ClickStatus status, int count) {
        return new ClickReceipt("op1", status, count, WindowEvidenceBuilderTest.goodIdentity(),
                WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED), null);
    }
    private static CloseReceipt close(CloseStatus status, CursorView cursor, Observation obs) {
        return new CloseReceipt("s1", status, cursor, obs, null);
    }
    @Test
    void wrongWindowIdentityIs005WithOrderedMismatchWhileUnconfirmedIs004() {
        WindowIdentity expected = WindowEvidenceBuilderTest.goodIdentity();
        WindowIdentity actual = WindowEvidenceBuilderTest.identity(8, 4, 0, "layout-B");
        Observation confirmed = WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED);
        WindowEvidence mismatch = WindowEvidenceBuilder.build("s1", WindowEvidenceBuilderTest.TARGET, expected,
                WindowEvidenceBuilderTest.snapshot(actual, true, WindowEvidenceBuilderTest.emptyCursor(), confirmed),
                SessionState.CONFIRMED, null, null, TICK);
        InteractionDiagFacts f = facts(null, InteractionDiagPhase.OPEN, mismatch, null, null,
                WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED), ControlOwner.AUTO, TICK);
        assertEquals(InteractionDiagCodes.WRONG_WINDOW, InteractionDiagFactory.classify(f));
        InteractionDiagReport report = InteractionDiagFactory.report(f, InteractionDiagPolicy.standard());
        assertEquals("RTS-INT-005", report.entry().reasonCode());
        assertEquals(Severity.WARN, report.entry().severity());
        assertEquals("rts.automation.interact.diag.reason.wrong_window", report.entry().titleKey());
        DiagnosticField mm = report.view().fields().stream().filter(x -> x.key().equals("window.mismatch")).findFirst().orElseThrow();
        assertEquals("WINDOW_ID,OPEN_SEQ,LAYOUT_DIGEST", mm.value());
        assertTrue(report.view().actions().isEmpty());
        WindowEvidence zero = healthy(WindowEvidenceBuilderTest.identity(0, 3, 0, "layout-A"), true,
                WindowEvidenceBuilderTest.emptyCursor(), WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED), SessionState.CONFIRMED);
        assertEquals("RTS-INT-004", InteractionDiagFactory.classify(facts(null, InteractionDiagPhase.CLICK, zero, null, null,
                WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED), ControlOwner.AUTO, TICK)));
        WindowEvidence unsynced = healthy(WindowEvidenceBuilderTest.goodIdentity(), false,
                WindowEvidenceBuilderTest.emptyCursor(), WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED), SessionState.CONFIRMED);
        assertEquals("RTS-INT-004", InteractionDiagFactory.classify(facts(null, InteractionDiagPhase.CLICK, unsynced, null, null,
                WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED), ControlOwner.AUTO, TICK)));
        WindowEvidence missing = WindowEvidenceBuilder.build("s1", WindowEvidenceBuilderTest.TARGET,
                WindowEvidenceBuilderTest.goodIdentity(), null, SessionState.CLOSING, WindowEvidenceBuilderTest.emptyCursor(),
                WindowEvidenceBuilderTest.obs(TICK, Confidence.OBSERVED), TICK);
        assertEquals("RTS-INT-004", InteractionDiagFactory.classify(facts(null, InteractionDiagPhase.OPEN, missing, null, null,
                WindowEvidenceBuilderTest.obs(TICK, Confidence.OBSERVED), ControlOwner.AUTO, TICK)));
    }
    @Test
    void failedSessionWithMissingOrReplacedWindowIs006BeforeClickTimeout() {
        WindowEvidence lost = WindowEvidenceBuilder.build("s1", WindowEvidenceBuilderTest.TARGET,
                WindowEvidenceBuilderTest.goodIdentity(), null, SessionState.FAILED, WindowEvidenceBuilderTest.emptyCursor(),
                WindowEvidenceBuilderTest.obs(TICK, Confidence.OBSERVED), TICK);
        InteractionDiagFacts f = facts(null, InteractionDiagPhase.CLOSE, lost, click(ClickStatus.TIMEOUT, 0), null,
                WindowEvidenceBuilderTest.obs(TICK, Confidence.OBSERVED), ControlOwner.AUTO, TICK);
        InteractionDiagReport r = InteractionDiagFactory.report(f, InteractionDiagPolicy.standard());
        assertEquals("RTS-INT-006", r.entry().reasonCode());
        assertEquals(Severity.ERROR, r.entry().severity());
        assertEquals("TIMEOUT", r.event().fields().get("click.status"));
        assertEquals("op1", r.operationId());
        assertEquals("interact:s1:RTS-INT-006:" + TICK, r.reportId());
        assertEquals("interactdiag:" + r.reportId(), r.view().id());
        assertNull(r.view().taskId());
        assertNull(r.view().exportRef());
        assertTrue(r.view().actions().isEmpty());
        Observation observed = WindowEvidenceBuilderTest.obs(TICK, Confidence.OBSERVED);
        WindowEvidence replaced = WindowEvidenceBuilder.build("s1", WindowEvidenceBuilderTest.TARGET,
                WindowEvidenceBuilderTest.goodIdentity(),
                WindowEvidenceBuilderTest.snapshot(WindowEvidenceBuilderTest.identity(99, 3, 0, "layout-A"), true,
                        WindowEvidenceBuilderTest.emptyCursor(), observed), SessionState.FAILED, null, null, TICK);
        assertEquals("RTS-INT-006", InteractionDiagFactory.classify(facts(null, InteractionDiagPhase.CLOSE, replaced, null, null,
                WindowEvidenceBuilderTest.obs(TICK, Confidence.OBSERVED), ControlOwner.AUTO, TICK)));
    }
    @Test
    void acceptedOnlyReceiptIsNotFailureAndRejectsUnsupportedExplicitCode() {
        InteractionDiagFacts accepted = facts(null, InteractionDiagPhase.CLICK, healthy(), click(ClickStatus.ACCEPTED, 1), null,
                WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED), ControlOwner.AUTO, TICK);
        assertThrows(IllegalArgumentException.class, () -> InteractionDiagFactory.classify(accepted));
        assertThrows(IllegalArgumentException.class, () -> InteractionDiagFactory.report(accepted, InteractionDiagPolicy.standard()));
        assertThrows(IllegalArgumentException.class, () -> InteractionDiagFactory.classify(
                facts(null, InteractionDiagPhase.CLICK, healthy(), click(ClickStatus.ACCEPTED, 1), null,
                        WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED), ControlOwner.AUTO, TICK)));
    }
    @Test
    void clickStatusMappingKeepsCountsOutOfEventAndNeverAddsActions() {
        Map<ClickStatus, String> expected = new EnumMap<>(ClickStatus.class);
        expected.put(ClickStatus.REJECTED, "RTS-INT-008"); expected.put(ClickStatus.TIMEOUT, "RTS-INT-009");
        expected.put(ClickStatus.UNKNOWN, "RTS-INT-009"); expected.put(ClickStatus.PARTIAL, "RTS-INT-015");
        expected.put(ClickStatus.NOT_SENT, "RTS-INT-017");
        for (ClickReceipt receipt : List.of(click(ClickStatus.REJECTED, 0), click(ClickStatus.TIMEOUT, 2),
                click(ClickStatus.UNKNOWN, 2), click(ClickStatus.PARTIAL, 2), click(ClickStatus.NOT_SENT, 2))) {
            InteractionDiagReport report = InteractionDiagFactory.report(facts(null, InteractionDiagPhase.CLICK, healthy(),
                    receipt, null, WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED), ControlOwner.AUTO, TICK),
                    InteractionDiagPolicy.standard());
            assertEquals(expected.get(receipt.status()), report.entry().reasonCode());
            assertEquals(receipt.status() == ClickStatus.PARTIAL || receipt.status() == ClickStatus.NOT_SENT ? Severity.INFO : Severity.WARN, report.entry().severity());
            assertTrue(report.view().actions().isEmpty());
            assertEquals(Integer.toString(receipt.acceptedCount()), report.view().fields().stream().filter(f -> f.key().equals("click.accepted")).findFirst().orElseThrow().value());
            assertEquals("false", report.event().fields().get("click.accepted"));
            assertEquals(receipt.status().name(), report.event().fields().get("click.status"));
            assertFalse(report.event().fields().values().stream().anyMatch(v -> v.equals("2") && receipt.acceptedCount() == 2));
        }
        InteractionDiagReport yielded = InteractionDiagFactory.report(facts(null, InteractionDiagPhase.CLICK, healthy(),
                click(ClickStatus.NOT_SENT, 0), null, WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED), ControlOwner.PLAYER, TICK),
                InteractionDiagPolicy.standard());
        assertEquals("RTS-INT-011", yielded.entry().reasonCode());
    }
    @Test
    void cursorCloseAndYieldRulesKeepTokensOutOfEventFields() {
        CursorView held = new CursorView("token-secret-value", 3);
        WindowEvidence cursor = healthy(WindowEvidenceBuilderTest.goodIdentity(), true, held,
                WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED), SessionState.CONFIRMED);
        InteractionDiagReport report = InteractionDiagFactory.report(facts(null, InteractionDiagPhase.CLOSE, cursor, null,
                close(CloseStatus.CURSOR_PENDING, held, WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED)),
                WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED), ControlOwner.AUTO, TICK), InteractionDiagPolicy.standard());
        assertEquals("RTS-INT-010", report.entry().reasonCode());
        assertEquals("true", report.event().fields().get("cursor.present"));
        assertEquals("3", report.event().fields().get("cursor.count"));
        assertFalse(report.event().fields().values().stream().anyMatch(v -> v.contains("token-secret")));
        assertFalse(report.view().fields().stream().anyMatch(f -> f.value().contains("token-secret")));
        WindowEvidence yield = healthy(WindowEvidenceBuilderTest.goodIdentity(), true, WindowEvidenceBuilderTest.emptyCursor(),
                WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED), SessionState.YIELDED);
        assertEquals("RTS-INT-011", InteractionDiagFactory.classify(facts(null, InteractionDiagPhase.YIELD, yield, null, null,
                WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED), ControlOwner.AUTO, TICK)));
        assertEquals("RTS-INT-011", InteractionDiagFactory.classify(facts(null, InteractionDiagPhase.CLICK, healthy(), click(ClickStatus.ACCEPTED, 1),
                null, WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED), ControlOwner.PLAYER, TICK)));
    }
    @Test
    void staleObservationOrTickMismatchIs007BeforeWindowAndClickRules() {
        WindowIdentity actual = WindowEvidenceBuilderTest.identity(8, 4, 0, "layout-B");
        WindowEvidence mismatch = healthy(actual, true, WindowEvidenceBuilderTest.emptyCursor(),
                WindowEvidenceBuilderTest.obs(TICK, Confidence.UNKNOWN), SessionState.CONFIRMED);
        assertEquals("RTS-INT-007", InteractionDiagFactory.classify(facts(null, InteractionDiagPhase.SNAPSHOT, mismatch,
                click(ClickStatus.REJECTED, 0), null, WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED), ControlOwner.PLAYER, TICK)));
        assertEquals("RTS-INT-007", InteractionDiagFactory.classify(facts(null, InteractionDiagPhase.OPEN, healthy(), null, null,
                null, ControlOwner.AUTO, TICK)));
        for (Confidence confidence : List.of(Confidence.UNKNOWN, Confidence.ESTIMATED)) {
            assertEquals("RTS-INT-007", InteractionDiagFactory.classify(facts(null, InteractionDiagPhase.SNAPSHOT, healthy(), null, null,
                    WindowEvidenceBuilderTest.obs(TICK, confidence), ControlOwner.AUTO, TICK)));
        }
        ClickReceipt laterClick = new ClickReceipt("op1", ClickStatus.REJECTED, 0, WindowEvidenceBuilderTest.goodIdentity(),
                WindowEvidenceBuilderTest.obs(TICK + 1, Confidence.CONFIRMED), null);
        assertEquals("RTS-INT-007", InteractionDiagFactory.classify(facts(null, InteractionDiagPhase.CLICK, healthy(), laterClick,
                null, WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED), ControlOwner.AUTO, TICK)));
        InteractionDiagReport report = InteractionDiagFactory.report(facts(null, InteractionDiagPhase.SNAPSHOT, healthy(), null, null,
                WindowEvidenceBuilderTest.obs(TICK, Confidence.UNKNOWN), ControlOwner.AUTO, TICK), InteractionDiagPolicy.standard());
        assertTrue(report.view().actions().isEmpty());
        assertEquals("RTS-INT-007", report.entry().reasonCode());
    }
    @Test
    void explicitCodeMustBeKnownAndConsistentWithReceiptAndWindowFacts() {
        InteractionDiagFacts rejected = facts(InteractionDiagCodes.CLICK_TIMEOUT_UNKNOWN, InteractionDiagPhase.CLICK, healthy(),
                click(ClickStatus.REJECTED, 0), null, WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED), ControlOwner.AUTO, TICK);
        assertThrows(IllegalArgumentException.class, () -> InteractionDiagFactory.classify(rejected));
        assertEquals("RTS-INT-008", InteractionDiagFactory.classify(facts(InteractionDiagCodes.CLICK_REJECTED, InteractionDiagPhase.CLICK, healthy(),
                click(ClickStatus.REJECTED, 0), null, WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED), ControlOwner.AUTO, TICK)));
        assertEquals("RTS-INT-018", InteractionDiagFactory.classify(facts(InteractionDiagCodes.REPLAY_FORBIDDEN, InteractionDiagPhase.REPLAY, healthy(),
                click(ClickStatus.ACCEPTED, 1), null, WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED), ControlOwner.AUTO, TICK)));
        InteractionDiagFacts target = new InteractionDiagFacts("s1", "op1", InteractionDiagPhase.TARGET,
                InteractionDiagCodes.TARGET_UNREACHABLE, null, null, null, WindowEvidenceBuilderTest.obs(TICK, Confidence.OBSERVED),
                ControlOwner.AUTO, TICK, Map.of());
        InteractionDiagReport targetReport = InteractionDiagFactory.report(target, InteractionDiagPolicy.standard());
        assertTrue(targetReport.window() == null);
        assertEquals("RTS-INT-002", targetReport.entry().reasonCode());
        assertEquals("rts.automation.interact.diag.reason.target_unreachable", targetReport.entry().titleKey());
        assertThrows(IllegalArgumentException.class, () -> InteractionDiagFactory.classify(facts("RTS-INT-999",
                InteractionDiagPhase.TARGET, healthy(), null, null, WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED), ControlOwner.AUTO, TICK)));
        assertThrows(IllegalArgumentException.class, () -> InteractionDiagFactory.classify(facts(InteractionDiagCodes.SNAPSHOT_STALE,
                InteractionDiagPhase.SNAPSHOT, healthy(), null, null, WindowEvidenceBuilderTest.obs(TICK, Confidence.CONFIRMED), ControlOwner.AUTO, TICK)));
    }
}
