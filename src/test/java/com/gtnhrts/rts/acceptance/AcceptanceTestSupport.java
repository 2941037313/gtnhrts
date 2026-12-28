package com.gtnhrts.rts.acceptance;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** Test-only loader/policy for the P147 acceptance contract; it never executes real gameplay. */
final class AcceptanceTestSupport {
    static final Path ACCEPTANCE = Path.of("docs/r2/acceptance");
    static final Path DOC07 = Path.of("docs/r2/07-验收与发布.md");
    private static final Pattern SHA40 = Pattern.compile("[0-9a-f]{40}");
    private static final Pattern SHA64 = Pattern.compile("[0-9a-f]{64}");

    private AcceptanceTestSupport() { }

    enum Status {
        PASS_L, PASS_R, FAIL, BLOCKED, NOT_RUN;

        static Status parse(String text) {
            try {
                return Status.valueOf(text);
            } catch (RuntimeException bad) {
                throw new IllegalArgumentException("unknown acceptance status: " + text);
            }
        }
    }

    record Scenario(String id, String title, String evidence, boolean requiresL, boolean requiresR,
            boolean requiresM, String status, String packages) {
        Scenario {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(title, "title");
            Objects.requireNonNull(evidence, "evidence");
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(packages, "packages");
            Status.parse(status);
        }
    }

    record Gate(String gate, String title, String status) {
    }

    record Evidence(String scenarioId, Status status, String lEvidenceRef, String rEvidencePath,
            String mEvidenceRef, String operator, String date, String candidateSha, String jarSha,
            String environment, boolean redacted, String issueRef, String reason) {
        boolean hasL() { return !lEvidenceRef.isBlank(); }
        boolean hasR() { return !rEvidencePath.isBlank(); }
        boolean hasM() { return !mEvidenceRef.isBlank(); }

        Evidence withStatus(Status value) {
            return new Evidence(scenarioId, value, lEvidenceRef, rEvidencePath, mEvidenceRef, operator, date,
                    candidateSha, jarSha, environment, redacted, issueRef, reason);
        }

        Evidence withRPath(String value) {
            return new Evidence(scenarioId, status, lEvidenceRef, value, mEvidenceRef, operator, date,
                    candidateSha, jarSha, environment, redacted, issueRef, reason);
        }

        Evidence withMRef(String value) {
            return new Evidence(scenarioId, status, lEvidenceRef, rEvidencePath, value, operator, date,
                    candidateSha, jarSha, environment, redacted, issueRef, reason);
        }

        Evidence withRedacted(boolean value) {
            return new Evidence(scenarioId, status, lEvidenceRef, rEvidencePath, mEvidenceRef, operator, date,
                    candidateSha, jarSha, environment, value, issueRef, reason);
        }

        Evidence withIssue(String value) {
            return new Evidence(scenarioId, status, lEvidenceRef, rEvidencePath, mEvidenceRef, operator, date,
                    candidateSha, jarSha, environment, redacted, value, reason);
        }

        Evidence withReason(String value) {
            return new Evidence(scenarioId, status, lEvidenceRef, rEvidencePath, mEvidenceRef, operator, date,
                    candidateSha, jarSha, environment, redacted, issueRef, value);
        }

        Evidence withOperator(String value) {
            return new Evidence(scenarioId, status, lEvidenceRef, rEvidencePath, mEvidenceRef, value, date,
                    candidateSha, jarSha, environment, redacted, issueRef, reason);
        }
    }

    record Decision(String value, List<String> blockers) {
        Decision {
            blockers = List.copyOf(blockers);
        }
    }

