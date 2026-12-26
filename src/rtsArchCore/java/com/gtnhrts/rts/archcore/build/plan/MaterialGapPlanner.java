package com.gtnhrts.rts.archcore.build.plan;

import com.gtnhrts.rts.api.plan.Goal;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.archcore.projection.ProjectionModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Pure material-gap planner: copies P087 maps, never deducts stock or opens reservations/claims. */
public final class MaterialGapPlanner {
    public MaterialGapPlan compute(WorkOrderRequest request, List<BuildStage> stages) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(stages, "stages");
        ProjectionModel model = request.projection();
        boolean known = model.materialKnown() && !model.stale();
        if (!known)
            return new MaterialGapPlan(false, model.required(), model.available(), model.missing(),
                    List.of(), List.of());
        List<MaterialGap> gaps = new ArrayList<>();
        List<ProductionNeed> needs = new ArrayList<>();
        for (Map.Entry<ItemKey, Integer> entry : model.missing().entrySet()) {
            ItemKey key = entry.getKey();
            int missing = entry.getValue();
            if (missing <= 0) continue;
            int required = model.required().getOrDefault(key, 0);
            int available = model.available().getOrDefault(key, 0);
            List<Integer> stageIndexes = new ArrayList<>();
            for (BuildStage stage : stages)
                if (stage.materialCost().getOrDefault(key, 0) > 0) stageIndexes.add(stage.index());
            gaps.add(new MaterialGap(key, required, available, missing, stageIndexes));
            needs.add(new ProductionNeed(key, missing, new Goal(key, missing), stageIndexes));
        }
        return new MaterialGapPlan(true, model.required(), model.available(), model.missing(), gaps, needs);
    }
}
