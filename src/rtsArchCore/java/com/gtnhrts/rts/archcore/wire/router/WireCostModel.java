package com.gtnhrts.rts.archcore.wire.router;

/** Integer-only route costs; heuristicStep never exceeds the cheapest possible step. */
public record WireCostModel(int stepNew, int stepReuse, int bend, int junction, int crossJunction,
        int heuristicStep) {
    public WireCostModel {
        if (stepNew < 0 || stepReuse < 0 || bend < 0 || junction < 0 || crossJunction < 0 || heuristicStep < 0
                || heuristicStep > stepReuse) {
            throw new IllegalArgumentException("non-negative costs and admissible heuristic are required");
        }
    }

    public static WireCostModel standard() {
        return new WireCostModel(10, 4, 15, 20, 25, 4);
    }

    public int step(boolean reused) {
        return reused ? stepReuse : stepNew;
    }
}
