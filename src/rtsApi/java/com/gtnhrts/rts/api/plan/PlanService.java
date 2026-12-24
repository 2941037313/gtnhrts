package com.gtnhrts.rts.api.plan;

/** Read-only/compute planning port; preview/submit never create reservations or world changes. */
public interface PlanService {

    Plan preview(PlanRequest request);

    Plan submit(PlanRequest latestRequest, PlanId previewId);

    PlanStatus status(PlanId id);

    void cancel(PlanId id);
}
