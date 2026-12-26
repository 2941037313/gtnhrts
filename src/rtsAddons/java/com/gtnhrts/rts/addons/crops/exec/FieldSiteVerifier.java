package com.gtnhrts.rts.addons.crops.exec;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Read-only field-site classification; missing is repairable by build_field, unknown never is. */
public final class FieldSiteVerifier {
    public enum Fact { OK, MISSING, UNKNOWN }
    public record Report(Map<String, Fact> checks, List<String> missing, boolean allOk, boolean hasUnknown) {
        public Report {
            checks = Collections.unmodifiableMap(new LinkedHashMap<>(checks));
            missing = List.copyOf(missing);
        }
    }
    private FieldSiteVerifier() { }
    public static Report verify(CropWorldActions.FieldInspection inspection) {
        LinkedHashMap<String, Fact> checks = new LinkedHashMap<>();
        List<String> missing = new ArrayList<>();
        boolean unknown = false;
        if (inspection == null || inspection.cells().isEmpty()) {
            for (String key : List.of("soil", "water", "light", "keyBlock", "obstruction")) checks.put(key, Fact.UNKNOWN);
            return new Report(checks, List.of("no-cells"), false, true);
        }
        boolean allOk = true;
        for (CropWorldActions.CellObservation cell : inspection.cells()) {
            LinkedHashMap<String, Fact> one = new LinkedHashMap<>();
            if (!cell.loaded()) {
                for (String key : List.of("soil", "water", "light", "keyBlock", "obstruction")) one.put(key, Fact.UNKNOWN);
            } else {
                one.put("soil", fact(cell.soilOk()));
                one.put("water", fact(cell.waterOk()));
                one.put("light", fact(cell.lightOk()));
                one.put("keyBlock", fact(cell.keyBlockOk()));
                one.put("obstruction", cell.obstruction() ? Fact.MISSING : Fact.OK);
            }
            for (Map.Entry<String, Fact> entry : one.entrySet()) {
                if (entry.getValue() != Fact.OK) allOk = false;
                if (entry.getValue() == Fact.UNKNOWN) unknown = true;
                if (entry.getValue() == Fact.MISSING && !missing.contains(entry.getKey())) missing.add(entry.getKey());
                Fact prior = checks.get(entry.getKey());
                if (prior == null || prior == Fact.OK) checks.put(entry.getKey(), entry.getValue());
                else if (prior != entry.getValue() && entry.getValue() != Fact.OK) {
                    checks.put(entry.getKey(), prior == Fact.UNKNOWN || entry.getValue() == Fact.UNKNOWN
                            ? Fact.UNKNOWN : entry.getValue());
                }
            }
        }
        return new Report(checks, missing, allOk && missing.isEmpty(), unknown);
    }
    private static Fact fact(boolean value) { return value ? Fact.OK : Fact.MISSING; }
}
