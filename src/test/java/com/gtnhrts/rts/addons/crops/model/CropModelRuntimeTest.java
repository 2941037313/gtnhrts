package com.gtnhrts.rts.addons.crops.model;

import static com.gtnhrts.rts.addons.crops.model.fakes.CropTestFixtures.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.addons.crops.model.CropDataSource.Snapshot;
import com.gtnhrts.rts.addons.crops.model.CropModelDiagnostics.Entry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** P121 runtime model tests: snapshot fact evaluation, unknown/stale isolation, diagnostics, order. */
final class CropModelRuntimeTest {

    private static final CropSpeciesId A = sp("alpha");
    private static final CropSpeciesId B = sp("beta");
    private static final com.gtnhrts.rts.api.world.BlockPos ORIGIN =
            new com.gtnhrts.rts.api.world.BlockPos(10, 64, 20);
    private static final com.gtnhrts.rts.api.world.BlockPos CROP1 =
            new com.gtnhrts.rts.api.world.BlockPos(13, 64, 23);
    private static final com.gtnhrts.rts.api.world.BlockPos CROP2 =
            new com.gtnhrts.rts.api.world.BlockPos(14, 64, 23);
    private static final com.gtnhrts.rts.api.world.BlockPos WATER_POS =
            new com.gtnhrts.rts.api.world.BlockPos(10, 64, 24);
    private static final com.gtnhrts.rts.api.world.WorldPos CROP1_WORLD =
            new com.gtnhrts.rts.api.world.WorldPos(0, CROP1);
    private static final com.gtnhrts.rts.api.world.WorldPos CROP2_WORLD =
            new com.gtnhrts.rts.api.world.WorldPos(0, CROP2);

    private CropCatalog catalog;
    private CropField mainField;
    private CropField secondField;

    @BeforeEach
    void setUp() {
        CropSpecies speciesA = species("alpha", requirement(3, 9, CropRequirement.LightChannel.ANY));
        catalog = CropCatalog.build(List.of(Snapshot.ready(SOURCE, VERSION, List.of(speciesA), List.of(),
                List.of("baseLoaded"))));
        mainField = field("field-main", 0, ORIGIN, 10, false,
                crop(3, 3, A), crop(4, 3, A), waterCell(0, 4));
        secondField = field("field-second", 0, ORIGIN, 20, false, crop(4, 3, A));
    }

    private static com.gtnhrts.rts.api.world.WorldSnapshot scenario(Map<com.gtnhrts.rts.api.world.BlockPos, String> moisture,
            Map<com.gtnhrts.rts.api.world.BlockPos, String> blockOverrides,
            Set<com.gtnhrts.rts.api.world.BlockPos> unloaded,
            Set<com.gtnhrts.rts.api.world.BlockPos> missing, long revision, long tick,
            com.gtnhrts.rts.api.world.Confidence confidence) {
        List<com.gtnhrts.rts.api.world.BlockView> blocks = new ArrayList<>();
        for (int x = 9; x <= 18; x++) {
            for (int z = 19; z <= 27; z++) {
                for (int dy = 0; dy <= 1; dy++) {
                    com.gtnhrts.rts.api.world.BlockPos pos =
                            new com.gtnhrts.rts.api.world.BlockPos(x, 64 + dy, z);
                    if (missing.contains(pos)) {
                        continue;
                    }
                    if (unloaded.contains(pos)) {
                        blocks.add(block(pos, STONE, false, ""));
                        continue;
                    }
                    String blockId = STONE;
                    String state = "";
                    if (pos.equals(WATER_POS)) {
                        blockId = WATER;
                        state = "0";
                    }
                    if (pos.equals(CROP1) || pos.equals(CROP2)) {
                        blockId = FARMLAND;
                        state = moisture.getOrDefault(pos, "m5");
                    }
                    if (blockOverrides.containsKey(pos)) {
                        blockId = blockOverrides.get(pos);
                        state = blockId.equals(FARMLAND) ? moisture.getOrDefault(pos, "m5") : "0";
                    }
                    blocks.add(block(pos, blockId, true, state));
                }
            }
        }
        return snapshot(0, revision, tick, confidence, blocks);
    }

