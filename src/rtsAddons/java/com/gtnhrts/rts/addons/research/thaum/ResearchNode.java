package com.gtnhrts.rts.addons.research.thaum;

import java.util.Objects;

/**
 * One node read from the visible paper. BLOCKED nodes occupy a cell without an aspect and can
 * never be used or replaced; {@code used} is retained observation state and does not grant any
 * action or alter the proven goal rule.
 */
public record ResearchNode(ResearchPos pos, ResearchNodeType type, String aspectId, boolean used) {
    public ResearchNode {
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(type, "type");
        if (aspectId == null) aspectId = "";
        if (type == ResearchNodeType.BLOCKED) {
            if (!aspectId.isEmpty() || used) throw new IllegalArgumentException("BLOCKED node has no aspect and cannot be used");
        } else {
            ResearchIds.aspect(aspectId, "aspectId");
        }
    }

    public boolean occupied() { return type != ResearchNodeType.BLOCKED; }
}
