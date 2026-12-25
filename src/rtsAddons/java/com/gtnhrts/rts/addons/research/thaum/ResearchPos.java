package com.gtnhrts.rts.addons.research.thaum;

/**
 * A visible cell coordinate on the current research paper. It is not a world BlockPos and no
 * neighbour offset is assumed: all adjacency comes from {@link ResearchPaper#links()}.
 */
public record ResearchPos(int q, int r) implements Comparable<ResearchPos> {
    @Override public int compareTo(ResearchPos other) {
        int byQ = Integer.compare(q, other.q);
        return byQ != 0 ? byQ : Integer.compare(r, other.r);
    }

    @Override public String toString() { return q + "," + r; }
}