    static String read(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException failure) {
            throw new IllegalStateException("cannot read " + path, failure);
        }
    }

    static String doc(String relative) {
        return read(ACCEPTANCE.resolve(relative));
    }

    static String resource(String name) {
        try (var stream = AcceptanceTestSupport.class.getResourceAsStream("/acceptance/" + name)) {
            if (stream == null) throw new IllegalStateException("missing test resource " + name);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException failure) {
            throw new IllegalStateException("cannot read test resource " + name, failure);
        }
    }

    private static List<String> dataLines(String text) {
        List<String> out = new ArrayList<>();
        for (String line : text.split("\n", -1)) {
            if (!line.isBlank() && !line.startsWith("#")) out.add(line);
        }
        return out;
    }

    static List<Scenario> scenarios() {
        List<String> lines = dataLines(resource("scenarios.psv"));
        List<Scenario> out = new ArrayList<>();
        for (int i = 1; i < lines.size(); i++) {
            String[] c = lines.get(i).split("\\|", -1);
            if (c.length != 8) throw new IllegalArgumentException("scenario row must have 8 columns: " + lines.get(i));
            out.add(new Scenario(c[0], c[1], c[2], Boolean.parseBoolean(c[3]), Boolean.parseBoolean(c[4]),
                    Boolean.parseBoolean(c[5]), c[6], c[7]));
        }
        return List.copyOf(out);
    }

    static List<Gate> gates() {
        List<String> lines = dataLines(resource("gates.psv"));
        List<Gate> out = new ArrayList<>();
        for (int i = 1; i < lines.size(); i++) {
            String[] c = lines.get(i).split("\\|", -1);
            if (c.length != 3) throw new IllegalArgumentException("gate row must have 3 columns: " + lines.get(i));
            out.add(new Gate(c[0], c[1], c[2]));
        }
        return List.copyOf(out);
    }

    /** Synthetic example for policy tests/docs; not a real acceptance record. */
    static Evidence exampleEvidence() {
        List<String> lines = dataLines(resource("evidence-example.psv"));
        String[] c = lines.get(1).split("\\|", -1);
        if (c.length != 13) throw new IllegalArgumentException("evidence example must have 13 columns");
        return new Evidence(c[0], Status.parse(c[1]), c[2], c[3], c[4], c[5], c[6], c[7], c[8], c[9],
                Boolean.parseBoolean(c[10]), c[11], c[12]);
    }

    static Evidence evidence(Scenario scenario, Status status) {
        return switch (status) {
            case PASS_R -> new Evidence(scenario.id(), Status.PASS_R,
                    "r2Test:com.gtnhrts.rts.acceptance.AcceptanceMatrixTest", "docs/r2/acceptance/evidence/synthetic/"
                    + scenario.id() + "/result.md", scenario.requiresM() ? "manual:synthetic-install-rollback" : "",
                    "synthetic-operator", "2026-01-01", "a".repeat(40), "b".repeat(64),
                    "GTNH 2.9.x; MC 1.7.10; Java 17; dedicated test save copy", true, "", "");
            case PASS_L -> new Evidence(scenario.id(), Status.PASS_L,
                    "r2Test:com.gtnhrts.rts.acceptance.AcceptanceMatrixTest", "", "", "", "", "", "", "", true,
                    "", "");
            case NOT_RUN -> new Evidence(scenario.id(), Status.NOT_RUN, "", "", "", "", "", "", "", "", true,
                    "", "not executed in the current candidate");
            case BLOCKED -> new Evidence(scenario.id(), Status.BLOCKED, "", "", "", "", "", "", "", "", true,
                    "", "blocked by unavailable real host");
            case FAIL -> new Evidence(scenario.id(), Status.FAIL,
                    "r2Test:com.gtnhrts.rts.acceptance.AcceptanceMatrixTest", "docs/r2/acceptance/evidence/"
                    + "synthetic/" + scenario.id() + "/result.md", "", "synthetic-operator", "2026-01-01",
                    "a".repeat(40), "b".repeat(64), "GTNH 2.9.x; MC 1.7.10; Java 17", true, "issue-#1",
                    "expected result mismatch");
        };
    }

    /** Validates one evidence record against the frozen 07 rules; returns human-readable problems. */
    static List<String> validate(Scenario scenario, Evidence evidence) {
        List<String> problems = new ArrayList<>();
        if (evidence == null) {
            problems.add("missing evidence record");
            return problems;
        }
        if (!evidence.scenarioId().equals(scenario.id())) problems.add("scenario id mismatch");
        switch (evidence.status()) {
            case PASS_R -> {
                if (!scenario.requiresR()) problems.add("PASS_R on a scenario that does not require R");
                if (!evidence.hasL()) problems.add("PASS_R requires L evidence reference");
                if (!evidence.hasR()) problems.add("PASS_R requires a real evidence path (L cannot replace R)");
                if (scenario.requiresM() && !evidence.hasM()) problems.add("this scenario also requires manual M evidence");
                if (!evidence.hasL()) problems.add("missing L evidence");
                requireText(problems, evidence.operator(), "operator");
                requireText(problems, evidence.date(), "date");
                requireText(problems, evidence.environment(), "environment");
                if (!SHA40.matcher(evidence.candidateSha()).matches()) problems.add("candidateSha must be 40 hex chars");
                if (!SHA64.matcher(evidence.jarSha()).matches()) problems.add("jarSha must be 64 hex chars");
                if (!evidence.redacted()) problems.add("real evidence must be reviewed as redacted");
            }
            case PASS_L -> {
                if (!evidence.hasL()) problems.add("PASS_L requires an L evidence reference");
            }
            case FAIL -> requireText(problems, evidence.issueRef(), "issue/fix reference for FAIL");
            case BLOCKED, NOT_RUN -> requireText(problems, evidence.reason(), "reason for " + evidence.status());
        }
        return List.copyOf(problems);
    }

    private static void requireText(List<String> problems, String value, String name) {
        if (value == null || value.isBlank()) problems.add("missing " + name);
    }

    /** Release decision never turns L into R; GO requires all mandatory evidence and all gates PASS. */
    static Decision evaluate(List<Scenario> scenarios, Map<String, Evidence> evidence, List<Gate> gates) {
        Objects.requireNonNull(scenarios, "scenarios");
        Objects.requireNonNull(evidence, "evidence");
        Objects.requireNonNull(gates, "gates");
        List<String> blockers = new ArrayList<>();
        for (Scenario scenario : scenarios) {
            Evidence record = evidence.get(scenario.id());
            if (record == null) {
                blockers.add(scenario.id() + " NOT_RUN: no evidence record");
                continue;
            }
            List<String> problems = validate(scenario, record);
            if (!problems.isEmpty()) {
                blockers.add(scenario.id() + ": " + String.join("; ", problems));
                continue;
            }
            boolean fullyVerified = record.status() == Status.PASS_R && scenario.requiresR() && record.hasL()
                    && record.hasR() && (!scenario.requiresM() || record.hasM());
            if (!fullyVerified) blockers.add(scenario.id() + " not PASS_R (" + record.status() + ")");
        }
        for (Gate gate : gates) {
            if (!"PASS".equals(gate.status())) blockers.add(gate.gate() + " " + gate.status());
        }
        return new Decision(blockers.isEmpty() ? "GO" : "NO_GO", blockers);
    }

    static Map<String, Evidence> evidenceMap(List<Scenario> scenarios, Status status) {
        Map<String, Evidence> map = new LinkedHashMap<>();
        for (Scenario scenario : scenarios) map.put(scenario.id(), evidence(scenario, status));
        return map;
    }

    static List<Gate> gatesWithStatus(List<Gate> gates, String status) {
        List<Gate> out = new ArrayList<>();
        for (Gate gate : gates) out.add(new Gate(gate.gate(), gate.title(), status));
        return List.copyOf(out);
    }
}