    private static com.gtnhrts.rts.api.world.WorldSnapshot goodSnapshot() {
        return scenario(Map.of(), Map.of(), Set.of(), Set.of(), 7L, 123L,
                com.gtnhrts.rts.api.world.Confidence.OBSERVED);
    }

    private static CropLightProbe light(int blockLight, int skyLight) {
        return (snap, pos) -> (pos.equals(CROP1_WORLD) || pos.equals(CROP2_WORLD))
                ? Optional.of(CropLightProbe.Sample.of(blockLight, skyLight)) : Optional.empty();
    }

    @Test
    void validFieldRequiresAllFactsFromSnapshotAndProbe() {
        FieldSetValidator.Result structural = FieldSetValidator.validate(FieldSet.of(mainField));
        assertTrue(structural.valid(), structural.issues().toString());
        FieldEvaluation evaluation = CropRequirementEvaluator.evaluate(mainField, catalog, goodSnapshot(),
                light(3, 12));
        assertEquals(FieldEvaluation.Status.VALID, evaluation.status());
        assertTrue(evaluation.valid());
        assertEquals(2, evaluation.evaluatedCropCells());
        assertTrue(evaluation.issues().isEmpty());
        assertEquals(7L, evaluation.worldRevision());
        assertEquals(123L, evaluation.observedAtTick());
        assertEquals(catalog.version(), evaluation.catalogVersion());
        assertEquals("field-main", evaluation.fieldId());
        assertEquals(2, evaluation.cells().size());
        assertEquals(3, evaluation.cells().get(0).localX());
        assertEquals(4, evaluation.cells().get(1).localX());
        assertEquals(A, evaluation.cells().get(0).species());
        assertTrue(evaluation.cells().stream().allMatch(cell -> cell.status() == FieldEvaluation.Status.VALID));
        assertTrue(CropModelDiagnostics.summarize(evaluation).isEmpty());

        // A field-wide probe return works too; sky light is already time-adjusted fact, not a clock guess.
        CropLightProbe both = (snap, pos) -> Optional.of(CropLightProbe.Sample.of(9, 0));
        assertEquals(FieldEvaluation.Status.VALID,
                CropRequirementEvaluator.evaluate(mainField, catalog, goodSnapshot(), both).status());
        // Base source diagnostics are carried by the catalog version/provenance, not hidden.
        assertEquals(List.of("baseLoaded"), catalog.diagnostics());
    }

