package com.gtnhrts.rts.acceptance;

import static org.junit.jupiter.api.Assertions.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** P147 contract: evidence status rules and the release decision, exercised with synthetic records only. */
final class AcceptanceEvidencePolicyTest {
    @Test
    void syntheticExampleIsValidForS01ButCannotProveRelease() {
        AcceptanceTestSupport.Evidence example = AcceptanceTestSupport.exampleEvidence();
        assertEquals("S01", example.scenarioId());
        assertEquals("synthetic-operator", example.operator());
        assertTrue(example.redacted());
        AcceptanceTestSupport.Scenario s01 = AcceptanceTestSupport.scenarios().get(0);
        assertEquals(List.of(), AcceptanceTestSupport.validate(s01, example));
        AcceptanceTestSupport.Decision decision = AcceptanceTestSupport.evaluate(AcceptanceTestSupport.scenarios(),
                Map.of("S01", example), AcceptanceTestSupport.gates());
        assertEquals("NO_GO", decision.value(), "one example scenario never releases the rest");
        assertTrue(decision.blockers().stream().noneMatch(x -> x.startsWith("S01")),
                "the fully evidenced S01 is not itself a blocker");
        assertTrue(decision.blockers().stream().anyMatch(x -> x.startsWith("S02")), "S02 is still missing");
    }

    @Test
    void passRNeedsRealEvidenceLRefsShaAndRedaction() {
        AcceptanceTestSupport.Scenario s01 = AcceptanceTestSupport.scenarios().get(0);
        AcceptanceTestSupport.Evidence valid = AcceptanceTestSupport.evidence(s01, AcceptanceTestSupport.Status.PASS_R);
        assertEquals(List.of(), AcceptanceTestSupport.validate(s01, valid));
        assertTrue(AcceptanceTestSupport.validate(s01, valid.withRPath("")).stream()
                .anyMatch(x -> x.contains("real evidence path")), "L cannot replace R");
        assertTrue(AcceptanceTestSupport.validate(s01, valid.withRedacted(false)).stream()
                .anyMatch(x -> x.contains("redacted")));
        assertTrue(AcceptanceTestSupport.validate(s01, valid.withOperator("")).stream()
                .anyMatch(x -> x.contains("operator")));
        AcceptanceTestSupport.Evidence noL = new AcceptanceTestSupport.Evidence(s01.id(),
                AcceptanceTestSupport.Status.PASS_R, "", valid.rEvidencePath(), "", valid.operator(), valid.date(),
                valid.candidateSha(), valid.jarSha(), valid.environment(), true, "", "");
        assertTrue(AcceptanceTestSupport.validate(s01, noL).stream().anyMatch(x -> x.contains("L evidence")));
        AcceptanceTestSupport.Evidence badSha = new AcceptanceTestSupport.Evidence(s01.id(),
                AcceptanceTestSupport.Status.PASS_R, valid.lEvidenceRef(), valid.rEvidencePath(), "",
                valid.operator(), valid.date(), "short", valid.jarSha(), valid.environment(), true, "", "");
        assertTrue(AcceptanceTestSupport.validate(s01, badSha).stream().anyMatch(x -> x.contains("candidateSha")));
    }

    @Test
    void s18RequiresManualMEvidenceInAdditionToLAndR() {
        List<AcceptanceTestSupport.Scenario> scenarios = AcceptanceTestSupport.scenarios();
        AcceptanceTestSupport.Scenario s18 = scenarios.get(17);
        assertEquals("S18", s18.id());
        AcceptanceTestSupport.Evidence valid = AcceptanceTestSupport.evidence(s18, AcceptanceTestSupport.Status.PASS_R);
        assertEquals(List.of(), AcceptanceTestSupport.validate(s18, valid));
        assertTrue(valid.hasM());
        List<String> missingM = AcceptanceTestSupport.validate(s18, valid.withMRef(""));
        assertTrue(missingM.stream().anyMatch(x -> x.contains("manual M")));
        AcceptanceTestSupport.Scenario s01 = scenarios.get(0);
        assertTrue(AcceptanceTestSupport.validate(s01,
                AcceptanceTestSupport.evidence(s01, AcceptanceTestSupport.Status.PASS_R)).isEmpty(),
                "M is only required for S18");
    }

    @Test
    void logicalPassRecordsAreAllowedButNeverCountAsReleaseEvidence() {
        List<AcceptanceTestSupport.Scenario> scenarios = AcceptanceTestSupport.scenarios();
        Map<String, AcceptanceTestSupport.Evidence> logical = new LinkedHashMap<>();
        for (AcceptanceTestSupport.Scenario scenario : scenarios) {
            AcceptanceTestSupport.Evidence e = AcceptanceTestSupport.evidence(scenario,
                    AcceptanceTestSupport.Status.PASS_L);
            assertEquals(List.of(), AcceptanceTestSupport.validate(scenario, e));
            logical.put(scenario.id(), e);
        }
        AcceptanceTestSupport.Decision decision = AcceptanceTestSupport.evaluate(scenarios, logical,
                AcceptanceTestSupport.gates());
        assertEquals("NO_GO", decision.value());
        assertTrue(decision.blockers().stream().filter(x -> x.contains("not PASS_R (PASS_L)")).count() == 18);
        assertTrue(decision.blockers().stream().anyMatch(x -> x.startsWith("G03 ")));
    }

