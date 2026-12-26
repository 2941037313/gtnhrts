package com.gtnhrts.rts.addons.research.thaum;

final class FakeResearchWorld implements ResearchObservationSource, ResearchInteractionPort {
    ResearchObservation observation;
    ResearchReadResult forcedRead;
    boolean throwOnRead, throwOnApply, failReadBackAfterAction, applyState = true;
    ResearchInteractionPort.ActionStatus actionStatus = ResearchInteractionPort.ActionStatus.APPLIED;
    ResearchObservation replacementAfterAction;
    int readCalls, applyCalls;
    ResearchMove lastMove;
    ResearchObservation lastBefore;

    FakeResearchWorld(ResearchObservation initial) { observation = initial; }

    @Override public ResearchReadResult read() {
        readCalls++;
        if (throwOnRead) throw new IllegalStateException("fixture-secret-read-text");
        if (forcedRead != null) return forcedRead;
        if (failReadBackAfterAction && applyCalls > 0)
            return ResearchReadResult.unavailable(ResearchReadResult.Status.UNREADABLE, "rts.research.thaum.reason.unavailable");
        return ResearchReadResult.ready(observation);
    }

    @Override public ActionResult apply(ResearchMove move, ResearchObservation before) {
        applyCalls++;
        lastMove = move;
        lastBefore = before;
        if (throwOnApply) throw new IllegalStateException("fixture-secret-apply-text");
        if (actionStatus == ResearchInteractionPort.ActionStatus.APPLIED && applyState) {
            observation = replacementAfterAction != null ? replacementAfterAction : ResearchModel.apply(observation, move);
        }
        return new ActionResult(actionStatus, "");
    }
}