    @Test
    void invalidFactsAreReportedPerCellAndUnknownFactsNeverDefaultToPass() {
        com.gtnhrts.rts.api.world.WorldSnapshot dry = scenario(Map.of(CROP1, "m1"), Map.of(), Set.of(), Set.of(),
                7L, 123L, com.gtnhrts.rts.api.world.Confidence.OBSERVED);
        FieldEvaluation invalid = CropRequirementEvaluator.evaluate(mainField, catalog, dry, light(9, 0));
        assertEquals(FieldEvaluation.Status.INVALID, invalid.status());
        assertEquals(1, invalid.issues().size());
        assertEquals(FieldIssue.Code.SOIL_MOISTURE_TOO_LOW, invalid.issues().get(0).code());
        assertEquals(3, invalid.issues().get(0).localX());
        assertEquals(3, invalid.issues().get(0).localZ());
        assertEquals("field-main", invalid.issues().get(0).fieldId());
        assertEquals(FieldEvaluation.Status.INVALID, invalid.cells().get(0).status());
        assertEquals(FieldEvaluation.Status.VALID, invalid.cells().get(1).status());
        assertFalse(invalid.valid());

        // Unloaded block in only the first cell's water window -> that cell UNKNOWN, the other valid.
        com.gtnhrts.rts.api.world.BlockPos onlyFirstWindow =
                new com.gtnhrts.rts.api.world.BlockPos(9, 64, 25);
        com.gtnhrts.rts.api.world.WorldSnapshot partiallyUnloaded = scenario(Map.of(), Map.of(),
                Set.of(onlyFirstWindow), Set.of(), 7L, 123L,
                com.gtnhrts.rts.api.world.Confidence.OBSERVED);
        FieldEvaluation unknown = CropRequirementEvaluator.evaluate(mainField, catalog, partiallyUnloaded,
                light(9, 0));
        assertEquals(FieldEvaluation.Status.UNKNOWN, unknown.status());
        assertEquals(1, unknown.issues().size());
        assertEquals(FieldIssue.Code.WATER_UNKNOWN, unknown.issues().get(0).code());
        assertEquals(FieldEvaluation.Status.UNKNOWN, unknown.cells().get(0).status());
        assertEquals(FieldEvaluation.Status.VALID, unknown.cells().get(1).status());
        // Missing probe makes every cell's light UNKNOWN, so the field cannot be VALID.
        FieldEvaluation noProbe = CropRequirementEvaluator.evaluate(mainField, catalog, goodSnapshot(),
                CropLightProbe.unsupported());
        assertEquals(FieldEvaluation.Status.UNKNOWN, noProbe.status());
        assertEquals(2, noProbe.issues().size());
        assertTrue(noProbe.issues().stream().allMatch(issue -> issue.code() == FieldIssue.Code.LIGHT_UNKNOWN));

        // Definite failure dominates unknown and both kinds of issues are preserved.
        com.gtnhrts.rts.api.world.WorldSnapshot mixed = scenario(Map.of(CROP1, "m1"), Map.of(),
                Set.of(new com.gtnhrts.rts.api.world.BlockPos(11, 64, 24)), Set.of(), 7L, 123L,
                com.gtnhrts.rts.api.world.Confidence.OBSERVED);
        FieldEvaluation mixedEval = CropRequirementEvaluator.evaluate(mainField, catalog, mixed,
                CropLightProbe.unsupported());
        assertEquals(FieldEvaluation.Status.INVALID, mixedEval.status());
        assertEquals(FieldEvaluation.Status.INVALID, mixedEval.cells().get(0).status());
        assertEquals(FieldEvaluation.Status.UNKNOWN, mixedEval.cells().get(1).status());
        assertTrue(mixedEval.issues().stream().anyMatch(issue -> issue.code() == FieldIssue.Code.SOIL_MOISTURE_TOO_LOW));
        assertTrue(mixedEval.issues().stream().anyMatch(issue -> issue.code() == FieldIssue.Code.WATER_UNKNOWN));
        assertTrue(mixedEval.issues().stream().anyMatch(issue -> issue.code() == FieldIssue.Code.LIGHT_UNKNOWN));

        // No water source anywhere in the loaded window is INVALID (WATER_MISSING).
        com.gtnhrts.rts.api.world.WorldSnapshot noWater = scenario(Map.of(), Map.of(WATER_POS, STONE), Set.of(),
                Set.of(), 7L, 123L, com.gtnhrts.rts.api.world.Confidence.OBSERVED);
        FieldEvaluation missingWater = CropRequirementEvaluator.evaluate(secondField, catalog, noWater,
                light(9, 0));
        assertEquals(FieldEvaluation.Status.INVALID, missingWater.status());
        assertTrue(missingWater.issues().stream().anyMatch(issue -> issue.code() == FieldIssue.Code.WATER_MISSING));

        // Wrong soil block is INVALID; malformed moisture is UNKNOWN.
        com.gtnhrts.rts.api.world.WorldSnapshot dirt = scenario(Map.of(), Map.of(CROP2, "minecraft:dirt"), Set.of(),
                Set.of(), 7L, 123L, com.gtnhrts.rts.api.world.Confidence.OBSERVED);
        assertEquals(FieldIssue.Code.SOIL_NOT_ALLOWED,
                CropRequirementEvaluator.evaluate(secondField, catalog, dirt, light(9, 0)).issues().get(0).code());
        com.gtnhrts.rts.api.world.WorldSnapshot malformed = scenario(Map.of(CROP2, "m9"), Map.of(), Set.of(),
                Set.of(), 7L, 123L, com.gtnhrts.rts.api.world.Confidence.OBSERVED);
        FieldEvaluation malformedEval = CropRequirementEvaluator.evaluate(secondField, catalog, malformed,
                light(9, 0));
        assertEquals(FieldEvaluation.Status.UNKNOWN, malformedEval.status());
        assertEquals(FieldIssue.Code.SOIL_MOISTURE_UNKNOWN, malformedEval.issues().get(0).code());
    }

