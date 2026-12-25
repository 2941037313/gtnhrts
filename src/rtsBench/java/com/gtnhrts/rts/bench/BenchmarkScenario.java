package com.gtnhrts.rts.bench;

/** Frozen benchmark identifiers; scenarios are fixed input workloads, not PR wall-clock gates. */
public enum BenchmarkScenario {
    B1("B1", "PTFE planning / alternatives / probability / fluid", "ns/plan"),
    B2("B2", "Cost ranking alternatives, recycle and infeasible routes", "ns/rank"),
    B3("B3", "Planning budget exhaustion (nodes / time)", "ns/guard-run"),
    B4("B4", "Search index and mixed queries (10k items + fluids/machines)", "ns/query"),
    B5("B5", "Blueprint transform / array / site diff", "ns/workload"),
    B6("B6", "Wiring route on 100x100x20 site with obstacle", "ns/route"),
    B7("B7", "Synthetic UI layout and hit model (500 tasks / 100 queue / 10k stock)", "ns/layout"),
    B8("B8", "Long task cooperative cancellation and frozen snapshot", "ns/cancel-run");

    public final String id;
    public final String title;
    public final String unit;
    BenchmarkScenario(String id, String title, String unit) {
        this.id = id; this.title = title; this.unit = unit;
    }
    public static BenchmarkScenario parse(String value) {
        for (BenchmarkScenario scenario : values()) if (scenario.name().equalsIgnoreCase(value) || scenario.id.equalsIgnoreCase(value)) return scenario;
        throw new IllegalArgumentException("unknown scenario: " + value);
    }
}
