package com.gtnhrts.rts.addons.crops.exec;

/** Fail-closed site/ownership/presentation guard; UNSAFE dominates BLOCKED which dominates READY. */
public final class CropExecSafety {
    public enum Level { READY, BLOCKED, UNSAFE }
    public record Verdict(Level level, String code, String detail) {
        public boolean ready() { return level == Level.READY; }
    }
    private CropExecSafety() { }
    public static Verdict assess(CropWorldActions.FieldInspection inspection, CropExecArgs args) {
        if (inspection == null) return new Verdict(Level.UNSAFE, CropExecDiagnostics.RECEIPT_UNCONFIRMED,
                "inspection-unavailable");
        if (!inspection.loaded()) {
            return new Verdict(Level.UNSAFE, CropExecDiagnostics.DANGEROUS_SITE, "field-unloaded-or-unknown");
        }
        if (inspection.cells().isEmpty()) {
            return new Verdict(Level.UNSAFE, CropExecDiagnostics.DANGEROUS_SITE, "no-site-cells");
        }
        for (CropWorldActions.CellObservation cell : inspection.cells()) {
            if (!cell.loaded()) return new Verdict(Level.UNSAFE, CropExecDiagnostics.DANGEROUS_SITE,
                    "cell-unloaded-or-unknown");
            if (cell.dangerous() || !cell.standingAvailable() || !cell.withinReach()) {
                return new Verdict(Level.UNSAFE, CropExecDiagnostics.DANGEROUS_SITE, "unsafe-site-or-no-stand");
            }
        }
        if (!inspection.planned() || !inspection.fieldId().equals(args.fieldId())) {
            return new Verdict(Level.BLOCKED, CropExecDiagnostics.NOT_PLANNED_TARGET, "field-not-planned");
        }
        for (CropWorldActions.CellObservation cell : inspection.cells()) {
            if (cell.buildingOrDisplay() || cell.displayCrop()) {
                return new Verdict(Level.BLOCKED, CropExecDiagnostics.NOT_PLANNED_TARGET,
                        "building-or-display-protected");
            }
            if (cell.occupiedByOther()) {
                return new Verdict(Level.BLOCKED, CropExecDiagnostics.NOT_PLANNED_TARGET,
                        "other-task-or-player-occupied");
            }
            if (!cell.planned()) {
                return new Verdict(Level.BLOCKED, CropExecDiagnostics.NOT_PLANNED_TARGET, "cell-not-planned");
            }
        }
        return new Verdict(Level.READY, "", "site-ready");
    }
}