    @Test
    void staleCrossDimensionUnknownSpeciesAndInvalidFieldNeverUseOldFacts() {
        com.gtnhrts.rts.api.world.WorldSnapshot good = goodSnapshot();
        CropLightProbe probe = light(9, 0);
        FieldEvaluation staleRevision = CropRequirementEvaluator.evaluate(mainField, catalog, good, probe, 8L);
        assertEquals(FieldEvaluation.Status.UNKNOWN, staleRevision.status());
        assertEquals(1, staleRevision.issues().size());
        assertEquals(FieldIssue.Code.SNAPSHOT_STALE, staleRevision.issues().get(0).code());
        assertEquals(-1, staleRevision.issues().get(0).localX());
        assertTrue(staleRevision.cells().isEmpty());
        assertEquals(good.revision(), staleRevision.worldRevision());

        for (com.gtnhrts.rts.api.world.Confidence unreliable
                : List.of(com.gtnhrts.rts.api.world.Confidence.ESTIMATED,
                        com.gtnhrts.rts.api.world.Confidence.UNKNOWN)) {
            com.gtnhrts.rts.api.world.WorldSnapshot staleConfidence = scenario(Map.of(), Map.of(), Set.of(),
                    Set.of(), 7L, 123L, unreliable);
            FieldEvaluation stale = CropRequirementEvaluator.evaluate(mainField, catalog, staleConfidence, probe);
            assertEquals(FieldEvaluation.Status.UNKNOWN, stale.status());
            assertEquals(FieldIssue.Code.SNAPSHOT_STALE, stale.issues().get(0).code());
            assertTrue(stale.cells().isEmpty(), "old/uncertain facts must not be read into cell results");
        }
        com.gtnhrts.rts.api.world.WorldSnapshot confirmed = scenario(Map.of(), Map.of(), Set.of(), Set.of(),
                7L, 123L, com.gtnhrts.rts.api.world.Confidence.CONFIRMED);
        assertEquals(FieldEvaluation.Status.VALID,
                CropRequirementEvaluator.evaluate(mainField, catalog, confirmed, probe).status());

        // Field in another dimension than the snapshot is definitely invalid, with no cell reads.
        CropField foreignField = field("foreign", 1, ORIGIN, 10, false, crop(3, 3, A));
        FieldEvaluation foreign = CropRequirementEvaluator.evaluate(foreignField, catalog, good, probe);
        assertEquals(FieldEvaluation.Status.INVALID, foreign.status());
        assertEquals(List.of(FieldIssue.Code.DIMENSION_MISMATCH),
                foreign.issues().stream().map(FieldIssue::code).toList());
        assertTrue(foreign.cells().isEmpty());

        // Species absent from the catalog is UNKNOWN/SPECIES_UNKNOWN without reading a site.
        CropField unknownSpeciesField = field("unknown-species", 0, ORIGIN, 10, false, crop(3, 3, B));
        FieldEvaluation unknownSpecies = CropRequirementEvaluator.evaluate(unknownSpeciesField, catalog, good, probe);
        assertEquals(FieldEvaluation.Status.UNKNOWN, unknownSpecies.status());
        assertEquals(List.of(FieldIssue.Code.SPECIES_UNKNOWN),
                unknownSpecies.issues().stream().map(FieldIssue::code).toList());

        // Structurally invalid field is INVALID before any fact evaluation.
        CropField structurallyInvalid = field("no-crop", 0, ORIGIN, 10, false, waterCell(0, 0));
        FieldEvaluation invalidField = CropRequirementEvaluator.evaluate(structurallyInvalid, catalog, good, probe);
        assertEquals(FieldEvaluation.Status.INVALID, invalidField.status());
        assertTrue(invalidField.issues().stream().anyMatch(issue -> issue.code() == FieldIssue.Code.NO_CROP_CELL));
        assertTrue(invalidField.cells().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> CropRequirementEvaluator.evaluate(mainField, catalog,
                good, probe, -1L));
        assertThrows(NullPointerException.class, () -> CropRequirementEvaluator.evaluate(null, catalog, good, probe));
        assertThrows(NullPointerException.class, () -> CropRequirementEvaluator.evaluate(mainField, null, good, probe));
        assertThrows(NullPointerException.class, () -> CropRequirementEvaluator.evaluate(mainField, catalog, null, probe));
    }

