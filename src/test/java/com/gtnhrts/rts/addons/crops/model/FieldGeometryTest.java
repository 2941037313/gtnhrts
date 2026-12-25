package com.gtnhrts.rts.addons.crops.model;

import static com.gtnhrts.rts.addons.crops.model.fakes.CropTestFixtures.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.world.BlockPos;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** P121 7x7 geometry, multi-field structure, all-or-nothing field set validation. */
final class FieldGeometryTest {

    private static final CropSpeciesId A = sp("alpha");

    private static boolean hasCode(FieldSetValidator.Result result, FieldIssue.Code code) {
        return result.issues().stream().anyMatch(issue -> issue.code() == code);
    }

    private static long countCode(FieldSetValidator.Result result, FieldIssue.Code code) {
        return result.issues().stream().filter(issue -> issue.code() == code).count();
    }

    @Test
    void frozenSevenBySevenShapeAndLocalIndexRoundTrip() {
        assertEquals(7, FieldShape.SIDE);
        assertEquals(49, FieldShape.CELL_COUNT);
        assertEquals(64, FieldShape.MAX_FIELDS_PER_SET);
        assertTrue(FieldShape.inBounds(0, 0));
        assertTrue(FieldShape.inBounds(6, 6));
        assertFalse(FieldShape.inBounds(-1, 0));
        assertFalse(FieldShape.inBounds(0, 7));
        assertFalse(FieldShape.inBounds(7, 7));
        for (int x = 0; x <= 6; x++) {
            for (int z = 0; z <= 6; z++) {
                int index = FieldShape.index(x, z);
                assertEquals(x, FieldShape.localX(index));
                assertEquals(z, FieldShape.localZ(index));
            }
        }
        assertThrows(IllegalArgumentException.class, () -> FieldShape.index(7, 0));
        assertThrows(IllegalArgumentException.class, () -> FieldShape.localX(-1));
        assertThrows(IllegalArgumentException.class, () -> FieldShape.localZ(49));
    }

    @Test
    void validFieldNormalizesCellsAndDisabledFieldsAreStillValidated() {
        CropField field = field("field-a", 0, new BlockPos(10, 64, 20), 50, false,
                crop(6, 6, A), waterCell(3, 3), FieldCell.unused(0, 1), crop(0, 0, A));
        List<FieldCell> cells = field.cells();
        assertEquals(List.of("0,0:CROP", "0,1:UNUSED", "3,3:WATER", "6,6:CROP"),
                cells.stream().map(cell -> cell.localX() + "," + cell.localZ() + ":" + cell.role()).toList());
        assertEquals(List.of(new BlockPosKey(0, 0), new BlockPosKey(6, 6)),
                field.cropCells().stream().map(cell -> new BlockPosKey(cell.localX(), cell.localZ())).toList());
        FieldSetValidator.Result result = FieldSetValidator.validate(FieldSet.of(field));
        assertTrue(result.valid());
        assertTrue(result.issues().isEmpty());
        assertTrue(FieldSetValidator.validateField(field).valid());

        CropField disabledBad = field("disabled-bad", 0, new BlockPos(30, 64, 20), 10, true,
                crop(-1, 0, A));
        FieldSetValidator.Result disabledResult = FieldSetValidator.validate(FieldSet.of(disabledBad));
        assertFalse(disabledResult.valid());
        assertTrue(hasCode(disabledResult, FieldIssue.Code.CELL_OUT_OF_BOUNDS));
    }

    private record BlockPosKey(int x, int z) {
    }

