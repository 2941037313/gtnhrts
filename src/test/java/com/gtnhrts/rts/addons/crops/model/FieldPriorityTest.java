package com.gtnhrts.rts.addons.crops.model;

import static com.gtnhrts.rts.addons.crops.model.fakes.CropTestFixtures.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.world.BlockPos;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/** P121 field priorities and deterministic ordering; disabled fields are skipped not deleted. */
final class FieldPriorityTest {

    private static final CropSpeciesId A = sp("alpha");

    private static CropField fieldAt(String id, int priority, boolean disabled, int x) {
        return field(id, 0, new BlockPos(x, 64, 0), priority, disabled, crop(0, 0, A));
    }

    @Test
    void priorityBoundsAndComparisonAreValidated() {
        assertEquals(0, FieldPriority.of(0).value());
        assertEquals(100, FieldPriority.of(100).value());
        assertEquals(50, FieldPriority.normal().value());
        assertTrue(FieldPriority.of(10).compareTo(FieldPriority.of(20)) < 0);
        assertEquals(0, FieldPriority.of(20).compareTo(FieldPriority.of(20)));
        assertThrows(IllegalArgumentException.class, () -> FieldPriority.of(-1));
        assertThrows(IllegalArgumentException.class, () -> FieldPriority.of(101));
        assertThrows(NullPointerException.class, () -> FieldPriority.of(5).compareTo(null));
    }

    @Test
    void ascendingPriorityThenFieldIdWithStableOrderAcrossInputPermutations() {
        CropField zeta = fieldAt("zeta", 10, false, 0);
        CropField alpha = fieldAt("alpha", 10, false, 7);
        CropField beta = fieldAt("beta", 50, false, 14);
        CropField gamma = fieldAt("gamma", 50, false, 21);
        CropField earlyButDisabled = fieldAt("disabled", 0, true, 28);
        CropField lowest = fieldAt("lowest", 0, false, 35);
        List<CropField> fields = new ArrayList<>(List.of(zeta, earlyButDisabled, beta, alpha, gamma, lowest));
        FieldSet originalSet = new FieldSet(fields);
        FieldOrder original = new FieldOrder(originalSet);
        assertEquals(List.of("lowest", "alpha", "zeta", "beta", "gamma"), original.fieldIds());
        assertEquals(5, original.size());
        assertFalse(original.isEmpty());
        assertEquals(List.of(0, 10, 10, 50, 50),
                original.fields().stream().map(field -> field.priority().value()).toList());
        assertEquals(originalSet, new FieldSet(fields));
        assertEquals(original.fieldIds(), new FieldOrder(new FieldSet(reversed(fields))).fieldIds());

        // Every input permutation produces the same order; priority ties use fieldId natural order.
        for (int rotation = 1; rotation < fields.size(); rotation++) {
            List<CropField> permuted = new ArrayList<>(fields);
            Collections.rotate(permuted, rotation);
            FieldOrder order = new FieldOrder(new FieldSet(permuted));
            assertEquals(original.fieldIds(), order.fieldIds());
            assertEquals(original.fieldIds(), new FieldOrder(new FieldSet(permuted)).fieldIds());
        }
        assertThrows(UnsupportedOperationException.class, () -> original.fields().clear());
        assertThrows(UnsupportedOperationException.class, () -> original.fieldIds().clear());
    }

    private static List<CropField> reversed(List<CropField> fields) {
        List<CropField> copy = new ArrayList<>(fields);
        Collections.reverse(copy);
        return copy;
    }

    @Test
    void disabledFieldsRemainInSetButAreSkippedByOrderAndAddingRemovingChangesOnlyOrder() {
        CropField first = fieldAt("a", 10, false, 0);
        CropField disabled = fieldAt("b", 0, true, 7);
        CropField third = fieldAt("c", 20, false, 14);
        FieldSet withDisabled = FieldSet.of(first, disabled, third);
        FieldSetValidator.Result valid = FieldSetValidator.validate(withDisabled);
        assertTrue(valid.valid());
        assertEquals(3, withDisabled.size());
        FieldOrder order = new FieldOrder(withDisabled);
        assertEquals(List.of("a", "c"), order.fieldIds());
        assertTrue(withDisabled.fields().stream().anyMatch(CropField::disabled));

        // Enabling the previously disabled field changes only its participation in the order.
        CropField enabled = disabled.disabledCopy(false);
        FieldOrder enabledOrder = new FieldOrder(FieldSet.of(first, enabled, third));
        assertEquals(List.of("b", "a", "c"), enabledOrder.fieldIds());
        assertEquals(List.of("a", "c"), order.fieldIds());
        assertTrue(FieldSetValidator.validate(withDisabled).valid());

        // Removing a field changes the order list but never changes another field's validity.
        FieldOrder afterRemoval = new FieldOrder(FieldSet.of(first, third));
        assertEquals(List.of("a", "c"), afterRemoval.fieldIds());
        assertEquals(valid.valid(), FieldSetValidator.validate(FieldSet.of(first, third)).valid());
        // An all-disabled valid set has an explicit empty order.
        FieldOrder allDisabled = new FieldOrder(FieldSet.of(disabled));
        assertTrue(allDisabled.isEmpty());
        assertTrue(allDisabled.fieldIds().isEmpty());
    }

    @Test
    void orderingRequiresStructurallyValidSetAndNeverRepairsInvalidGeometry() {
        CropField invalid = field("bad", 0, new BlockPos(0, 64, 0), 10, false, waterCell(3, 3));
        FieldSetValidator.Result result = FieldSetValidator.validate(FieldSet.of(invalid));
        assertFalse(result.valid());
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> new FieldOrder(FieldSet.of(invalid)));
        assertTrue(error.getMessage().contains("CROPS.MODEL.NO_CROP_CELL"));
        // Ordering a valid set does not mutate the set or make an overlapping set valid.
        assertThrows(NullPointerException.class, () -> new FieldOrder(null));
        FieldOrder emptyOrder = new FieldOrder(FieldSet.empty());
        assertTrue(emptyOrder.isEmpty());
    }
}
