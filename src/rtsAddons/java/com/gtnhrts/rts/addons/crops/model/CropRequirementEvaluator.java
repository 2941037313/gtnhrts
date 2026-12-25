package com.gtnhrts.rts.addons.crops.model;

import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;

/**
 * Pure, read-only requirement and field evaluation. A CROP cell is VALID only when soil, water and
 * light are all determined and satisfied; any definite failure makes the cell/field INVALID, and
 * otherwise any missing/unloaded/unprobed fact makes it UNKNOWN. No random number, wall clock,
 * world write, file IO or background work exists here.
 */
public final class CropRequirementEvaluator {

    public record RequirementCheck(FieldEvaluation.Status status, List<FieldIssue.Code> issueCodes) {

        public RequirementCheck {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(issueCodes, "issueCodes");
            TreeSet<Integer> ordered = new TreeSet<>();
            for (FieldIssue.Code code : issueCodes) {
                ordered.add(Objects.requireNonNull(code, "code").ordinal());
            }
            List<FieldIssue.Code> copy = new ArrayList<>();
            for (Integer ordinal : ordered) {
                copy.add(FieldIssue.Code.values()[ordinal]);
            }
            issueCodes = Collections.unmodifiableList(copy);
        }
    }

    private CropRequirementEvaluator() {
    }

    /** Evaluates one requirement against already-read site facts; no IO and no defaults. */
    public static RequirementCheck check(CropRequirement requirement, CropSite site) {
        Objects.requireNonNull(requirement, "requirement");
        Objects.requireNonNull(site, "site");
        List<FieldIssue.Code> codes = new ArrayList<>();
        if (!site.dimensionMatches()) {
            codes.add(FieldIssue.Code.DIMENSION_MISMATCH);
            return new RequirementCheck(FieldEvaluation.Status.UNKNOWN, codes);
        }
        boolean invalid = false;
        boolean unknown = false;

        CropRequirement.Soil requiredSoil = requirement.soil();
        CropSite.SoilFact soil = site.soil();
        if (!soil.loaded()) {
            codes.add(FieldIssue.Code.SOIL_NOT_LOADED);
            unknown = true;
        } else if (!requiredSoil.allowedBlockIds().contains(soil.blockId())) {
            codes.add(FieldIssue.Code.SOIL_NOT_ALLOWED);
            invalid = true;
        } else if (requiredSoil.minMoisture() > 0) {
            if (soil.moisture() == null) {
                codes.add(FieldIssue.Code.SOIL_MOISTURE_UNKNOWN);
                unknown = true;
            } else if (soil.moisture() < requiredSoil.minMoisture()) {
                codes.add(FieldIssue.Code.SOIL_MOISTURE_TOO_LOW);
                invalid = true;
            }
        }

        CropSite.WaterFact water = site.water();
        if (!water.coverageComplete()) {
            codes.add(FieldIssue.Code.WATER_UNKNOWN);
            unknown = true;
        } else if (water.allowedSources() <= 0) {
            codes.add(FieldIssue.Code.WATER_MISSING);
            invalid = true;
        }

        CropSite.LightFact light = site.light();
        if (!light.available()) {
            codes.add(FieldIssue.Code.LIGHT_UNKNOWN);
            unknown = true;
        } else {
            int effective = switch (requirement.light().channel()) {
                case BLOCK -> light.blockLight();
                case SKY -> light.skyLight();
                case ANY -> Math.max(light.blockLight(), light.skyLight());
            };
            if (effective < requirement.light().minStrength()) {
                codes.add(FieldIssue.Code.LIGHT_TOO_LOW);
                invalid = true;
            }
        }

        FieldEvaluation.Status status = invalid ? FieldEvaluation.Status.INVALID
                : unknown ? FieldEvaluation.Status.UNKNOWN : FieldEvaluation.Status.VALID;
        return new RequirementCheck(status, codes);
    }

    public static FieldEvaluation evaluate(CropField field, CropCatalog catalog, WorldSnapshot snapshot,
            CropLightProbe lightProbe) {
        Objects.requireNonNull(snapshot, "snapshot");
        return evaluate(field, catalog, snapshot, lightProbe, snapshot.revision());
    }