    @Test
    void goOnlyWhenAll18AreFullyVerifiedAndAllTenGatesPass() {
        List<AcceptanceTestSupport.Scenario> scenarios = AcceptanceTestSupport.scenarios();
        Map<String, AcceptanceTestSupport.Evidence> allR = AcceptanceTestSupport.evidenceMap(scenarios,
                AcceptanceTestSupport.Status.PASS_R);
        List<AcceptanceTestSupport.Gate> allPass = AcceptanceTestSupport.gatesWithStatus(
                AcceptanceTestSupport.gates(), "PASS");
        AcceptanceTestSupport.Decision go = AcceptanceTestSupport.evaluate(scenarios, allR, allPass);
        assertEquals("GO", go.value(), "complete synthetic evidence is the only GO path: " + go.blockers());
        assertTrue(go.blockers().isEmpty());

        Map<String, AcceptanceTestSupport.Evidence> missingM = new LinkedHashMap<>(allR);
        missingM.put("S18", allR.get("S18").withMRef(""));
        assertEquals("NO_GO", AcceptanceTestSupport.evaluate(scenarios, missingM, allPass).value());

        Map<String, AcceptanceTestSupport.Evidence> oneLogical = new LinkedHashMap<>(allR);
        oneLogical.put("S07", AcceptanceTestSupport.evidence(scenarios.get(6), AcceptanceTestSupport.Status.PASS_L));
        AcceptanceTestSupport.Decision blocked = AcceptanceTestSupport.evaluate(scenarios, oneLogical, allPass);
        assertEquals("NO_GO", blocked.value());
        assertTrue(blocked.blockers().stream().anyMatch(x -> x.startsWith("S07 ")));

        List<AcceptanceTestSupport.Gate> onePending = new java.util.ArrayList<>(allPass);
        onePending.set(4, new AcceptanceTestSupport.Gate("G05", "性能", "PENDING"));
        AcceptanceTestSupport.Decision gateBlocked = AcceptanceTestSupport.evaluate(scenarios, allR, onePending);
        assertEquals("NO_GO", gateBlocked.value());
        assertTrue(gateBlocked.blockers().contains("G05 PENDING"));
    }

    @Test
    void failBlockedAndNotRunRequireTraceableFieldsAndUnknownStatusIsRejected() {
        AcceptanceTestSupport.Scenario s01 = AcceptanceTestSupport.scenarios().get(0);
        AcceptanceTestSupport.Evidence fail = AcceptanceTestSupport.evidence(s01,
                AcceptanceTestSupport.Status.FAIL);
        assertTrue(AcceptanceTestSupport.validate(s01, fail.withIssue("")).stream()
                .anyMatch(x -> x.contains("issue/fix reference")));
        assertEquals(List.of(), AcceptanceTestSupport.validate(s01, fail));

        AcceptanceTestSupport.Evidence blocked = AcceptanceTestSupport.evidence(s01,
                AcceptanceTestSupport.Status.BLOCKED);
        assertTrue(AcceptanceTestSupport.validate(s01, blocked.withReason("")).stream()
                .anyMatch(x -> x.contains("reason")));
        assertTrue(AcceptanceTestSupport.validate(s01, blocked).isEmpty());

        AcceptanceTestSupport.Evidence notRun = AcceptanceTestSupport.evidence(s01,
                AcceptanceTestSupport.Status.NOT_RUN);
        assertTrue(AcceptanceTestSupport.validate(s01, notRun.withReason("")).stream()
                .anyMatch(x -> x.contains("reason")));
        assertThrows(IllegalArgumentException.class, () -> AcceptanceTestSupport.Status.parse("PASS"));
    }

    @Test
    void failingScenarioWithIssueStillBlocksRelease() {
        List<AcceptanceTestSupport.Scenario> scenarios = AcceptanceTestSupport.scenarios();
        Map<String, AcceptanceTestSupport.Evidence> allR = AcceptanceTestSupport.evidenceMap(scenarios,
                AcceptanceTestSupport.Status.PASS_R);
        allR.put("S05", AcceptanceTestSupport.evidence(scenarios.get(4), AcceptanceTestSupport.Status.FAIL));
        AcceptanceTestSupport.Decision decision = AcceptanceTestSupport.evaluate(scenarios, allR,
                AcceptanceTestSupport.gatesWithStatus(AcceptanceTestSupport.gates(), "PASS"));
        assertEquals("NO_GO", decision.value());
        assertTrue(decision.blockers().contains("S05 not PASS_R (FAIL)"));
        Set<String> ids = decision.blockers().stream().filter(x -> x.startsWith("S"))
                .map(x -> x.substring(0, 3)).collect(Collectors.toSet());
        assertEquals(Set.of("S05"), ids, "a FAIL record with an issue reference is still a release blocker");
    }
}
