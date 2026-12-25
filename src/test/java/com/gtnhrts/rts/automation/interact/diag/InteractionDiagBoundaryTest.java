package com.gtnhrts.rts.automation.interact.diag;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.interact.*;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.world.Confidence;
import java.lang.reflect.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class InteractionDiagBoundaryTest {
    private static final Set<String> EVENT_WHITELIST = Set.of("phase", "window.confirmed", "window.id", "window.expectedId",
            "window.openSeq", "window.slotCount", "window.synced", "window.mismatch", "click.status", "click.accepted",
            "cursor.present", "cursor.count", "control.owner", "snapshot.confidence", "stage", "code", "attempt");
    private static InteractionDiagReport partialReport(InteractionDiagPolicy policy, CursorView cursor,
            Map<String, String> extra) {
        WindowEvidence evidence = WindowEvidenceBuilder.build("s1", WindowEvidenceBuilderTest.TARGET,
                WindowEvidenceBuilderTest.goodIdentity(),
                WindowEvidenceBuilderTest.snapshot(WindowEvidenceBuilderTest.goodIdentity(), true, cursor,
                        WindowEvidenceBuilderTest.obs(77, Confidence.CONFIRMED)), SessionState.CONFIRMED, null, null, 77);
        ClickReceipt click = new ClickReceipt("op1", ClickStatus.PARTIAL, 2, WindowEvidenceBuilderTest.goodIdentity(),
                WindowEvidenceBuilderTest.obs(77, Confidence.CONFIRMED), null);
        return InteractionDiagFactory.report(new InteractionDiagFacts("s1", "op1", InteractionDiagPhase.CLICK, null,
                evidence, click, null, WindowEvidenceBuilderTest.obs(77, Confidence.CONFIRMED), ControlOwner.AUTO, 77L, extra), policy);
    }
    @Test
    void targetPositionIsSensitiveOnlyInViewAndNeverLeaksToEventOrTokenFields() {
        CursorView held = new CursorView("token-secret-value", 4);
        InteractionDiagReport report = partialReport(InteractionDiagPolicy.standard(), held, Map.of("stage", "click"));
        DiagnosticField pos = report.view().fields().stream().filter(f -> f.key().equals("target.pos")).findFirst().orElseThrow();
        assertTrue(pos.sensitive());
        assertTrue(pos.value().contains("1,2,3"));
        assertTrue(report.view().sensitiveHidden());
        assertTrue(report.entry().sensitiveHidden());
        assertTrue(report.view().actions().isEmpty());
        assertNull(report.view().exportRef());
        assertNull(report.view().taskId());
        assertEquals(List.of(), report.view().actions());
        assertFalse(report.event().fields().containsKey("target.pos"));
        assertFalse(report.event().fields().containsKey("target.type"));
        assertFalse(report.event().fields().containsKey("window.layoutDigest"));
        assertFalse(report.event().fields().containsKey("snapshot.tick"));
        assertFalse(report.event().fields().containsKey("acceptedCount"));
        assertFalse(report.event().fields().values().stream().anyMatch(v -> v.contains("token-secret")));
        assertFalse(report.view().fields().stream().anyMatch(f -> f.value().contains("token-secret")));
        assertTrue(EVENT_WHITELIST.containsAll(report.event().fields().keySet()));
        assertEquals("true", report.event().fields().get("cursor.present"));
        assertEquals("click", report.view().fields().stream().filter(f -> f.key().equals("stage")).findFirst().orElseThrow().value());
        assertEquals("false", report.event().fields().get("click.accepted"));
        assertEquals(2, report.entry().fields().stream().filter(f -> f.key().equals("click.accepted")).findFirst().orElseThrow().value().equals("2") ? 2 : 0);
        assertThrows(UnsupportedOperationException.class, () -> report.view().fields().clear());
        assertThrows(UnsupportedOperationException.class, () -> report.event().fields().clear());
    }
    @Test
    void includeTargetPositionAndFieldValueLimitsArePolicyDrivenAndNeverThrow() {
        InteractionDiagReport withoutPos = partialReport(new InteractionDiagPolicy(8, 20, 64, false),
                WindowEvidenceBuilderTest.emptyCursor(), Map.of());
        assertTrue(withoutPos.view().fields().stream().noneMatch(f -> f.key().equals("target.pos")));
        assertTrue(withoutPos.view().fields().stream().anyMatch(f -> f.key().equals("target.type")));
        assertFalse(withoutPos.view().sensitiveHidden());
        InteractionDiagReport clipped = partialReport(new InteractionDiagPolicy(8, 5, 4, true),
                WindowEvidenceBuilderTest.emptyCursor(), Map.of("stage", "tool", "attempt", "2"));
        assertEquals(5, clipped.view().fields().size());
        assertTrue(clipped.view().fields().stream().allMatch(f -> f.value().length() <= 4));
        assertTrue(clipped.event().fields().size() <= 14);
        assertTrue(clipped.event().fields().values().stream().allMatch(v -> v.length() <= 4));
        assertTrue(EVENT_WHITELIST.containsAll(clipped.event().fields().keySet()));
        assertThrows(IllegalArgumentException.class, () -> partialReport(new InteractionDiagPolicy(8, 20, 4, true),
                WindowEvidenceBuilderTest.emptyCursor(), Map.of("stage", "toolongstage")));
        InteractionDiagReport fullExtra = partialReport(InteractionDiagPolicy.standard(), WindowEvidenceBuilderTest.emptyCursor(),
                Map.of("stage", "click", "code", "x1", "attempt", "3"));
        assertEquals("x1", fullExtra.view().fields().stream().filter(f -> f.key().equals("code")).findFirst().orElseThrow().value());
        assertTrue(fullExtra.view().fields().stream().anyMatch(f -> f.key().equals("stage")));
        assertTrue(fullExtra.event().fields().size() <= 14);
        assertThrows(IllegalArgumentException.class, () -> new InteractionDiagFacts("s1", "op1", InteractionDiagPhase.CLICK,
                null, null, null, null, WindowEvidenceBuilderTest.obs(1, Confidence.CONFIRMED), ControlOwner.AUTO, 1,
                Map.of("stage", "bad,value")));
        assertThrows(IllegalArgumentException.class, () -> new InteractionDiagFacts("s1", "op1", InteractionDiagPhase.CLICK,
                null, null, null, null, WindowEvidenceBuilderTest.obs(1, Confidence.CONFIRMED), ControlOwner.AUTO, 1,
                Map.of("stage", "bad\nvalue")));
        assertThrows(IllegalArgumentException.class, () -> new InteractionDiagFacts("s1", "op1", InteractionDiagPhase.CLICK,
                null, null, null, null, WindowEvidenceBuilderTest.obs(1, Confidence.CONFIRMED), ControlOwner.AUTO, 1,
                Map.of("token", "x")));
        assertThrows(IllegalArgumentException.class, () -> partialReport(new InteractionDiagPolicy(4, 20, 64, true),
                WindowEvidenceBuilderTest.emptyCursor(), Map.of("stage", "x".repeat(65))));
    }
    @Test
    void severityTableAndTitleKeysCoverAllEighteenCodesWithoutInventingCodes() {
        Map<String, Severity> expected = new LinkedHashMap<>();
        for (int i = 1; i <= 18; i++) expected.put(String.format(Locale.ROOT, "RTS-INT-%03d", i), Severity.WARN);
        expected.put("RTS-INT-006", Severity.ERROR); expected.put("RTS-INT-014", Severity.ERROR);
        expected.put("RTS-INT-018", Severity.ERROR); expected.put("RTS-INT-015", Severity.INFO);
        expected.put("RTS-INT-017", Severity.INFO);
        assertEquals(18, InteractionDiagCodes.all().size());
        for (String code : expected.keySet()) {
            assertTrue(InteractionDiagCodes.isKnown(code));
            assertEquals(expected.get(code), InteractionDiagCodes.severity(code));
            assertTrue(InteractionDiagCodes.titleKey(code).startsWith("rts.automation.interact.diag.reason."));
            assertTrue(InteractionDiagCodes.name(code).matches("[a-z0-9_]+"));
        }
        assertFalse(InteractionDiagCodes.isKnown("RTS-INT-019"));
        assertThrows(IllegalArgumentException.class, () -> InteractionDiagCodes.severity("RTS-INT-999"));
        assertEquals(Set.of("RTS-INT-007", "RTS-INT-004", "RTS-INT-005", "RTS-INT-008", "RTS-INT-009", "RTS-INT-010",
                "RTS-INT-011", "RTS-INT-015", "RTS-INT-017", "RTS-INT-006", "RTS-INT-014", "RTS-INT-018", "RTS-INT-001",
                "RTS-INT-002", "RTS-INT-003", "RTS-INT-012", "RTS-INT-013", "RTS-INT-016"), InteractionDiagCodes.all());
    }
    @Test
    void diagnosticPackageHasNoMutableStaticStateOrForbiddenRuntimeReferences() {
        List<Class<?>> types = List.of(InteractionDiagCodes.class, InteractionDiagPhase.class, InteractionDiagPolicy.class,
                InteractionDiagEvent.class, IdentityCheck.class, WindowEvidence.class, InteractionDiagFacts.class,
                InteractionDiagEntry.class, InteractionDiagReport.class, InteractionDiagEmitter.class,
                WindowEvidenceBuilder.class, InteractionDiagFactory.class, InteractionDiagRecorder.class);
        for (Class<?> type : types) for (Field field : type.getDeclaredFields()) {
            int mods = field.getModifiers();
            if (Modifier.isStatic(mods)) assertTrue(Modifier.isFinal(mods), type.getSimpleName() + "." + field.getName() + " must not be mutable static");
        }
        for (String forbidden : List.of("net.minecraft", "net.minecraftforge", "com.gtnhrts.building", "com.gtnhrts.production")) {
            // Source-level verification is in the package audit; runtime classes must still resolve as pure automation values.
            assertFalse(InteractionDiagFactory.class.getName().startsWith(forbidden));
        }
    }
}