    /**
     * @param expectedWorldRevision caller's minimum acceptable world revision; a snapshot with an
     *                              older revision (or non-actionable observation confidence) is
     *                              reported as UNKNOWN/SNAPSHOT_STALE without using its facts.
     */
    public static FieldEvaluation evaluate(CropField field, CropCatalog catalog, WorldSnapshot snapshot,
            CropLightProbe lightProbe, long expectedWorldRevision) {
        Objects.requireNonNull(field, "field");
        Objects.requireNonNull(catalog, "catalog");
        Objects.requireNonNull(snapshot, "snapshot");
        if (expectedWorldRevision < 0) {
            throw new IllegalArgumentException("expectedWorldRevision must be >= 0");
        }
        String catalogVersion = catalog.version();
        FieldSetValidator.Result structural = FieldSetValidator.validateField(field);
        if (!structural.valid()) {
            return new FieldEvaluation(field.fieldId(), FieldEvaluation.Status.INVALID, List.of(),
                    structural.issues(), snapshot.revision(), snapshot.tick(), catalogVersion);
        }
        if (!CropSiteReader.actionableObservation(snapshot) || snapshot.revision() < expectedWorldRevision) {
            return new FieldEvaluation(field.fieldId(), FieldEvaluation.Status.UNKNOWN, List.of(),
                    List.of(FieldIssue.fieldLevel(FieldIssue.Code.SNAPSHOT_STALE, field.fieldId(), "")),
                    snapshot.revision(), snapshot.tick(), catalogVersion);
        }
        if (field.dimension() != snapshot.dimension()) {
            return new FieldEvaluation(field.fieldId(), FieldEvaluation.Status.INVALID, List.of(),
                    List.of(FieldIssue.fieldLevel(FieldIssue.Code.DIMENSION_MISMATCH, field.fieldId(), "")),
                    snapshot.revision(), snapshot.tick(), catalogVersion);
        }

        CropSiteReader reader = new CropSiteReader(lightProbe);
        Map<BlockPos, com.gtnhrts.rts.api.world.BlockView> index = CropSiteReader.indexOf(snapshot);
        List<FieldEvaluation.CellResult> cellResults = new ArrayList<>();
        List<FieldIssue> allIssues = new ArrayList<>();
        FieldEvaluation.Status fieldStatus = FieldEvaluation.Status.VALID;
        for (FieldCell cell : field.cropCells()) {
            FieldEvaluation.Status cellStatus;
            List<FieldIssue> cellIssues = new ArrayList<>();
            try {
                CropSpecies species = catalog.speciesById(cell.species()).orElse(null);
                if (species == null) {
                    cellStatus = FieldEvaluation.Status.UNKNOWN;
                    cellIssues.add(FieldIssue.cellLevel(FieldIssue.Code.SPECIES_UNKNOWN, field.fieldId(),
                            cell.localX(), cell.localZ(), ""));
                } else {
                    WorldPos position = new WorldPos(field.dimension(),
                            new BlockPos(field.origin().x() + cell.localX(), field.origin().y(),
                                    field.origin().z() + cell.localZ()));
                    CropSite site = reader.readIndexed(snapshot, index, position, species.requirement());
                    RequirementCheck check = check(species.requirement(), site);
                    cellStatus = check.status();
                    for (FieldIssue.Code code : check.issueCodes()) {
                        cellIssues.add(FieldIssue.cellLevel(code, field.fieldId(), cell.localX(), cell.localZ(), ""));
                    }
                }
            } catch (Throwable failure) {
                rethrowIfFatal(failure);
                cellStatus = FieldEvaluation.Status.UNKNOWN;
                cellIssues.add(FieldIssue.cellLevel(FieldIssue.Code.EVALUATION_FAILED, field.fieldId(),
                        cell.localX(), cell.localZ(), ""));
            }
            FieldEvaluation.CellResult result = new FieldEvaluation.CellResult(cell.localX(), cell.localZ(),
                    cell.species(), cellStatus, cellIssues);
            cellResults.add(result);
            allIssues.addAll(cellIssues);
            fieldStatus = FieldEvaluation.Status.combine(fieldStatus, cellStatus);
        }
        if (fieldStatus == FieldEvaluation.Status.VALID && cellResults.isEmpty()) {
            // Structural validation above guarantees at least one CROP cell, so this is defensive only.
            fieldStatus = FieldEvaluation.Status.UNKNOWN;
        }
        return new FieldEvaluation(field.fieldId(), fieldStatus, cellResults, allIssues,
                snapshot.revision(), snapshot.tick(), catalogVersion);
    }

    public static List<FieldEvaluation> evaluateAll(FieldSet fieldSet, CropCatalog catalog,
            WorldSnapshot snapshot, CropLightProbe lightProbe) {
        Objects.requireNonNull(snapshot, "snapshot");
        return evaluateAll(fieldSet, catalog, snapshot, lightProbe, snapshot.revision());
    }

    /**
     * Evaluates every field in the set independently; an exception in one field is isolated to
     * that field as UNKNOWN/EVALUATION_FAILED and never prevents evaluating the remaining fields.
     * An empty set explicitly returns an empty list.
     */
    public static List<FieldEvaluation> evaluateAll(FieldSet fieldSet, CropCatalog catalog,
            WorldSnapshot snapshot, CropLightProbe lightProbe, long expectedWorldRevision) {
        Objects.requireNonNull(fieldSet, "fieldSet");
        Objects.requireNonNull(catalog, "catalog");
        Objects.requireNonNull(snapshot, "snapshot");
        if (fieldSet.isEmpty()) {
            return List.of();
        }
        String catalogVersion = catalog.version();
        List<FieldEvaluation> evaluations = new ArrayList<>();
        for (CropField field : fieldSet.fields()) {
            try {
                evaluations.add(evaluate(field, catalog, snapshot, lightProbe, expectedWorldRevision));
            } catch (Throwable failure) {
                rethrowIfFatal(failure);
                evaluations.add(new FieldEvaluation(field.fieldId(), FieldEvaluation.Status.UNKNOWN, List.of(),
                        List.of(FieldIssue.fieldLevel(FieldIssue.Code.EVALUATION_FAILED, field.fieldId(), "")),
                        snapshot.revision(), snapshot.tick(), catalogVersion));
            }
        }
        return List.copyOf(evaluations);
    }

    private static void rethrowIfFatal(Throwable failure) {
        if (failure instanceof VirtualMachineError || failure instanceof ThreadDeath) {
            if (failure instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(failure);
        }
    }
}
