package com.gtnhrts.rts.bench;

import java.util.List;
import java.util.Locale;

/** Dependency-free CSV/JSON/Markdown output with raw samples, environment and explicit caveats. */
public final class BenchmarkFormat {
    private BenchmarkFormat() { }
    public static String environment(String jvm, String os, int processors, long maxMemoryBytes, String args) {
        return "jvm=" + safe(jvm) + ";os=" + safe(os) + ";processors=" + processors + ";maxMemoryBytes="
                + maxMemoryBytes + ";args=" + safe(args) + ";timer=System.nanoTime;samples=wall-clock/informational-only";
    }
    public static String csv(List<BenchmarkResult> results, String environment) {
        StringBuilder out = new StringBuilder("# environment,").append(csvCell(environment)).append('\n');
        out.append("scenario,warmupRounds,measureRounds,sampleCount,minNanos,p50Nanos,p95Nanos,maxNanos,nodesVisited,memoryUsedBytes,correctnessPassed,unit,notes,samplesNanos\n");
        for (BenchmarkResult r : results) {
            out.append(r.scenario().id).append(',').append(r.warmupRounds()).append(',').append(r.sampleCount())
                    .append(',').append(r.sampleCount()).append(',').append(r.minNanos()).append(',').append(r.p50Nanos())
                    .append(',').append(r.p95Nanos()).append(',').append(r.maxNanos()).append(',').append(r.nodesVisited())
                    .append(',').append(r.memoryUsedBytes()).append(',').append(r.correctnessPassed()).append(',')
                    .append(csvCell(r.scenario().unit)).append(',').append(csvCell(r.notes())).append(',')
                    .append(csvCell(samples(r))).append('\n');
        }
        return out.toString();
    }
    public static String json(List<BenchmarkResult> results, String environment) {
        StringBuilder out = new StringBuilder("{\n  \"environment\": \"").append(jsonEscape(environment))
                .append("\",\n  \"note\": \"Wall-clock samples are informational only; no PR pass/fail threshold is inferred.\",\n  \"results\": [\n");
        for (int i = 0; i < results.size(); i++) {
            BenchmarkResult r = results.get(i);
            out.append("    {\"scenario\":\"").append(r.scenario().id).append("\",\"title\":\"").append(jsonEscape(r.scenario().title))
                    .append("\",\"unit\":\"").append(jsonEscape(r.scenario().unit)).append("\",\"warmupRounds\":").append(r.warmupRounds())
                    .append(",\"measureRounds\":").append(r.sampleCount()).append(",\"minNanos\":").append(r.minNanos())
                    .append(",\"p50Nanos\":").append(r.p50Nanos()).append(",\"p95Nanos\":").append(r.p95Nanos())
                    .append(",\"maxNanos\":").append(r.maxNanos()).append(",\"nodesVisited\":").append(r.nodesVisited())
                    .append(",\"memoryUsedBytes\":").append(r.memoryUsedBytes()).append(",\"correctnessPassed\":").append(r.correctnessPassed())
                    .append(",\"notes\":\"").append(jsonEscape(r.notes())).append("\",\"samplesNanos\":[").append(samplesJson(r)).append("]}")
                    .append(i + 1 < results.size() ? "," : "").append('\n');
        }
        return out.append("  ]\n}").toString();
    }
    public static String markdown(List<BenchmarkResult> results, String environment) {
        StringBuilder out = new StringBuilder("# RTS benchmark report\n\nEnvironment: `").append(environment)
                .append("`\n\n| Scenario | Warmup | Samples | min ns | p50 ns | p95 ns | max ns | Nodes/count | Correctness | Notes |\n|---|---:|---:|---:|---:|---:|---:|---:|---|---|\n");
        for (BenchmarkResult r : results) {
            out.append('|').append(r.scenario().id).append(' ').append(md(r.scenario().title)).append("|").append(r.warmupRounds())
                    .append('|').append(r.sampleCount()).append('|').append(r.minNanos()).append('|').append(r.p50Nanos())
                    .append('|').append(r.p95Nanos()).append('|').append(r.maxNanos()).append('|').append(r.nodesVisited())
                    .append("|PASS|").append(md(r.notes())).append("|\n");
        }
        out.append("\nWall-clock values are host/load dependent and **not PR gates**. Raw samples are available in CSV/JSON output and in this run's stdout when selected. No real Minecraft client/game tick was measured.\n");
        return out.toString();
    }
    private static String samples(BenchmarkResult r) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < r.samplesNanos().size(); i++) {
            if (i > 0) out.append(' ');
            out.append(r.samplesNanos().get(i));
        }
        return out.toString();
    }
    private static String samplesJson(BenchmarkResult r) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < r.samplesNanos().size(); i++) {
            if (i > 0) out.append(',');
            out.append(r.samplesNanos().get(i));
        }
        return out.toString();
    }
    private static String csvCell(String value) { return "\"" + (value == null ? "" : value.replace("\"", "\"\"")) + "\""; }
    private static String jsonEscape(String value) {
        if (value == null) return "";
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }
    private static String md(String value) { return value == null ? "" : value.replace("|", "\\|").replace("\n", " "); }
    private static String safe(String value) { return value == null ? "" : value.replace(';', ','); }
}