    @Test
    void evaluateAllIsolatesFailuresAndEmptySetIsExplicitEmpty() {
        assertEquals(List.of(), CropRequirementEvaluator.evaluateAll(FieldSet.empty(), catalog, goodSnapshot(),
                light(9, 0)));
        assertTrue(new FieldOrder(FieldSet.empty()).isEmpty());

        // An Error from the probe is isolated to the affected cell/field; the other field still validates.
        CropLightProbe explodingOnFirst = (snap, pos) -> {
            if (pos.equals(CROP1_WORLD)) {
                throw new AssertionError("boom");
            }
            return Optional.of(CropLightProbe.Sample.of(9, 0));
        };
        CropField firstOnly = field("first-only", 0, ORIGIN, 10, false, crop(3, 3, A));
        FieldSet set = FieldSet.of(firstOnly, secondField);
        List<FieldEvaluation> evaluations = CropRequirementEvaluator.evaluateAll(set, catalog, goodSnapshot(),
                explodingOnFirst);
        assertEquals(2, evaluations.size());
        assertEquals(FieldEvaluation.Status.UNKNOWN, evaluations.get(0).status());
        assertTrue(evaluations.get(0).issues().stream()
                .anyMatch(issue -> issue.code() == FieldIssue.Code.EVALUATION_FAILED));
        assertEquals(FieldEvaluation.Status.VALID, evaluations.get(1).status());
        assertEquals("field-second", evaluations.get(1).fieldId());
        // A separate probe that throws for all samples degrades each field to UNKNOWN, never a crash.
        CropLightProbe alwaysExplodes = (snap, pos) -> {
            throw new AssertionError("always");
        };
        List<FieldEvaluation> allFailed = CropRequirementEvaluator.evaluateAll(set, catalog, goodSnapshot(),
                alwaysExplodes);
        assertEquals(2, allFailed.size());
        assertTrue(allFailed.stream().allMatch(evaluation -> evaluation.status() == FieldEvaluation.Status.UNKNOWN));
        assertTrue(allFailed.stream().flatMap(evaluation -> evaluation.issues().stream())
                .allMatch(issue -> issue.code() == FieldIssue.Code.EVALUATION_FAILED));

        // Empty field set is valid and yields an explicit empty evaluation list and empty order.
        assertTrue(FieldSetValidator.validate(FieldSet.empty()).valid());
        assertTrue(CropModelDiagnostics.summarizeAll(List.of()).isEmpty());
    }

