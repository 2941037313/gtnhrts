package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.machine.Evidence;
import com.gtnhrts.rts.api.machine.MachineCapability;
import com.gtnhrts.rts.api.machine.MachineSpec;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.plan.PlanPolicy;
import com.gtnhrts.rts.api.plan.StageFlag;
import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeConditions;
import com.gtnhrts.rts.api.world.TriState;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Pure C04/P054 station eligibility check with explicit rejection fields for P063. */
public final class StationEligibility {

    public record Assessment(boolean eligible, Set<StageFlag> flags, List<StationReject> rejects) {
        public Assessment {
            EnumSet<StageFlag> flagCopy = EnumSet.noneOf(StageFlag.class);
            for (StageFlag flag : Objects.requireNonNull(flags, "flags")) {
                flagCopy.add(Objects.requireNonNull(flag, "flag"));
            }
            flags = Collections.unmodifiableSet(flagCopy);
            List<StationReject> rejectCopy = new ArrayList<>();
            for (StationReject reject : Objects.requireNonNull(rejects, "rejects")) {
                rejectCopy.add(Objects.requireNonNull(reject, "reject"));
            }
            rejectCopy.sort(Comparator.comparing(StationReject::field)
                    .thenComparing(r -> r.stationId().value()));
            rejects = Collections.unmodifiableList(rejectCopy);
            if (eligible != rejects.isEmpty()) {
                throw new IllegalArgumentException("eligible must equal whether rejects is empty");
            }
        }
    }

    private StationEligibility() {
    }

    public static Assessment assess(Station station, Recipe recipe, PlanPolicy policy) {
        Objects.requireNonNull(station, "station");
        Objects.requireNonNull(recipe, "recipe");
        Objects.requireNonNull(policy, "policy");
        MachineSpec spec = station.spec();
        MachineCapability capability = station.capability();
        RecipeConditions conditions = recipe.conditions();
        List<StationReject> rejects = new ArrayList<>();
        if (!spec.machineGroup().equals(recipe.machineGroup())
                && !capability.recipeGroups().contains(recipe.machineGroup())) {
            reject(rejects, "machine_group", station);
        }
        if (!spec.recipeKinds().contains(recipe.kind())) {
            reject(rejects, "recipe_kind", station);
        }
        if (!conditions.allowedMachineIds().isEmpty()
                && !conditions.allowedMachineIds().contains(spec.machineId())) {
            reject(rejects, "allowed_machine_id", station);
        }
        if (capability.evidence() != Evidence.CONFIRMED) {
            reject(rejects, "evidence", station);
        }
        if (capability.tier() < conditions.minTier()) {
            reject(rejects, "tier", station);
        }
        if (capability.heatK() < conditions.requiredHeatK()) {
            reject(rejects, "heat", station);
        }
        if (conditions.cleanroom() && !capability.cleanroom()) {
            reject(rejects, "cleanroom", station);
        }
        if (conditions.requiredCircuit() >= 0
                && !capability.circuits().contains(conditions.requiredCircuit())) {
            reject(rejects, "circuit", station);
        }
        if (!capability.powered()) {
            reject(rejects, "powered", station);
        }
        if (!conditions.controllerAnyOf().isEmpty()) {
            reject(rejects, "controller_unverified", station);
        }
        EnumSet<StageFlag> flags = EnumSet.noneOf(StageFlag.class);
        if (station.structure() == TriState.NO) {
            reject(rejects, "structure", station);
        } else if (station.structure() == TriState.UNKNOWN) {
            if (policy.allowUnverifiedStation()) {
                flags.add(StageFlag.UNVERIFIED_STATION);
            } else {
                reject(rejects, "structure_unknown", station);
            }
        }
        if (station.maintenance() == TriState.NO) {
            reject(rejects, "maintenance", station);
        } else if (station.maintenance() == TriState.UNKNOWN) {
            if (policy.allowUnverifiedStation()) {
                flags.add(StageFlag.UNVERIFIED_STATION);
            } else {
                reject(rejects, "maintenance_unknown", station);
            }
        }
        if (!slotsFit(spec, capability, recipe)) {
            reject(rejects, "slots", station);
        }
        return new Assessment(rejects.isEmpty(), flags, rejects);
    }

    public static List<Station> eligible(List<Station> stations, Recipe recipe, PlanPolicy policy) {
        Objects.requireNonNull(stations, "stations");
        List<Station> result = new ArrayList<>();
        for (Station station : stations) {
            if (assess(station, recipe, policy).eligible()) {
                result.add(station);
            }
        }
        return Collections.unmodifiableList(result);
    }

    private static boolean slotsFit(MachineSpec spec, MachineCapability capability, Recipe recipe) {
        int itemIn = Math.min(spec.itemInSlots(), capability.itemInSlots());
        int itemOut = Math.min(spec.itemOutSlots(), capability.itemOutSlots());
        int fluidIn = Math.min(spec.fluidInSlots(), capability.fluidInSlots());
        int fluidOut = Math.min(spec.fluidOutSlots(), capability.fluidOutSlots());
        int itemInputs = 0;
        int fluidInputs = 0;
        for (Ingredient ingredient : recipe.inputs()) {
            if (!ingredient.anyOfItems().isEmpty()) {
                itemInputs++;
            }
            if (!ingredient.anyOfFluids().isEmpty() || ingredient.anyOfItems().isEmpty()) {
                fluidInputs++;
            }
        }
        int itemOutputs = 0;
        int fluidOutputs = 0;
        for (OutputSpec output : recipe.outputs()) {
            if (output.item() != null) {
                itemOutputs++;
            } else {
                fluidOutputs++;
            }
        }
        return itemInputs <= itemIn && fluidInputs <= fluidIn && itemOutputs <= itemOut
                && fluidOutputs <= fluidOut;
    }

    private static void reject(List<StationReject> rejects, String field, Station station) {
        rejects.add(new StationReject(field, station.id()));
    }
}
