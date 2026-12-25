package com.gtnhrts.rts.architect.structure;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.FormationIssue;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.archcore.structure.StructureTemplate;
import java.util.*;

/** Pure maintenance acceptance from read-only controller facts; never repairs or opens maintenance hatches. */
public final class MaintenanceChecker {
    private MaintenanceChecker() { }
    public static MaintenanceReport check(GtControllerState controller, StructureTemplate template) {
        GridPos origin = new GridPos(0, 0, 0);
        if (controller == null) return new MaintenanceReport(MaintenanceState.UNKNOWN,
                List.of(new FormationIssue(StructureCodes.MAINTENANCE_UNKNOWN, origin, "controller_null")), "maintenance=UNKNOWN:011");
        String head = "template=" + (template == null ? "" : template.templateId()) + " machine=" + controller.machineId()
                + " gt=" + controller.gtVersion();
        if (!controller.readable() || !controller.supported() || template == null || template.variable()
                || controller.formedFlag() != TriState.YES)
            return new MaintenanceReport(MaintenanceState.UNKNOWN,
                    List.of(new FormationIssue(StructureCodes.MAINTENANCE_UNKNOWN, origin, "maintenance_unreadable_or_structure_unformed")),
                    head + " formed=" + controller.formedFlag() + " result=UNKNOWN:011");
        if (controller.maintenanceDue() == TriState.UNKNOWN)
            return new MaintenanceReport(MaintenanceState.UNKNOWN,
                    List.of(new FormationIssue(StructureCodes.MAINTENANCE_UNKNOWN, origin, "maintenance_due_unknown")),
                    head + " maintenance=UNKNOWN result=UNKNOWN:011");
        if (controller.maintenanceDue() == TriState.YES || !controller.maintenanceProblems().isEmpty())
            return new MaintenanceReport(MaintenanceState.DUE,
                    List.of(new FormationIssue(StructureCodes.MAINTENANCE_DUE, origin,
                            "maintenance_due_problems=" + controller.maintenanceProblems().size())),
                    head + " maintenance=" + controller.maintenanceDue() + " problems=" + controller.maintenanceProblems().size() + " result=DUE:010");
        return new MaintenanceReport(MaintenanceState.OK, List.of(), head + " maintenance=NO problems=0 result=OK");
    }
    public static MaintenanceReport check(GtControllerState controller, StructureTemplate template, boolean maintenanceModeNone) {
        if (maintenanceModeNone && controller != null && controller.readable() && controller.supported()
                && controller.formedFlag() == TriState.YES)
            return new MaintenanceReport(MaintenanceState.OK, List.of(),
                    "template=" + (template == null ? "" : template.templateId()) + " machine=" + controller.machineId() + " mode=NONE result=OK");
        return check(controller, template);
    }
}
