package com.gtnhrts.rts.acceptance;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** P147 contract: the 18 scenario matrix, required fields and 10 release gates stay aligned with 07. */
final class AcceptanceMatrixTest {
    @Test
    void scenarioFixtureMatchesThe18ScenariosIn07IncludingEvidenceAndFlags() {
        String doc07 = AcceptanceTestSupport.read(AcceptanceTestSupport.DOC07);
        Matcher matcher = Pattern.compile("(?m)^### (S\\d\\d) · (.+?)（证据：([^）]+)）$").matcher(doc07);
        Map<String, String[]> fromDoc = new LinkedHashMap<>();
        while (matcher.find()) {
            assertNull(fromDoc.put(matcher.group(1), new String[]{matcher.group(2), matcher.group(3)}),
                    "duplicate scenario in 07: " + matcher.group(1));
        }
        List<AcceptanceTestSupport.Scenario> scenarios = AcceptanceTestSupport.scenarios();
        assertEquals(18, scenarios.size());
        assertEquals(18, fromDoc.size(), "07 must contain exactly S01..S18");
        List<String> expectedIds = new ArrayList<>();
        for (int i = 1; i <= 18; i++) expectedIds.add(String.format("S%02d", i));
        assertEquals(expectedIds, scenarios.stream().map(AcceptanceTestSupport.Scenario::id).toList());
        for (AcceptanceTestSupport.Scenario scenario : scenarios) {
            String[] fact = fromDoc.get(scenario.id());
            assertNotNull(fact, "missing in 07: " + scenario.id());
            assertEquals(fact[0], scenario.title(), "title drift " + scenario.id());
            assertEquals(fact[1], scenario.evidence(), "evidence level drift " + scenario.id());
            assertTrue(scenario.requiresL(), "every scenario needs L: " + scenario.id());
            assertTrue(scenario.requiresR(), "every scenario needs R: " + scenario.id());
            assertEquals(scenario.id().equals("S18"), scenario.requiresM(), "only S18 also requires M");
            assertEquals("NOT_RUN", scenario.status(), "no scenario has evidence in this baseline");
            assertFalse(scenario.packages().isBlank(), "package mapping required " + scenario.id());
        }
    }

    @Test
    void scenariosDocListsAll18WithEvidenceStepsExpectedFailuresPackagesAndStatus() {
        String md = AcceptanceTestSupport.doc("scenarios.md");
        Matcher matcher = Pattern.compile("(?m)^### (S\\d\\d) · (.+)$").matcher(md);
        Map<String, String> sections = new LinkedHashMap<>();
        List<int[]> spans = new ArrayList<>();
        while (matcher.find()) spans.add(new int[]{matcher.start(), matcher.end(), 0});
        for (int i = 0; i < spans.size(); i++) {
            int end = i + 1 < spans.size() ? spans.get(i + 1)[0] : md.length();
            String heading = md.substring(spans.get(i)[0], spans.get(i)[1]);
            String id = heading.substring(4, 7);
            String title = heading.substring(10);
            assertNull(sections.put(id, md.substring(spans.get(i)[0], end)), "duplicate doc scenario " + id);
            AcceptanceTestSupport.Scenario fixture = AcceptanceTestSupport.scenarios().stream()
                    .filter(s -> s.id().equals(id)).findFirst().orElseThrow();
            assertEquals(fixture.title(), title, "doc heading title " + id);
        }
        AcceptanceTestSupport.scenarios().forEach(s -> assertTrue(sections.containsKey(s.id()), "missing doc " + s.id()));
        for (AcceptanceTestSupport.Scenario scenario : AcceptanceTestSupport.scenarios()) {
            String section = sections.get(scenario.id());
            assertTrue(section.contains("- 证据级别：" + scenario.evidence()), "evidence label " + scenario.id());
            assertTrue(section.contains("- 当前状态：NOT_RUN"), "honest NOT_RUN status " + scenario.id());
            for (String label : List.of("前置：", "步骤：", "必须结果：", "失败判据：", "涉及包：", "L 回归：",
                    "实机必须点：", "证据路径：")) {
                assertTrue(section.contains("- " + label), scenario.id() + " missing " + label);
            }
            assertTrue(section.contains(scenario.packages()), "package list must match fixture " + scenario.id());
            assertTrue(section.contains("evidence/<candidate>-<date>/" + scenario.id() + "/result.md"),
                    "evidence path convention " + scenario.id());
        }
        assertFalse(md.contains("PASS_R"), "scenario manual must not claim a real pass");
        assertFalse(md.contains("PASS_L"), "scenario manual must not claim an L pass");
    }

    @Test
    void releaseGateFixtureMirrors07ChecklistAndReadmeListsAllTen() {
        String doc07 = AcceptanceTestSupport.read(AcceptanceTestSupport.DOC07);
        int start = doc07.indexOf("## 6. 发布门禁 checklist");
        int end = doc07.indexOf("## 7. ", start);
        assertTrue(start >= 0 && end > start, "07 section 6 must exist");
        String section = doc07.substring(start, end);
        Matcher matcher = Pattern.compile("(?m)^\\|\\s*(\\d+)\\s*\\|\\s*([^|]+?)\\s*\\|").matcher(section);
        List<String> titles = new ArrayList<>();
        while (matcher.find()) titles.add(matcher.group(2).trim());
        List<AcceptanceTestSupport.Gate> gates = AcceptanceTestSupport.gates();
        assertEquals(10, gates.size());
        assertEquals(titles, gates.stream().map(AcceptanceTestSupport.Gate::title).toList(),
                "gate fixture must mirror 07 section 6");
        String readme = AcceptanceTestSupport.doc("README.md");
        assertTrue(readme.contains("发布门禁 checklist"));
        for (AcceptanceTestSupport.Gate gate : gates) {
            assertTrue(readme.contains(gate.title()), "README gate checklist missing " + gate.title());
            assertEquals("PENDING", gate.status(), "no gate is passed in baseline");
        }
        assertTrue(readme.contains("PENDING"), "README must show pending gate statuses");
    }

    @Test
    void baselineIsHonestlyNoGoUntilRealEvidenceExists() {
        List<AcceptanceTestSupport.Scenario> scenarios = AcceptanceTestSupport.scenarios();
        assertTrue(scenarios.stream().allMatch(s -> "NOT_RUN".equals(s.status())));
        String readme = AcceptanceTestSupport.doc("README.md");
        assertTrue(readme.contains("NO-GO"));
        assertTrue(readme.contains("当前没有 PASS_R") || readme.contains("0/18")
                || readme.contains("全部为 NOT_RUN"));
        assertTrue(readme.contains("未验证"));
        AcceptanceTestSupport.Decision decision = AcceptanceTestSupport.evaluate(scenarios, Map.of(),
                AcceptanceTestSupport.gates());
        assertEquals("NO_GO", decision.value());
        assertEquals(28, decision.blockers().size(), "18 missing scenario records + 10 pending gates");
    }
}
