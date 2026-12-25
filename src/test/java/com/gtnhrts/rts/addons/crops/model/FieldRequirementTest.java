package com.gtnhrts.rts.addons.crops.model;

import static com.gtnhrts.rts.addons.crops.model.fakes.CropTestFixtures.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.addons.crops.model.CropRequirementEvaluator.RequirementCheck;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

/** P121 soil/water/light facts and fail-closed requirement evaluation (boundaries 2, 3, 4, 5). */
final class FieldRequirementTest {

    private static final BlockPos CENTER = new BlockPos(0, 64, 0);
    private static final WorldPos POS = new WorldPos(0, CENTER);
    private static final CropRequirement REQ = requirement(3, 9, CropRequirement.LightChannel.ANY);

    private static final class RecordingProbe implements CropLightProbe {
        final Optional<Sample> sample;
        int calls;

        RecordingProbe(Optional<Sample> sample) {
            this.sample = sample;
        }

        @Override
        public Optional<Sample> sample(WorldSnapshot snapshot, WorldPos position) {
            calls++;
            return sample;
        }
    }

    private static CropSite site(boolean dimMatch, CropSite.SoilFact soil, CropSite.WaterFact water,
            CropSite.LightFact light) {
        return new CropSite(POS, 7L, 42L, dimMatch, soil, water, light);
    }

    private static CropSite goodSite() {
        return site(true, CropSite.SoilFact.loaded(FARMLAND, 3), new CropSite.WaterFact(1, true),
                CropSite.LightFact.observed(5, 10));
    }

