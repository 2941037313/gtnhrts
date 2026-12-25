package com.gtnhrts.rts.bench;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Standalone greeting-free benchmark entry for `r2Bench`; outputs report only, never fails PRs on wall time. */
public final class RtsBenchmarkMain {
    private RtsBenchmarkMain() { }
    public static void main(String[] args) throws Exception {
        int warmup = 3, measure = 10;
        String outputDir = null, format = "md";
        Set<BenchmarkScenario> selected = EnumSet.noneOf(BenchmarkScenario.class);
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--scenario" -> {
                    if (++i >= args.length) throw new IllegalArgumentException("--scenario needs id(s)");
                    for (String id : args[i].split(",")) selected.add(BenchmarkScenario.parse(id.trim()));
                }
                case "--out" -> outputDir = ++i < args.length ? args[i] : null;
                case "--format" -> format = ++i < args.length ? args[i].toLowerCase(Locale.ROOT) : "md";
                case "--warmup" -> warmup = Integer.parseInt(args[++i]);
                case "--measure" -> measure = Integer.parseInt(args[++i]);
                default -> throw new IllegalArgumentException("unknown argument: " + arg);
            }
        }
        if (warmup < 3 || measure < 10) throw new IllegalArgumentException("warmup >= 3 and measure >= 10 required");
        if (!List.of("md", "csv", "json").contains(format)) throw new IllegalArgumentException("format md|csv|json required");
        if (selected.isEmpty()) selected.addAll(EnumSet.allOf(BenchmarkScenario.class));
        // The fixed input files are the human-readable source of the harness parameters. The
        // planning config supplies the common fixed rounds/seed; workloads assert their frozen
        // dimensions so changing a file cannot silently change a scenario without review.
        JsonObject planning = readResource("/bench/planning/ptfe.json");
        JsonObject blueprint = readResource("/bench/blueprint/grid.json");
        JsonObject wiring = readResource("/bench/wiring/grid.json");
        if (!planning.get("schema").getAsString().equals("rts-bench-planning-v1")
                || !blueprint.get("schema").getAsString().equals("rts-bench-blueprint-v1")
                || !wiring.get("schema").getAsString().equals("rts-bench-wiring-v1"))
            throw new IllegalStateException("unsupported fixed benchmark input schema");
        if (args.length == 0) { warmup = planning.get("warmupRounds").getAsInt(); measure = planning.get("measureRounds").getAsInt(); }
        String environment = BenchmarkFormat.environment(System.getProperty("java.version") + "/" + System.getProperty("java.vendor"),
                System.getProperty("os.name") + "/" + System.getProperty("os.arch"), Runtime.getRuntime().availableProcessors(),
                Runtime.getRuntime().maxMemory(), String.join(" ", args));
        List<BenchmarkResult> results = new ArrayList<>();
        for (BenchmarkScenario scenario : BenchmarkScenario.values()) {
            if (!selected.contains(scenario)) continue;
            Runtime rt = Runtime.getRuntime();
            long before = rt.totalMemory() - rt.freeMemory();
            BenchmarkResult result = switch (scenario) {
                case B1 -> PlanningBench.b1(warmup, measure, environment);
                case B2 -> PlanningBench.b2(warmup, measure, environment);
                case B3 -> PlanningBench.b3(warmup, measure, environment);
                case B4 -> SearchBench.b4(warmup, measure, environment);
                case B5 -> BlueprintBench.b5(warmup, measure, environment);
                case B6 -> WiringBench.b6(warmup, measure, environment);
                case B7 -> UiLayoutBench.b7(warmup, measure, environment);
                case B8 -> PlanningBench.b8(warmup, measure, environment);
            };
            long after = rt.totalMemory() - rt.freeMemory();
            results.add(result.withMemoryUsedBytes(Math.max(0L, after - before)));
        }
        String report = switch (format) {
            case "json" -> BenchmarkFormat.json(results, environment);
            case "csv" -> BenchmarkFormat.csv(results, environment);
            default -> BenchmarkFormat.markdown(results, environment);
        };
        System.out.print(report);
        if (outputDir != null) {
            Path dir = Paths.get(outputDir);
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("rts-bench.md"), BenchmarkFormat.markdown(results, environment), StandardCharsets.UTF_8);
            Files.writeString(dir.resolve("rts-bench.csv"), BenchmarkFormat.csv(results, environment), StandardCharsets.UTF_8);
            Files.writeString(dir.resolve("rts-bench.json"), BenchmarkFormat.json(results, environment), StandardCharsets.UTF_8);
        }
    }
    private static JsonObject readResource(String name) throws IOException {
        try (InputStream in = RtsBenchmarkMain.class.getResourceAsStream(name)) {
            if (in == null) throw new IllegalStateException("missing fixed benchmark input: " + name);
            JsonElement parsed = new JsonParser().parse(new InputStreamReader(in, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) throw new IllegalStateException("benchmark input is not an object: " + name);
            return parsed.getAsJsonObject();
        }
    }
}