    @Test
    void diagnosticsContainOnlyReasonCategoryAndCountAndOrderingIsIndependentOfEvaluation() {
        com.gtnhrts.rts.api.world.WorldSnapshot mixed = scenario(Map.of(CROP1, "m1", CROP2, "m5"), Map.of(),
                Set.of(new com.gtnhrts.rts.api.world.BlockPos(11, 64, 24)), Set.of(), 7L, 123L,
                com.gtnhrts.rts.api.world.Confidence.OBSERVED);
        FieldEvaluation eval = CropRequirementEvaluator.evaluate(mainField, catalog, mixed,
                CropLightProbe.unsupported());
        assertEquals(FieldEvaluation.Status.INVALID, eval.status());
        List<Entry> entries = CropModelDiagnostics.summarize(eval);
        Map<String, Entry> byCode = new java.util.TreeMap<>();
        for (Entry entry : entries) {
            byCode.put(entry.code(), entry);
        }
        assertEquals(1, byCode.get("CROPS.MODEL.SOIL_MOISTURE_TOO_LOW").count());
        assertEquals("soil", byCode.get("CROPS.MODEL.SOIL_MOISTURE_TOO_LOW").category());
        assertEquals("rts.crops.model.issue.soilMoistureTooLow",
                byCode.get("CROPS.MODEL.SOIL_MOISTURE_TOO_LOW").messageKey());
        assertEquals(2, byCode.get("CROPS.MODEL.LIGHT_UNKNOWN").count());
        assertEquals(2, byCode.get("CROPS.MODEL.WATER_UNKNOWN").count());
        assertEquals("water", byCode.get("CROPS.MODEL.WATER_UNKNOWN").category());
        assertEquals(entries.size(), byCode.size());
        for (Entry entry : entries) {
            assertTrue(entry.code().startsWith("CROPS.MODEL."));
            assertTrue(entry.messageKey().startsWith("rts.crops.model.issue."));
            assertTrue(entry.count() > 0);
        }
        String rendered = entries.toString();
        assertFalse(rendered.contains("field-main"));
        assertFalse(rendered.contains("13,64,23"));
        assertFalse(rendered.contains("minecraft:farmland"));
        assertFalse(rendered.contains("alpha"));
        // Validation result diagnostics also contain only stable codes/categories/counts.
        CropField bad = field("bad", 0, ORIGIN, 10, false, crop(-1, 0, A), waterCell(3, 3));
        List<Entry> validationEntries = CropModelDiagnostics.summarize(FieldSetValidator.validate(FieldSet.of(bad)));
        assertTrue(validationEntries.stream().anyMatch(entry -> entry.code().equals("CROPS.MODEL.CELL_OUT_OF_BOUNDS")));
        assertTrue(validationEntries.stream().anyMatch(entry -> entry.code().equals("CROPS.MODEL.NO_CROP_CELL")));
        assertFalse(validationEntries.toString().contains("bad"));

        FieldOrder order = new FieldOrder(FieldSet.of(
                field("zeta", 0, new com.gtnhrts.rts.api.world.BlockPos(40, 64, 20), 20, false, crop(0, 0, A)),
                mainField,
                field("field-second", 0, new com.gtnhrts.rts.api.world.BlockPos(70, 64, 20), 20, false,
                        crop(4, 3, A))));
        assertEquals(List.of("field-main", "field-second", "zeta"), order.fieldIds());
        assertEquals(FieldEvaluation.Status.INVALID, eval.status(), "ordering never changes field validity");
        assertEquals(FieldEvaluation.Status.VALID,
                CropRequirementEvaluator.evaluate(mainField, catalog, goodSnapshot(), light(9, 0)).status());
        assertThrows(NullPointerException.class, () -> CropRequirementEvaluator.evaluateAll(null, catalog,
                goodSnapshot(), light(9, 0)));
        assertThrows(NullPointerException.class, () -> CropModelDiagnostics.summarize((FieldEvaluation) null));
        assertThrows(NullPointerException.class, () -> CropModelDiagnostics.summarizeAll(null));
        assertThrows(IllegalArgumentException.class, () -> new CropModelDiagnostics.Entry("BAD", "soil", 1, "key"));
        assertThrows(IllegalArgumentException.class, () -> new CropModelDiagnostics.Entry("CROPS.MODEL.X", "soil", 0, "key"));
    }

}