    @Test
    void outOfBoundsDuplicateAndNoCropCellsAreRejectedWithStableIssues() {
        CropField outOfBounds = field("out", 0, new BlockPos(0, 64, 0), 10, false,
                crop(-1, 0, A), crop(7, 0, A), crop(0, 7, A), crop(0, 0, A));
        FieldSetValidator.Result bounds = FieldSetValidator.validate(FieldSet.of(outOfBounds));
        assertFalse(bounds.valid());
        assertEquals(3, countCode(bounds, FieldIssue.Code.CELL_OUT_OF_BOUNDS));
        assertTrue(bounds.reasonCodes().contains("CROPS.MODEL.CELL_OUT_OF_BOUNDS"));

        CropField duplicate = field("dup", 0, new BlockPos(10, 64, 0), 10, false,
                crop(2, 2, A), waterCell(2, 2), crop(0, 0, A));
        FieldSetValidator.Result duplicateResult = FieldSetValidator.validateField(duplicate);
        assertFalse(duplicateResult.valid());
        assertEquals(1, countCode(duplicateResult, FieldIssue.Code.DUPLICATE_CELL));
        assertEquals(2, duplicateResult.issues().stream().filter(i -> i.localX() == 2 && i.localZ() == 2
                && i.code() == FieldIssue.Code.DUPLICATE_CELL).findFirst().orElseThrow().localX());

        CropField noCrop = field("no-crop", 0, new BlockPos(20, 64, 0), 10, false,
                waterCell(3, 3), FieldCell.unused(0, 0));
        FieldSetValidator.Result noCropResult = FieldSetValidator.validateField(noCrop);
        assertFalse(noCropResult.valid());
        assertEquals(1, countCode(noCropResult, FieldIssue.Code.NO_CROP_CELL));

        // A CROP cell outside the grid alone does not count as a valid crop cell.
        CropField onlyOutsideCrop = field("only-outside", 0, new BlockPos(30, 64, 0), 10, false,
                crop(7, 0, A), waterCell(3, 3));
        FieldSetValidator.Result onlyOutside = FieldSetValidator.validateField(onlyOutsideCrop);
        assertTrue(hasCode(onlyOutside, FieldIssue.Code.NO_CROP_CELL));
        assertTrue(hasCode(onlyOutside, FieldIssue.Code.CELL_OUT_OF_BOUNDS));
    }

    @Test
    void tooManyCellsFieldsDuplicateIdsAndCrossDimensionOrHeightAreRejected() {
        List<FieldCell> fifty = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            fifty.add(crop(i % 7, (i / 7) % 7, A));
        }
        CropField tooManyCells = new CropField("too-many", 0, new BlockPos(0, 64, 0), FieldPriority.of(10),
                false, fifty);
        FieldSetValidator.Result cellsResult = FieldSetValidator.validateField(tooManyCells);
        assertFalse(cellsResult.valid());
        assertTrue(hasCode(cellsResult, FieldIssue.Code.TOO_MANY_CELLS));
        assertTrue(hasCode(cellsResult, FieldIssue.Code.DUPLICATE_CELL));

        CropField dim0 = field("dim0", 0, new BlockPos(0, 64, 0), 10, false, crop(0, 0, A));
        CropField dim1 = field("dim1", 1, new BlockPos(20, 64, 0), 10, false, crop(0, 0, A));
        FieldSetValidator.Result crossDim = FieldSetValidator.validate(FieldSet.of(dim0, dim1));
        assertFalse(crossDim.valid());
        assertTrue(hasCode(crossDim, FieldIssue.Code.DIMENSION_MISMATCH));
        assertEquals("dim1", crossDim.issues().stream()
                .filter(issue -> issue.code() == FieldIssue.Code.DIMENSION_MISMATCH).findFirst().orElseThrow().fieldId());

        CropField otherY = field("other-y", 0, new BlockPos(20, 65, 0), 10, false, crop(0, 0, A));
        FieldSetValidator.Result yMismatch = FieldSetValidator.validate(FieldSet.of(dim0, otherY));
        assertFalse(yMismatch.valid());
        assertTrue(hasCode(yMismatch, FieldIssue.Code.Y_MISMATCH));

