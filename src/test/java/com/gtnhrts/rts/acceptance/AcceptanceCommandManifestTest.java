package com.gtnhrts.rts.acceptance;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** P147 contract: manual commands reference real Gradle tasks and never promote headless results to R. */
final class AcceptanceCommandManifestTest {
    private static final List<String> HEADLESS = List.of("rtsPureTest", "r2Test", "test build", "r2Bench");

    @Test
    void buildFileProvidesEveryDocumentedHeadlessGate() {
        String build = AcceptanceTestSupport.read(Path.of("build.gradle.kts"));
        assertTrue(build.contains("tasks.register<Test>(\"rtsPureTest\")") || build.contains("tasks.register<Test>(\"rtsPureTest\")"));
        assertTrue(build.contains("tasks.register<Test>(\"r2Test\")"));
        assertTrue(build.contains("tasks.register<JavaExec>(\"r2Bench\")"));
        assertTrue(build.contains("tasks.register(\"r2Check\")"));
        assertTrue(build.contains("includeTestsMatching(\"com.gtnhrts.rts.*\")"),
                "P147 tests in com.gtnhrts.rts.acceptance must be included by r2Test");
        assertFalse(build.contains("tasks.register<Test>(\"r2PureTest\")"), "r2PureTest is only a 07 typo");
    }

    @Test
    void docsUseActualTaskNamesAndCallOutThe07TypoWithoutCommandingIt() {
        String readme = AcceptanceTestSupport.doc("README.md");
        String manual = AcceptanceTestSupport.doc("manual.md");
        for (String task : HEADLESS) {
            assertTrue(readme.contains(task), "README must name " + task);
            assertTrue(manual.contains(task.replace("test build", "test build"))
                    || manual.contains("gradlew"), "manual must explain the command context");
        }
        assertTrue(readme.contains("r2PureTest") && readme.contains("笔误") && readme.contains("rtsPureTest"),
                "README must explicitly mark 07's r2PureTest as a typo for rtsPureTest");
        Matcher matcher = Pattern.compile("(?m)^.*gradlew\\.bat.*$").matcher(readme + "\n" + manual);
        int commandLines = 0;
        while (matcher.find()) {
            commandLines++;
            assertFalse(matcher.group().contains("r2PureTest"),
                    "no executable command line may tell operators to run the typo task: " + matcher.group());
        }
        assertTrue(commandLines > 0, "docs must include copyable gradle command lines");
    }

    @Test
    void headlessChecksAreExplicitlyLogicalEvidenceOnly() {
        String readme = AcceptanceTestSupport.doc("README.md");
        String manual = AcceptanceTestSupport.doc("manual.md");
        assertTrue(readme.contains("L 不替代 R"));
        assertTrue(manual.contains("L 不替代 R"));
        List<AcceptanceTestSupport.Scenario> scenarios = AcceptanceTestSupport.scenarios();
        AcceptanceTestSupport.Decision decision = AcceptanceTestSupport.evaluate(scenarios,
                AcceptanceTestSupport.evidenceMap(scenarios, AcceptanceTestSupport.Status.PASS_L),
                AcceptanceTestSupport.gatesWithStatus(AcceptanceTestSupport.gates(), "PASS"));
        assertEquals("NO_GO", decision.value(),
                "all-green headless evidence still cannot satisfy the real-machine gates");
    }

    @Test
    void readmeListsTheFourP147ContractTestClassesAndNoFabricatedEvidenceDirectory() {
        String readme = AcceptanceTestSupport.doc("README.md");
        for (String name : List.of("AcceptanceMatrixTest", "AcceptanceEvidencePolicyTest",
                "AcceptanceScopeRedactionTest", "AcceptanceCommandManifestTest")) {
            assertTrue(readme.contains(name), "README should identify contract test class " + name);
        }
        String evidence = AcceptanceTestSupport.doc("evidence/README.md");
        assertTrue(evidence.contains("NOT_RUN") || evidence.contains("尚无") || evidence.contains("没有"));
        assertTrue(evidence.contains("不伪造") || evidence.contains("不得伪造") || evidence.contains("禁止伪造"));
    }
}