    private static List<BlockView> window(Set<BlockPos> water, Set<BlockPos> unloaded, Set<BlockPos> missing,
            String centerStateKey, java.util.Map<BlockPos, String> blockOverrides) {
        List<BlockView> blocks = new ArrayList<>();
        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                for (int dy = 0; dy <= 1; dy++) {
                    BlockPos pos = new BlockPos(dx, 64 + dy, dz);
                    if (missing.contains(pos)) {
                        continue;
                    }
                    if (unloaded.contains(pos)) {
                        blocks.add(block(pos, STONE, false, ""));
                        continue;
                    }
                    if (pos.equals(CENTER)) {
                        blocks.add(block(pos, FARMLAND, true, centerStateKey));
                    } else if (blockOverrides.containsKey(pos)) {
                        blocks.add(block(pos, blockOverrides.get(pos), true, "0"));
                    } else if (water.contains(pos)) {
                        blocks.add(water(pos));
                    } else {
                        blocks.add(stone(pos));
                    }
                }
            }
        }
        return blocks;
    }

    private static List<BlockView> window(Set<BlockPos> water, Set<BlockPos> unloaded, String centerStateKey) {
        return window(water, unloaded, Set.of(), centerStateKey, java.util.Map.of());
    }

    @Test
    void requirementCheckCombinesThreeAxesWithoutDefaultingUnknownToValid() {
        RequirementCheck valid = CropRequirementEvaluator.check(REQ, goodSite());
        assertEquals(FieldEvaluation.Status.VALID, valid.status());
        assertTrue(valid.issueCodes().isEmpty());

        // Soil failures and unknowns.
        RequirementCheck notLoaded = CropRequirementEvaluator.check(REQ, site(true, CropSite.SoilFact.unknown(),
                new CropSite.WaterFact(1, true), CropSite.LightFact.observed(10, 10)));
        assertEquals(FieldEvaluation.Status.UNKNOWN, notLoaded.status());
        assertEquals(List.of(FieldIssue.Code.SOIL_NOT_LOADED), notLoaded.issueCodes());
        RequirementCheck notAllowed = CropRequirementEvaluator.check(REQ, site(true,
                CropSite.SoilFact.loaded("minecraft:dirt", 7), new CropSite.WaterFact(1, true),
                CropSite.LightFact.observed(10, 10)));
        assertEquals(FieldEvaluation.Status.INVALID, notAllowed.status());
        assertEquals(List.of(FieldIssue.Code.SOIL_NOT_ALLOWED), notAllowed.issueCodes());
        RequirementCheck tooDry = CropRequirementEvaluator.check(REQ, site(true,
                CropSite.SoilFact.loaded(FARMLAND, 2), new CropSite.WaterFact(1, true),
                CropSite.LightFact.observed(10, 10)));
        assertEquals(FieldEvaluation.Status.INVALID, tooDry.status());
        assertEquals(List.of(FieldIssue.Code.SOIL_MOISTURE_TOO_LOW), tooDry.issueCodes());
        RequirementCheck moistureUnknown = CropRequirementEvaluator.check(REQ, site(true,
                CropSite.SoilFact.loaded(FARMLAND, null), new CropSite.WaterFact(1, true),
                CropSite.LightFact.observed(10, 10)));
        assertEquals(FieldEvaluation.Status.UNKNOWN, moistureUnknown.status());
        assertEquals(List.of(FieldIssue.Code.SOIL_MOISTURE_UNKNOWN), moistureUnknown.issueCodes());
        // Moisture is irrelevant when the requirement asks for zero moisture.
        CropRequirement noMoisture = requirement(0, 9, CropRequirement.LightChannel.ANY);
        assertTrue(CropRequirementEvaluator.check(noMoisture, site(true,
                CropSite.SoilFact.loaded(FARMLAND, null), new CropSite.WaterFact(1, true),
                CropSite.LightFact.observed(10, 10))).status() == FieldEvaluation.Status.VALID);
        // Allowed non-farmland blocks pass when no moisture is required.
        CropRequirement dirtReq = new CropRequirement(
                CropRequirement.Soil.of(Set.of("minecraft:dirt"), 0),
                CropRequirement.Water.of(Set.of(WATER), 4, 0, 1),
                CropRequirement.Light.of(9, CropRequirement.LightChannel.ANY));
        assertTrue(CropRequirementEvaluator.check(dirtReq, site(true,
                CropSite.SoilFact.loaded("minecraft:dirt", null), new CropSite.WaterFact(1, true),
                CropSite.LightFact.observed(9, 9))).status() == FieldEvaluation.Status.VALID);

        // Water failure and unknown, including unknown-with-a-source never passing.
        RequirementCheck noWater = CropRequirementEvaluator.check(REQ, site(true,
                CropSite.SoilFact.loaded(FARMLAND, 3), new CropSite.WaterFact(0, true),
                CropSite.LightFact.observed(10, 10)));
        assertEquals(FieldEvaluation.Status.INVALID, noWater.status());
        assertEquals(List.of(FieldIssue.Code.WATER_MISSING), noWater.issueCodes());
        RequirementCheck waterUnknown = CropRequirementEvaluator.check(REQ, site(true,
                CropSite.SoilFact.loaded(FARMLAND, 3), new CropSite.WaterFact(1, false),
                CropSite.LightFact.observed(10, 10)));
        assertEquals(FieldEvaluation.Status.UNKNOWN, waterUnknown.status());
        assertEquals(List.of(FieldIssue.Code.WATER_UNKNOWN), waterUnknown.issueCodes());

        // Light channels: ANY uses max, BLOCK/SKY use their own fact; low or missing never passes.
        assertTrue(CropRequirementEvaluator.check(requirement(0, 10, CropRequirement.LightChannel.ANY),
                site(true, CropSite.SoilFact.loaded(FARMLAND, null), new CropSite.WaterFact(1, true),
                        CropSite.LightFact.observed(3, 10))).status() == FieldEvaluation.Status.VALID);
        RequirementCheck blockLow = CropRequirementEvaluator.check(requirement(0, 9, CropRequirement.LightChannel.BLOCK),
                site(true, CropSite.SoilFact.loaded(FARMLAND, null), new CropSite.WaterFact(1, true),
                        CropSite.LightFact.observed(3, 15)));
        assertEquals(FieldEvaluation.Status.INVALID, blockLow.status());
        assertEquals(List.of(FieldIssue.Code.LIGHT_TOO_LOW), blockLow.issueCodes());
        RequirementCheck skyLow = CropRequirementEvaluator.check(requirement(0, 9, CropRequirement.LightChannel.SKY),
                site(true, CropSite.SoilFact.loaded(FARMLAND, null), new CropSite.WaterFact(1, true),
                        CropSite.LightFact.observed(15, 2)));
        assertEquals(FieldEvaluation.Status.INVALID, skyLow.status());
        assertEquals(List.of(FieldIssue.Code.LIGHT_TOO_LOW), skyLow.issueCodes());
        RequirementCheck lightUnknown = CropRequirementEvaluator.check(REQ, site(true,
                CropSite.SoilFact.loaded(FARMLAND, 3), new CropSite.WaterFact(1, true),
                CropSite.LightFact.unknown()));
        assertEquals(FieldEvaluation.Status.UNKNOWN, lightUnknown.status());
        assertEquals(List.of(FieldIssue.Code.LIGHT_UNKNOWN), lightUnknown.issueCodes());

        // Definite failure dominates unknown; unknown axes are all reported.
        CropSite mixed = site(true, CropSite.SoilFact.unknown(), new CropSite.WaterFact(0, true),
                CropSite.LightFact.unknown());
        RequirementCheck mixedCheck = CropRequirementEvaluator.check(REQ, mixed);
        assertEquals(FieldEvaluation.Status.INVALID, mixedCheck.status());
        assertEquals(List.of(FieldIssue.Code.SOIL_NOT_LOADED, FieldIssue.Code.WATER_MISSING,
                FieldIssue.Code.LIGHT_UNKNOWN), mixedCheck.issueCodes());
        RequirementCheck dimension = CropRequirementEvaluator.check(REQ, site(false,
                CropSite.SoilFact.loaded(FARMLAND, 7), new CropSite.WaterFact(9, true),
                CropSite.LightFact.observed(15, 15)));
        assertEquals(FieldEvaluation.Status.UNKNOWN, dimension.status());
        assertEquals(List.of(FieldIssue.Code.DIMENSION_MISMATCH), dimension.issueCodes());
    }

    @Test
    void readerExtractsSoilWaterLightFactsAndNeverAssumesDefaults() {
        Set<BlockPos> water = Set.of(new BlockPos(2, 64, 0), new BlockPos(0, 65, 0));
        WorldSnapshot snapshot = snapshot(0, 11L, 100L, Confidence.OBSERVED, window(water, Set.of(), "m5"));
        RecordingProbe probe = new RecordingProbe(Optional.of(CropLightProbe.Sample.of(3, 12)));
        CropRequirement req = requirement(5, 12, CropRequirement.LightChannel.ANY);
        CropSite site = new CropSiteReader(probe).read(snapshot, POS, req);
        assertTrue(site.dimensionMatches());
        assertEquals(11L, site.worldRevision());
        assertEquals(100L, site.observedAtTick());
        assertTrue(site.soil().loaded());
        assertEquals(FARMLAND, site.soil().blockId());
        assertEquals(5, site.soil().moisture());
        assertEquals(2, site.water().allowedSources());
        assertTrue(site.water().coverageComplete());
        assertTrue(site.light().available());
        assertEquals(3, site.light().blockLight());
        assertEquals(12, site.light().skyLight());
        assertEquals(1, probe.calls);
        assertEquals(FieldEvaluation.Status.VALID, CropRequirementEvaluator.check(req, site).status());

        // Missing/empty/throwing probe is UNKNOWN light, never inferred from daylight.
        CropSiteReader empty = new CropSiteReader(new RecordingProbe(Optional.empty()));
        assertFalse(empty.read(snapshot, POS, req).light().available());
        CropSiteReader unsupported = new CropSiteReader(CropLightProbe.unsupported());
        assertEquals(List.of(FieldIssue.Code.LIGHT_UNKNOWN),
                CropRequirementEvaluator.check(req, unsupported.read(snapshot, POS, req)).issueCodes());
        CropSiteReader absent = CropSiteReader.withoutLightProbe();
        assertEquals(List.of(FieldIssue.Code.LIGHT_UNKNOWN),
                CropRequirementEvaluator.check(req, absent.read(snapshot, POS, req)).issueCodes());
        CropSiteReader throwing = new CropSiteReader((snap, pos) -> {
            throw new IllegalStateException("probe secret");
        });
        CropSite thrown = throwing.read(snapshot, POS, req);
        assertFalse(thrown.light().available());
        assertEquals(FieldEvaluation.Status.UNKNOWN,
                CropRequirementEvaluator.check(requirement(5, 0, CropRequirement.LightChannel.ANY), thrown).status());
    }

    @Test
    void waterSearchHonorsRadiusDyAllowedIdsAndUnknownCoverage() {
        RecordingProbe probe = new RecordingProbe(Optional.of(CropLightProbe.Sample.of(15, 15)));
        CropSiteReader reader = new CropSiteReader(probe);
        CropRequirement lightOnly = requirement(3, 0, CropRequirement.LightChannel.ANY);

        // No water anywhere, center is farmland -> missing, not valid and not "center water assumed".
        CropSite none = reader.read(snapshot(0, 1L, 1L, Confidence.OBSERVED, window(Set.of(), Set.of(), "m3")),
                POS, lightOnly);
        assertEquals(0, none.water().allowedSources());
        assertTrue(none.water().coverageComplete());
        assertEquals(List.of(FieldIssue.Code.WATER_MISSING),
                CropRequirementEvaluator.check(lightOnly, none).issueCodes());

        // Water outside horizontal radius 4 (dx=5) is ignored.
        List<BlockView> plusOutside = new ArrayList<>(window(Set.of(), Set.of(), "m3"));
        plusOutside.add(water(new BlockPos(5, 64, 0)));
        plusOutside.add(water(new BlockPos(-5, 64, 0)));
        CropSite outside = reader.read(snapshot(0, 1L, 1L, Confidence.OBSERVED, plusOutside), POS, lightOnly);
        assertEquals(0, outside.water().allowedSources());
        assertEquals(List.of(FieldIssue.Code.WATER_MISSING),
                CropRequirementEvaluator.check(lightOnly, outside).issueCodes());

        // Water at dy=-1 or dy=+2 is outside the declared dy [0,1] window.
        List<BlockView> verticalOutside = new ArrayList<>(window(Set.of(), Set.of(), "m3"));
        verticalOutside.add(water(new BlockPos(1, 63, 0)));
        verticalOutside.add(water(new BlockPos(1, 66, 0)));
        CropSite badDy = reader.read(snapshot(0, 1L, 1L, Confidence.OBSERVED, verticalOutside), POS, lightOnly);
        assertEquals(0, badDy.water().allowedSources());
        assertEquals(List.of(FieldIssue.Code.WATER_MISSING),
                CropRequirementEvaluator.check(lightOnly, badDy).issueCodes());

        // Water at the extreme allowed corner (dx=4, dy=+1) counts when loaded.
        CropSite edge = reader.read(snapshot(0, 1L, 1L, Confidence.OBSERVED,
                window(Set.of(new BlockPos(4, 65, 0)), Set.of(), "m3")), POS, lightOnly);
        assertEquals(1, edge.water().allowedSources());
        assertTrue(edge.water().coverageComplete());
        assertEquals(FieldEvaluation.Status.VALID, CropRequirementEvaluator.check(lightOnly, edge).status());

        // Flowing water / another fluid is not counted for an allow-list containing only water.
        List<BlockView> otherFluid = window(Set.of(), Set.of(), Set.of(), "m3",
                java.util.Map.of(new BlockPos(2, 64, 0), "minecraft:flowing_water",
                        new BlockPos(1, 64, 0), "test:oil"));
        CropSite notAllowed = reader.read(snapshot(0, 1L, 1L, Confidence.OBSERVED, otherFluid), POS, lightOnly);
        assertEquals(0, notAllowed.water().allowedSources());
        assertEquals(List.of(FieldIssue.Code.WATER_MISSING),
                CropRequirementEvaluator.check(lightOnly, notAllowed).issueCodes());

        // An explicitly allowed mod block id is counted when data permits it.
        CropRequirement oilReq = new CropRequirement(
                CropRequirement.Soil.of(Set.of(FARMLAND), 0),
                CropRequirement.Water.of(Set.of("test:oil"), 4, 0, 1),
                CropRequirement.Light.of(0, CropRequirement.LightChannel.ANY));
        assertEquals(1, reader.read(snapshot(0, 1L, 1L, Confidence.OBSERVED, otherFluid), POS, oilReq)
                .water().allowedSources());

        // Any unloaded block inside the window makes coverage incomplete -> WATER_UNKNOWN even with a source.
        Set<BlockPos> oneUnloaded = Set.of(new BlockPos(-4, 65, -4));
        CropSite unloadedWindow = reader.read(snapshot(0, 1L, 1L, Confidence.OBSERVED,
                window(Set.of(new BlockPos(2, 64, 0)), oneUnloaded, "m3")), POS, lightOnly);
        assertEquals(1, unloadedWindow.water().allowedSources());
        assertFalse(unloadedWindow.water().coverageComplete());
        assertEquals(List.of(FieldIssue.Code.WATER_UNKNOWN),
                CropRequirementEvaluator.check(lightOnly, unloadedWindow).issueCodes());

        // A block completely absent from the snapshot is also unknown coverage, not dry ground.
        List<BlockView> missing = window(Set.of(new BlockPos(2, 64, 0)), Set.of(), Set.of(new BlockPos(1, 64, 1)),
                "m3", java.util.Map.of());
        CropSite missingWindow = reader.read(snapshot(0, 1L, 1L, Confidence.OBSERVED, missing), POS, lightOnly);
        assertFalse(missingWindow.water().coverageComplete());
        assertEquals(FieldEvaluation.Status.UNKNOWN, CropRequirementEvaluator.check(lightOnly, missingWindow).status());
    }

    @Test
    void soilMoistureStatesUnloadedAndDimensionMismatchFailClosed() {
        RecordingProbe probe = new RecordingProbe(Optional.of(CropLightProbe.Sample.of(15, 15)));
        CropSiteReader reader = new CropSiteReader(probe);
        Set<BlockPos> water = Set.of(new BlockPos(2, 64, 0));
        CropRequirement dryOk = requirement(0, 0, CropRequirement.LightChannel.ANY);
        CropRequirement moist = requirement(1, 0, CropRequirement.LightChannel.ANY);

        for (String malformed : List.of("m8", "m", "m10", "moisture5", "", "M3")) {
            CropSite site = reader.read(snapshot(0, 1L, 1L, Confidence.OBSERVED, window(water, Set.of(), malformed)),
                    POS, moist);
            assertTrue(site.soil().loaded());
            assertEquals(FARMLAND, site.soil().blockId());
            assertNull(site.soil().moisture(), malformed);
            assertEquals(List.of(FieldIssue.Code.SOIL_MOISTURE_UNKNOWN),
                    CropRequirementEvaluator.check(moist, site).issueCodes());
            assertEquals(FieldEvaluation.Status.VALID, CropRequirementEvaluator.check(dryOk, site).status());
        }
        for (int moisture = 0; moisture <= 7; moisture++) {
            CropSite site = reader.read(snapshot(0, 1L, 1L, Confidence.OBSERVED, window(water, Set.of(), "m" + moisture)),
                    POS, moist);
            assertEquals(moisture, site.soil().moisture());
            assertEquals(moisture >= 1, CropRequirementEvaluator.check(moist, site).status() == FieldEvaluation.Status.VALID);
        }
        // A different loaded soil block is not allowed unless the requirement data allows it.
        List<BlockView> dirt = new ArrayList<>(window(water, Set.of(), "m7"));
        dirt.removeIf(block -> block.pos().equals(CENTER));
        dirt.add(block(CENTER, "minecraft:dirt", true, "m7"));
        CropSite dirtSite = reader.read(snapshot(0, 1L, 1L, Confidence.OBSERVED, dirt), POS, moist);
        assertEquals("minecraft:dirt", dirtSite.soil().blockId());
        assertEquals(List.of(FieldIssue.Code.SOIL_NOT_ALLOWED),
                CropRequirementEvaluator.check(moist, dirtSite).issueCodes());

        // An unloaded center block is SOIL_NOT_LOADED and also makes water coverage incomplete.
        CropSite centerUnloaded = reader.read(snapshot(0, 1L, 1L, Confidence.OBSERVED,
                window(water, Set.of(CENTER), "m3")), POS, moist);
        assertFalse(centerUnloaded.soil().loaded());
        assertFalse(centerUnloaded.soil().moisture() != null);
        assertFalse(centerUnloaded.water().coverageComplete());
        RequirementCheck centerCheck = CropRequirementEvaluator.check(moist, centerUnloaded);
        assertEquals(FieldEvaluation.Status.UNKNOWN, centerCheck.status());
        assertTrue(centerCheck.issueCodes().contains(FieldIssue.Code.SOIL_NOT_LOADED));
        assertTrue(centerCheck.issueCodes().contains(FieldIssue.Code.WATER_UNKNOWN));

        // Dimension mismatch yields a non-matching site with no facts and no probe call.
        RecordingProbe mismatchProbe = new RecordingProbe(Optional.of(CropLightProbe.Sample.of(15, 15)));
        WorldPos foreign = new WorldPos(1, CENTER);
        CropSite mismatch = new CropSiteReader(mismatchProbe).read(
                snapshot(0, 1L, 1L, Confidence.OBSERVED, window(water, Set.of(), "m7")), foreign, moist);
        assertFalse(mismatch.dimensionMatches());
        assertFalse(mismatch.soil().loaded());
        assertFalse(mismatch.water().coverageComplete());
        assertFalse(mismatch.light().available());
        assertEquals(0, mismatchProbe.calls);
        RequirementCheck mismatchCheck = CropRequirementEvaluator.check(moist, mismatch);
        assertEquals(FieldEvaluation.Status.UNKNOWN, mismatchCheck.status());
        assertEquals(List.of(FieldIssue.Code.DIMENSION_MISMATCH), mismatchCheck.issueCodes());

        // Invalid fact shapes are rejected at construction.
        assertThrows(IllegalArgumentException.class, () -> new CropSite.SoilFact(true, "", null));
        assertThrows(IllegalArgumentException.class, () -> new CropSite.SoilFact(false, FARMLAND, null));
        assertThrows(IllegalArgumentException.class, () -> new CropSite.SoilFact(false, "", 1));
        assertThrows(IllegalArgumentException.class, () -> CropSite.SoilFact.loaded(FARMLAND, 8));
        assertThrows(IllegalArgumentException.class, () -> new CropSite.WaterFact(-1, true));
        assertThrows(IllegalArgumentException.class, () -> new CropSite.LightFact(false, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> CropSite.LightFact.observed(16, 0));
        assertThrows(IllegalArgumentException.class, () -> CropLightProbe.Sample.of(-1, 0));
        assertThrows(IllegalArgumentException.class, () -> CropLightProbe.Sample.of(0, 16));
        assertThrows(IllegalArgumentException.class, () -> new CropSite(POS, -1L, 0L, true,
                CropSite.SoilFact.unknown(), CropSite.WaterFact.unknown(), CropSite.LightFact.unknown()));
        assertThrows(NullPointerException.class, () -> reader.read(null, POS, moist));
        assertThrows(NullPointerException.class, () -> reader.read(
                snapshot(0, 1L, 1L, Confidence.OBSERVED, List.of()), POS, null));
        assertThrows(NullPointerException.class, () -> CropRequirementEvaluator.check(null, goodSite()));
        assertThrows(NullPointerException.class, () -> CropRequirementEvaluator.check(moist, null));
    }
}