        CropField duplicateId = field("dim0", 0, new BlockPos(40, 64, 0), 10, false, crop(0, 0, A));
        FieldSetValidator.Result duplicateIds = FieldSetValidator.validate(FieldSet.of(dim0, duplicateId));
        assertFalse(duplicateIds.valid());
        assertTrue(hasCode(duplicateIds, FieldIssue.Code.DUPLICATE_FIELD_ID));
    }

    @Test
    void overlappingFootprintsRejectTheWholeSetAndAdjacentFootprintsAreAllowed() {
        CropField left = field("left", 0, new BlockPos(0, 64, 0), 10, false, crop(6, 3, A));
        CropField overlapping = field("overlap", 0, new BlockPos(6, 64, 0), 10, false, crop(0, 3, A));
        FieldSetValidator.Result overlap = FieldSetValidator.validate(FieldSet.of(left, overlapping));
        assertFalse(overlap.valid());
        assertEquals(2, countCode(overlap, FieldIssue.Code.FIELD_OVERLAP));
        assertTrue(overlap.issues().stream().anyMatch(i -> i.code() == FieldIssue.Code.FIELD_OVERLAP
                && i.fieldId().equals("left")));
        assertTrue(overlap.issues().stream().anyMatch(i -> i.code() == FieldIssue.Code.FIELD_OVERLAP
                && i.fieldId().equals("overlap")));

        // Exact 7-block spacing has no overlapping footprint and is valid.
        CropField adjacent = field("adjacent", 0, new BlockPos(7, 64, 0), 10, false, crop(0, 3, A));
        FieldSetValidator.Result clean = FieldSetValidator.validate(FieldSet.of(left, adjacent));
        assertTrue(clean.valid(), clean.issues().toString());
        CropField adjacentZ = field("adjacent-z", 0, new BlockPos(0, 64, 7), 10, false, crop(3, 0, A));
        assertTrue(FieldSetValidator.validate(FieldSet.of(left, adjacentZ)).valid());
        // Diagonal footprint overlap (one block corner/edge in both axes) is still rejected.
        CropField diagonal = field("diagonal", 0, new BlockPos(6, 64, 6), 10, false, crop(0, 0, A));
        FieldSetValidator.Result diagonalResult = FieldSetValidator.validate(FieldSet.of(left, diagonal));
        assertFalse(diagonalResult.valid());
        assertTrue(hasCode(diagonalResult, FieldIssue.Code.FIELD_OVERLAP));
    }

    @Test
    void atMostSixtyFourFieldsPerSetAndEmptySetIsExplicitlyValid() {
        FieldSetValidator.Result empty = FieldSetValidator.validate(FieldSet.empty());
        assertTrue(empty.valid());
        assertTrue(empty.issues().isEmpty());
        assertTrue(FieldSet.empty().isEmpty());

        List<CropField> sixtyFour = new ArrayList<>();
        for (int i = 0; i < 64; i++) {
            sixtyFour.add(field("f" + i, 0, new BlockPos(i * 7, 64, 0), 10, false, crop(0, 0, A)));
        }
        assertTrue(FieldSetValidator.validate(new FieldSet(sixtyFour)).valid());
        List<CropField> sixtyFive = new ArrayList<>(sixtyFour);
        sixtyFive.add(field("f64", 0, new BlockPos(64 * 7, 64, 0), 10, false, crop(0, 0, A)));
        FieldSetValidator.Result tooMany = FieldSetValidator.validate(new FieldSet(sixtyFive));
        assertFalse(tooMany.valid());
        assertTrue(hasCode(tooMany, FieldIssue.Code.TOO_MANY_FIELDS));
        assertThrows(IllegalArgumentException.class, () -> new FieldOrder(new FieldSet(sixtyFive)));
        assertThrows(NullPointerException.class, () -> FieldSetValidator.validate(null));
        assertThrows(NullPointerException.class, () -> FieldSetValidator.validateField(null));
        assertThrows(NullPointerException.class, () -> new FieldSet(
                java.util.Arrays.asList((CropField) null)));
        assertThrows(NullPointerException.class, () -> FieldCell.crop(0, 0, null));
        assertThrows(IllegalArgumentException.class, () -> new FieldCell(0, 0, FieldCell.Role.WATER, A));
        assertThrows(NullPointerException.class, () -> new FieldCell(0, 0, null, null));
        assertThrows(IllegalArgumentException.class, () -> new CropField("bad id", 0, new BlockPos(0, 64, 0),
                FieldPriority.normal(), false, List.of(crop(0, 0, A))));
    }
}
