package com.gtnhrts.rts.autocore.machine;

import com.gtnhrts.rts.api.machine.Evidence;
import com.gtnhrts.rts.api.machine.MachineCapability;
import com.gtnhrts.rts.api.machine.MachineSpec;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.TriState;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Pure capability resolver. It combines only the catalog spec, a live reading and the
 * observation confidence; it never reads the world or guesses missing values.
 */
public final class MachineCapabilityResolver {

    private MachineCapabilityResolver() {
    }

    public static MachineCapabilityResult resolve(MachineCatalogEntry entry, MachineReading reading,
            Observation observation) {
        Objects.requireNonNull(entry, "entry");
        Objects.requireNonNull(reading, "reading");
        Objects.requireNonNull(observation, "observation");
        MachineSpec spec = entry.spec();
        String node = entry.machineId();
        List<String> missing = new ArrayList<>();
        List<PlanDiagnostic> issues = new ArrayList<>();

        int tier = 0;
        if (reading.tier() == null) {
            missing.add("tier");
        } else {
            tier = reading.tier();
            if (tier > spec.maxTier()) {
                issues.add(MachineDiagnostics.diagnostic(MachineDiagnostics.MISSING_CAPABILITY,
                        PlanSeverity.WARN, MachineDiagnostics.TIER_OUT_OF_SPEC, node,
                        Map.of("tier", tier, "maxTier", spec.maxTier())));
            }
        }

        int heatK = 0;
        if (reading.heatK() != null) {
            heatK = reading.heatK();
            if (heatK > spec.maxHeatK()) {
                issues.add(mismatch(node, "heatK", heatK, spec.maxHeatK()));
            }
        } else if (spec.maxHeatK() > 0) {
            missing.add("heatK");
        }

        boolean clean = false;
        if (spec.cleanroomCapable()) {
            if (reading.cleanroom() == TriState.UNKNOWN) {
                missing.add("cleanroom");
            } else if (reading.cleanroom() == TriState.YES) {
                clean = true;
            }
        }

        Set<Integer> circuits = Collections.emptySet();
        if (spec.circuitCapable()) {
            if (reading.circuits() == null) {
                missing.add("circuits");
            } else {
                TreeSet<Integer> accepted = new TreeSet<>();
                for (Integer config : reading.circuits()) {
                    if (entry.circuitRange().contains(config)) {
                        accepted.add(config);
                    }
                }
                circuits = Collections.unmodifiableSet(new LinkedHashSet<>(accepted));
            }
        }

        int itemIn = resolveCount(node, "itemInSlots", reading.itemInSlots(), spec.itemInSlots(),
                missing, issues);
        int itemOut = resolveCount(node, "itemOutSlots", reading.itemOutSlots(), spec.itemOutSlots(),
                missing, issues);
        int fluidIn = resolveCount(node, "fluidInSlots", reading.fluidInSlots(), spec.fluidInSlots(),
                missing, issues);
        int fluidOut = resolveCount(node, "fluidOutSlots", reading.fluidOutSlots(),
                spec.fluidOutSlots(), missing, issues);
        int fluidInCap = resolveCount(node, "fluidInCapMb", reading.fluidInCapMb(),
                spec.fluidInCapMb(), missing, issues);
        int fluidOutCap = resolveCount(node, "fluidOutCapMb", reading.fluidOutCapMb(),
                spec.fluidOutCapMb(), missing, issues);

        boolean powered = false;
        if (entry.powerKind() == MachinePowerKind.NONE) {
            powered = true;
        } else if (reading.powered() == TriState.YES) {
            powered = true;
        } else if (reading.powered() == TriState.NO) {
            issues.add(MachineDiagnostics.diagnostic(MachineDiagnostics.MISSING_CAPABILITY,
                    PlanSeverity.WARN, MachineDiagnostics.NOT_POWERED, node, Map.of()));
        } else {
            missing.add("powered");
        }

        TriState structure = structureState(entry, reading);
        if (entry.requiresStructure() && structure == TriState.UNKNOWN) {
            missing.add("structure");
        }
        TriState maintenance = maintenanceState(entry, reading);
        if (entry.maintenanceMode() == MachineCatalogEntry.MaintenanceMode.REQUIRED
                && maintenance == TriState.UNKNOWN) {
            missing.add("maintenance");
        }
        if (!missing.isEmpty()) {
            issues.add(MachineDiagnostics.diagnostic(MachineDiagnostics.MISSING_CAPABILITY,
                    PlanSeverity.WARN, MachineDiagnostics.UNREADABLE_FIELDS, node,
                    Map.of("fields", String.join(",", missing))));
        }
        Confidence confidence = observation.confidence();
        boolean observationSupportsConfirmation = confidence == Confidence.CONFIRMED
                || confidence == Confidence.OBSERVED;
        if (!observationSupportsConfirmation) {
            issues.add(MachineDiagnostics.diagnostic(MachineDiagnostics.MISSING_CAPABILITY,
                    PlanSeverity.WARN, MachineDiagnostics.OBSERVATION_UNVERIFIED, node, Map.of()));
        }

        Evidence evidence;
        if (!reading.hasLiveEvidence()) {
            evidence = Evidence.UNKNOWN;
        } else if (!missing.isEmpty() || !issues.isEmpty()) {
            evidence = Evidence.UNVERIFIED;
        } else {
            evidence = Evidence.CONFIRMED;
        }

        boolean active = reading.active() == TriState.YES;
        MachineCapability capability = new MachineCapability(tier, heatK, clean, circuits, itemIn,
                itemOut, fluidIn, fluidOut, fluidInCap, powered, Set.of(spec.machineGroup()),
                evidence);
        return new MachineCapabilityResult(capability, evidence, issues);
    }

    public static TriState structureState(MachineCatalogEntry entry, MachineReading reading) {
        if (!entry.requiresStructure()) {
            return TriState.YES;
        }
        return reading.structure();
    }

    public static TriState maintenanceState(MachineCatalogEntry entry, MachineReading reading) {
        if (entry.maintenanceMode() == MachineCatalogEntry.MaintenanceMode.NONE) {
            return TriState.YES;
        }
        return switch (reading.maintenance()) {
            case YES -> TriState.NO;
            case NO -> TriState.YES;
            case UNKNOWN -> TriState.UNKNOWN;
        };
    }

    private static int resolveCount(String node, String field, Integer live, int specValue,
            List<String> missing, List<PlanDiagnostic> issues) {
        if (live != null) {
            if (live != specValue) {
                issues.add(mismatch(node, field, live, specValue));
            }
            return live;
        }
        if (specValue > 0) {
            missing.add(field);
        }
        return specValue;
    }

    private static PlanDiagnostic mismatch(String node, String field, int observed, int expected) {
        return MachineDiagnostics.diagnostic(MachineDiagnostics.MISSING_CAPABILITY,
                PlanSeverity.WARN, MachineDiagnostics.SPEC_MISMATCH, node,
                Map.of("field", field, "observed", observed, "expected", expected));
    }
}
