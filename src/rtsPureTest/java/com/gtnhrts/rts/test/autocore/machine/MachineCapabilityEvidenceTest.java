package com.gtnhrts.rts.test.autocore.machine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.machine.Evidence;
import com.gtnhrts.rts.api.machine.MachineCapability;
import com.gtnhrts.rts.api.machine.MachineSpec;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.RecipeKind;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.autocore.machine.MachineCapabilityResolver;
import com.gtnhrts.rts.autocore.machine.MachineCapabilityResult;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry.CircuitRange;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry.MaintenanceMode;
import com.gtnhrts.rts.autocore.machine.MachineDiagnostics;
import com.gtnhrts.rts.autocore.machine.MachinePowerKind;
import com.gtnhrts.rts.autocore.machine.MachineReading;
import com.gtnhrts.rts.autocore.machine.MachineSignature;
import com.gtnhrts.rts.autocore.machine.MachineStationAssembler;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MachineCapabilityEvidenceTest {

    private static final Observation OBS = new Observation(40L, 9L, "test", Confidence.OBSERVED);

    @Test
    void completeCompatibleReadingConfirmsCapabilityAndIntersectsCircuits() {
        MachineCatalogEntry entry = electricEntry();
        MachineCapabilityResult result = MachineCapabilityResolver.resolve(entry,
                fullReading().circuits(Set.of(1, 4, 30)).build(), OBS);
        MachineCapability capability = result.capability();
        assertEquals(Evidence.CONFIRMED, result.evidence());
        assertEquals(Evidence.CONFIRMED, capability.evidence());
        assertTrue(result.issues().isEmpty());
        assertEquals(4, capability.tier());
        assertEquals(2_700, capability.heatK());
        assertTrue(capability.cleanroom());
        assertEquals(Set.of(1, 4), capability.circuits());
        assertEquals(4, capability.itemInSlots());
        assertEquals(2, capability.itemOutSlots());
        assertEquals(2, capability.fluidInSlots());
        assertEquals(1, capability.fluidOutSlots());
        assertEquals(16_000, capability.fluidInCapMb());
        assertTrue(capability.powered());
        assertEquals(Set.of("gt.assembler"), capability.recipeGroups());

        Station station = MachineStationAssembler.assemble(entry,
                new WorldPos(0, new BlockPos(12, 64, -3)),
                fullReading().build(), OBS);
        assertEquals("gt.assembler@0:12,64,-3", station.id().value());
        assertEquals(TriState.YES, station.structure());
        assertEquals(TriState.YES, station.maintenance());
        assertTrue(station.active());
        assertTrue(station.ports().isEmpty());
    }

    @Test
    void missingRequiredFieldsDowngradeToUnverified() {
        MachineReading incomplete = MachineReading.builder()
                .tier(4).powered(TriState.YES).structure(TriState.YES).maintenance(TriState.NO)
                .cleanroom(TriState.YES).slots(4, 2).fluidSlots(2, 1).fluidCaps(16_000, 8_000)
                .build();
        MachineCapabilityResult result = MachineCapabilityResolver.resolve(electricEntry(),
                incomplete, OBS);
        assertEquals(Evidence.UNVERIFIED, result.evidence());
        assertTrue(hasReason(result.issues(), MachineDiagnostics.UNREADABLE_FIELDS));
        PlanDiagnostic issue = result.issues().stream()
                .filter(d -> d.messageKey().endsWith(MachineDiagnostics.UNREADABLE_FIELDS))
                .findFirst().orElseThrow();
        assertTrue(((String) issue.args().get("fields")).contains("circuits"));
        assertTrue(((String) issue.args().get("fields")).contains("heatK"));
        assertEquals(PlanSeverity.WARN, issue.severity());
        assertEquals(-1, issue.stageIndex());
    }

    @Test
    void noLiveEvidenceIsUnknownAndNeverConfirmed() {
        MachineCapabilityResult result = MachineCapabilityResolver.resolve(electricEntry(),
                MachineReading.unknown(), OBS);
        assertEquals(Evidence.UNKNOWN, result.evidence());
        assertFalse(result.capability().cleanroom());
        assertFalse(result.capability().powered());
        assertEquals(0, result.capability().tier());
        assertFalse(result.issues().isEmpty());
    }

    @Test
    void tierHeatAndSlotConflictsAreExplicitlyDiagnosed() {
        MachineCapabilityResult tier = MachineCapabilityResolver.resolve(electricEntry(),
                fullReading().tier(6).build(), OBS);
        assertEquals(Evidence.UNVERIFIED, tier.evidence());
        assertEquals(6, tier.capability().tier());
        assertTrue(hasReason(tier.issues(), MachineDiagnostics.TIER_OUT_OF_SPEC));

        MachineCapabilityResult heat = MachineCapabilityResolver.resolve(electricEntry(),
                fullReading().heatK(4_000).build(), OBS);
        assertEquals(Evidence.UNVERIFIED, heat.evidence());
        assertEquals(4_000, heat.capability().heatK());
        assertTrue(hasSpecMismatch(heat.issues(), "heatK"));

        MachineCapabilityResult slots = MachineCapabilityResolver.resolve(electricEntry(),
                fullReading().itemInSlots(5).build(), OBS);
        assertEquals(Evidence.UNVERIFIED, slots.evidence());
        assertEquals(5, slots.capability().itemInSlots());
        assertTrue(hasSpecMismatch(slots.issues(), "itemInSlots"));
    }

    @Test
    void cleanroomRequiresKnownYesAndNonCleanroomMachinesIgnoreIt() {
        MachineCapabilityResult unknown = MachineCapabilityResolver.resolve(electricEntry(),
                fullReading().cleanroom(TriState.UNKNOWN).build(), OBS);
        assertFalse(unknown.capability().cleanroom());
        assertEquals(Evidence.UNVERIFIED, unknown.evidence());
        assertTrue(hasReason(unknown.issues(), MachineDiagnostics.UNREADABLE_FIELDS));

        MachineCapabilityResult knownNo = MachineCapabilityResolver.resolve(electricEntry(),
                fullReading().cleanroom(TriState.NO).build(), OBS);
        assertFalse(knownNo.capability().cleanroom());
        assertEquals(Evidence.CONFIRMED, knownNo.evidence());

        MachineCatalogEntry nonClean = simpleEntry("plain.machine", false, false, false, false);
        MachineReading reading = simpleFullReading(0).cleanroom(TriState.UNKNOWN).build();
        MachineCapabilityResult result = MachineCapabilityResolver.resolve(nonClean, reading, OBS);
        assertFalse(result.capability().cleanroom());
        assertEquals(Evidence.CONFIRMED, result.evidence());
    }

    @Test
    void nonElectricMachinesNeedNoPowerReadingAndElectricNoPowerDowngrades() {
        MachineCatalogEntry none = simpleEntry("manual.machine", false, false, false, false);
        MachineCapabilityResult manual = MachineCapabilityResolver.resolve(none,
                simpleFullReading(0).powered(TriState.UNKNOWN).build(), OBS);
        assertTrue(manual.capability().powered());
        assertEquals(Evidence.CONFIRMED, manual.evidence());

        MachineCapabilityResult unpowered = MachineCapabilityResolver.resolve(electricEntry(),
                fullReading().powered(TriState.NO).build(), OBS);
        assertFalse(unpowered.capability().powered());
        assertEquals(Evidence.UNVERIFIED, unpowered.evidence());
        assertTrue(hasReason(unpowered.issues(), MachineDiagnostics.NOT_POWERED));

        MachineCapabilityResult unknownPower = MachineCapabilityResolver.resolve(electricEntry(),
                fullReading().powered(TriState.UNKNOWN).build(), OBS);
        assertFalse(unknownPower.capability().powered());
        assertEquals(Evidence.UNVERIFIED, unknownPower.evidence());
        assertTrue(hasReason(unknownPower.issues(), MachineDiagnostics.UNREADABLE_FIELDS));
    }

    @Test
    void weakObservationConfidenceNeverConfirms() {
        Observation estimated = new Observation(40L, 9L, "test", Confidence.ESTIMATED);
        MachineCapabilityResult result = MachineCapabilityResolver.resolve(electricEntry(),
                fullReading().build(), estimated);
        assertEquals(Evidence.UNVERIFIED, result.evidence());
        assertTrue(hasReason(result.issues(), MachineDiagnostics.OBSERVATION_UNVERIFIED));
    }

    @Test
    void structureMaintenanceAndActiveTriStatesAreNotCoerced() {
        MachineReading dueUnknown = fullReading().structure(TriState.UNKNOWN)
                .maintenance(TriState.UNKNOWN).active(TriState.UNKNOWN).build();
        MachineCatalogEntry entry = electricEntry();
        Station station = MachineStationAssembler.assemble(entry,
                new WorldPos(2, new BlockPos(1, 2, 3)), dueUnknown, OBS);
        assertEquals(TriState.UNKNOWN, station.structure());
        assertEquals(TriState.UNKNOWN, station.maintenance());
        assertFalse(station.active());
        assertEquals(Evidence.UNVERIFIED, station.capability().evidence());

        MachineCapabilityResult due = MachineCapabilityResolver.resolve(entry,
                fullReading().maintenance(TriState.YES).build(), OBS);
        assertEquals(Evidence.CONFIRMED, due.evidence());
        assertEquals(TriState.NO, MachineCapabilityResolver.maintenanceState(entry,
                fullReading().maintenance(TriState.YES).build()));

        MachineCatalogEntry noStructure = simpleEntry("no.structure", false, false, false, false);
        MachineReading unknownStructure = simpleFullReading(0).structure(TriState.UNKNOWN)
                .maintenance(TriState.YES).build();
        MachineCapabilityResult resolved = MachineCapabilityResolver.resolve(noStructure,
                unknownStructure, OBS);
        assertEquals(Evidence.CONFIRMED, resolved.evidence());
        assertEquals(TriState.YES,
                MachineCapabilityResolver.structureState(noStructure, unknownStructure));
        assertEquals(TriState.YES,
                MachineCapabilityResolver.maintenanceState(noStructure, unknownStructure));
    }

    @Test
    void emptyCircuitsRemainEmptyForCapableMachine() {
        MachineCapabilityResult result = MachineCapabilityResolver.resolve(electricEntry(),
                fullReading().circuits(Set.of()).build(), OBS);
        assertTrue(result.capability().circuits().isEmpty());
        assertEquals(Evidence.CONFIRMED, result.evidence());
    }

    private static boolean hasReason(java.util.List<PlanDiagnostic> issues, String reason) {
        return issues.stream().anyMatch(d -> d.messageKey().endsWith("." + reason));
    }

    private static boolean hasSpecMismatch(java.util.List<PlanDiagnostic> issues, String field) {
        return issues.stream().anyMatch(d -> d.messageKey()
                .endsWith("." + MachineDiagnostics.SPEC_MISMATCH)
                && field.equals(d.args().get("field")));
    }

    private static MachineReading.Builder fullReading() {
        return MachineReading.builder().tier(4).heatK(2_700).cleanroom(TriState.YES)
                .circuits(Set.of(1, 4, 30)).itemInSlots(4).itemOutSlots(2)
                .fluidInSlots(2).fluidOutSlots(1).fluidCaps(16_000, 8_000)
                .powered(TriState.YES).structure(TriState.YES).maintenance(TriState.NO)
                .active(TriState.YES);
    }

    private static MachineCatalogEntry electricEntry() {
        MachineSpec spec = new MachineSpec("gt.assembler", "gt.assembler",
                Set.of(RecipeKind.MACHINE), 5, 3_000, true, true, 4, 2, 2, 1, 16_000, 8_000);
        return new MachineCatalogEntry(spec, MachinePowerKind.ELECTRIC, Set.of(),
                Set.of(new MachineSignature(null, null, "type.assembler")), true,
                MaintenanceMode.REQUIRED, new CircuitRange(1, 24));
    }

    private static MachineCatalogEntry simpleEntry(String id, boolean cleanroom, boolean circuit,
            boolean requiresStructure, boolean maintenance) {
        MachineSpec spec = new MachineSpec(id, id, Set.of(RecipeKind.MACHINE), 4, 0,
                cleanroom, circuit, 1, 1, 0, 0, 0, 0);
        return new MachineCatalogEntry(spec, MachinePowerKind.NONE, Set.of(),
                Set.of(new MachineSignature("block." + id, null, null)), requiresStructure,
                maintenance ? MaintenanceMode.REQUIRED : MaintenanceMode.NONE,
                circuit ? new CircuitRange(1, 24) : null);
    }

    private static MachineReading.Builder simpleFullReading(int tier) {
        return MachineReading.builder().tier(tier).heatK(0).cleanroom(TriState.NO)
                .circuits(null).itemInSlots(1).itemOutSlots(1).fluidInSlots(0)
                .fluidOutSlots(0).fluidCaps(0, 0).powered(TriState.UNKNOWN)
                .structure(TriState.YES).maintenance(TriState.NO).active(TriState.NO);
    }
}
