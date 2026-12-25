package com.gtnhrts.rts.addons.research.thaum;

import java.util.Objects;

/** Undirected connectivity evidence for two visible paper cells; input order is canonicalised. */
public record ResearchLink(ResearchPos a, ResearchPos b) implements Comparable<ResearchLink> {
    public ResearchLink {
        Objects.requireNonNull(a, "a");
        Objects.requireNonNull(b, "b");
        if (a.equals(b)) throw new IllegalArgumentException("a link needs two different cells");
        if (b.compareTo(a) < 0) {
            ResearchPos swap = a;
            a = b;
            b = swap;
        }
    }

    @Override public int compareTo(ResearchLink other) {
        int byA = a.compareTo(other.a);
        return byA != 0 ? byA : b.compareTo(other.b);
    }
}
