package com.gtnhrts.rts.addons.crops.plan;

import com.gtnhrts.rts.addons.crops.model.CropCatalog;
import java.util.Objects;

public record CropPlanRequest(CropGoal goal, CropStock stock, CropFieldModel fields, CropPolicy policy,
        CropCatalog catalog) {
    public CropPlanRequest {
        Objects.requireNonNull(goal, "goal");
        Objects.requireNonNull(stock, "stock");
        Objects.requireNonNull(fields, "fields");
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(catalog, "catalog");
    }
}
