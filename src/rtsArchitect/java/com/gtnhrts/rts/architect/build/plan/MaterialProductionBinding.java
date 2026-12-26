package com.gtnhrts.rts.architect.build.plan;

import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.archcore.build.plan.ProductionNeed;
import java.util.Map;

/**
 * P073/P065-owned production child kind/title/params binding. P089 supplies the five frozen
 * parameter keys (orderId/materialKey/materialAmount/goalKey/goalAmount); the binding returns its
 * own kind, title and additional params. P089 never hardcodes a production task kind or driver.
 */
public interface MaterialProductionBinding {
    String PARAM_ORDER_ID = "orderId";
    String PARAM_MATERIAL_KEY = "materialKey";
    String PARAM_MATERIAL_AMOUNT = "materialAmount";
    String PARAM_GOAL_KEY = "goalKey";
    String PARAM_GOAL_AMOUNT = "goalAmount";

    TaskKind taskKind();

    String titleKey();

    Map<String, String> params(ProductionNeed need, String orderId);
}
