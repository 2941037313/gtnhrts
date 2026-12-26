package com.gtnhrts.rts.addons.research.thaum;

import java.util.List;
import java.util.Objects;

/**
 * Informational progress/plan draft for one caller-owned scope. It is never auto-executed on
 * load or startup and contains no tokens, player data, hidden nodes or exception text.
 */
public record ResearchDraft(String scope, String paperId, long paperRevision, ResearchPlanStatus planStatus,
        List<ResearchMove> remainingMoves, int executedMoves, String messageKey) {
    public ResearchDraft {
        scope = ResearchIds.scope(scope);
        paperId = ResearchIds.paperId(paperId, "paperId");
        if (paperRevision < 0L || executedMoves < 0) throw new IllegalArgumentException("negative draft counter");
        Objects.requireNonNull(planStatus, "planStatus");
        remainingMoves = List.copyOf(Objects.requireNonNull(remainingMoves, "remainingMoves"));
        messageKey = ResearchIds.text(messageKey, "messageKey", 160);
        if (planStatus != ResearchPlanStatus.READY && planStatus != ResearchPlanStatus.COMPLETE)
            throw new IllegalArgumentException("only a verified READY/COMPLETE checkpoint can be stored");
        if (planStatus == ResearchPlanStatus.READY && remainingMoves.isEmpty())
            throw new IllegalArgumentException("READY draft needs remaining moves");
        if (planStatus == ResearchPlanStatus.COMPLETE && !remainingMoves.isEmpty())
            throw new IllegalArgumentException("COMPLETE draft cannot carry moves");
    }
}
