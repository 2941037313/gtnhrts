package com.gtnhrts.rts.acceptance;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** P147 contract: deferred team/server items never enter default gates; fixtures/docs stay synthetic. */
final class AcceptanceScopeRedactionTest {
    private static final List<String> DOCS = List.of("README.md", "scenarios.md", "support-matrix.md", "manual.md",
            "evidence/README.md", "templates/result.md");
    private static final List<String> DEFERRED = List.of("D01", "D02", "D03", "D04", "D05", "D06", "D07");

    @Test
    void deferredTeamServerItemsOnlyAppearInReadmeExplicitExclusion() {
        String readme = AcceptanceTestSupport.doc("README.md");
        int heading = readme.indexOf("明确不计入默认验收");
        assertTrue(heading >= 0, "README must have an explicit deferred-items exclusion section");
        String before = readme.substring(0, heading);
        String excluded = readme.substring(heading);
        for (String token : DEFERRED) {
            assertFalse(before.contains(token), token + " must not be mentioned before the exclusion section");
            assertTrue(excluded.contains(token), "exclusion section must name " + token);
        }
        for (String relative : DOCS) {
            if (relative.equals("README.md")) continue;
            String text = AcceptanceTestSupport.doc(relative);
            for (String token : DEFERRED) {
                assertFalse(text.contains(token), relative + " must not contain deferred item " + token);
            }
        }
        String support = AcceptanceTestSupport.doc("support-matrix.md");
        assertFalse(support.contains("团队协作已支持") || support.contains("服务端已支持"));
        for (AcceptanceTestSupport.Scenario scenario : AcceptanceTestSupport.scenarios()) {
            assertFalse(scenario.title().contains("团队") || scenario.title().contains("服务端"));
        }
        for (AcceptanceTestSupport.Gate gate : AcceptanceTestSupport.gates()) {
            assertFalse(gate.title().contains("团队") || gate.title().contains("服务端"));
        }
    }

    @Test
    void fixturesAreSyntheticAndContainNoSecretsOrAbsoluteHostPaths() {
        for (String file : List.of("scenarios.psv", "gates.psv", "evidence-example.psv")) {
            String text = AcceptanceTestSupport.resource(file);
            assertFalse(text.matches("(?s).*\\b(?:token|password|authorization|bearer)\\s*[:=]\\s*\\S+.*"),
                    file + " looks like it contains an assigned secret");
            assertFalse(text.contains("C:\\") || text.contains("F:\\"), file + " must not store host paths");
            assertFalse(text.contains("jiran"), file + " must not contain a real operator name");
            assertTrue(text.length() < 20000, file + " must stay a small synthetic fixture");
        }
        AcceptanceTestSupport.Evidence example = AcceptanceTestSupport.exampleEvidence();
        assertTrue(example.redacted());
        assertTrue(example.operator().startsWith("synthetic-"));
        assertTrue(example.rEvidencePath().startsWith("docs/r2/acceptance/evidence/"));
        assertEquals(64, example.jarSha().length());
        assertEquals(40, example.candidateSha().length());
    }

    @Test
    void acceptanceDocsContainNoRedactedSecretOrHostAbsolutePath() {
        Pattern assignedSecret = Pattern.compile("(?i)(bearer\\s+[a-z0-9._-]{8,}|(?:token|password|secret)\\s*=\\s*\\S+)");
        Pattern drivePath = Pattern.compile("(?<![a-z])[a-z]:\\\\[^\\s`]+");
        for (String relative : DOCS) {
            String text = AcceptanceTestSupport.doc(relative);
            assertFalse(assignedSecret.matcher(text).find(), relative + " contains a secret-like assignment");
            assertFalse(drivePath.matcher(text).find(), relative + " contains an absolute Windows host path");
            assertTrue(text.length() < 200000, relative + " should stay a concise manual");
        }
    }

    @Test
    void supportMatrixIsExplicitlyUnverifiedUntilRealEvidenceExists() {
        String support = AcceptanceTestSupport.doc("support-matrix.md");
        assertTrue(support.contains("未验证"));
        assertTrue(support.contains("逻辑"));
        assertTrue(support.contains("实机"));
        assertTrue(support.contains("尚未") || support.contains("当前没有") || support.contains("NOT_RUN"));
        assertFalse(support.matches("(?s).*\\|\\s*(?:通过|已支持|支持)\\s*\\|.*"),
                "baseline support matrix must not mark a row passed/supported");
    }

    @Test
    void manualRequiresBackupHashesRedactionAndNamedEvidenceOwners() {
        String manual = AcceptanceTestSupport.doc("manual.md");
        for (String required : List.of("SHA-256", "备份", "脱敏", "执行者", "复核者", "独立", "NOT_RUN",
                "不替代 R", "不伪造")) {
            assertTrue(manual.contains(required), "manual must include " + required);
        }
        String readme = AcceptanceTestSupport.doc("README.md");
        assertTrue(readme.contains("不替代 R"));
    }
}
