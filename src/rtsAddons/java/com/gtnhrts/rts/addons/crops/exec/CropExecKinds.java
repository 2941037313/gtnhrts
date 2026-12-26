package com.gtnhrts.rts.addons.crops.exec;

import com.gtnhrts.rts.api.core.InstructionHandler;
import java.util.List;
import java.util.Set;

/** Five frozen crops instruction kinds, argument/evidence keys and the unique handler registry. */
public final class CropExecKinds {
    public static final String BUILD_FIELD = "crops.build_field";
    public static final String PLANT = "crops.plant";
    public static final String HARVEST = "crops.harvest";
    public static final String REPLENISH_PARENT = "crops.replenish_parent";
    public static final String CLEAR = "crops.clear";
    public static final Set<String> ALL = Set.of(BUILD_FIELD, PLANT, HARVEST, REPLENISH_PARENT, CLEAR);
    public static final Set<String> ARG_KEYS = Set.of("fieldId", "origin", "radius", "requirementSet", "pos",
            "seedToken", "parentSlot", "expectedSpecies", "collectTo", "reason", "allowShovel");
    public static final Set<String> EVIDENCE_KEYS = Set.of(CropExecEvidence.FIELD_ID, CropExecEvidence.CHECKED,
            CropExecEvidence.PLACED, CropExecEvidence.PLANTED, CropExecEvidence.HARVESTED, CropExecEvidence.SEED_KEY,
            CropExecEvidence.SPECIES, CropExecEvidence.DROPS_SEEN, CropExecEvidence.STORED, CropExecEvidence.CLEARED,
            CropExecEvidence.TOOL_REMAINING, CropExecEvidence.CONFIRMED_AMOUNT, CropExecEvidence.LOST_AMOUNT,
            CropExecEvidence.RECEIPT_IDS);
    private CropExecKinds() { }
    public static boolean isKind(String kind) { return kind != null && ALL.contains(kind); }
    /** Fresh single-kind handlers; registration belongs to the optional crops module assembly point. */
    public static List<InstructionHandler> handlers() {
        return List.of(new CropExecHandler(BUILD_FIELD), new CropExecHandler(PLANT),
                new CropExecHandler(HARVEST), new CropExecHandler(REPLENISH_PARENT), new CropExecHandler(CLEAR));
    }
}
