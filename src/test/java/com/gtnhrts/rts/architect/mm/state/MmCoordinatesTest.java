package com.gtnhrts.rts.architect.mm.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Transform;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** P100 whitelist NBT reader, transform 24x8 domain and coordinate/selection validation. */
final class MmCoordinatesTest {

    private static Map<String, Object> grid(int x, int y, int z) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("x", x);
        map.put("y", y);
        map.put("z", z);
        return map;
    }

    private static Map<String, Object> transform(String forward, String up, Object mask) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("forward", forward);
        map.put("up", up);
        map.put("mirrorMask", mask);
        return map;
    }

    private static Map<String, Object> base() {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("placeMode", "MOVING");
        raw.put("coordA", grid(1, 64, 0));
        raw.put("coordB", grid(2, 64, 0));
        raw.put("coordC", grid(3, 64, 0));
        raw.put("arraySpan", grid(2, 0, -1));
        raw.put("transform", transform("south", "up", 5));
        raw.put("cable", "mm:wire");
        raw.put("charge", 125L);
        raw.put("installedUpgrades", new ArrayList<>(List.of("speed")));
        return raw;
    }

    private static Face opposite(Face face) {
        return switch (face) {
            case UP -> Face.DOWN;
            case DOWN -> Face.UP;
            case NORTH -> Face.SOUTH;
            case SOUTH -> Face.NORTH;
            case WEST -> Face.EAST;
            case EAST -> Face.WEST;
        };
    }

    @Test
    void transformDomainIsExactlyTwentyFourRotationsTimesEightMirrors() {
        int valid = 0;
        int invalid = 0;
        for (Face forward : Face.values()) {
            for (Face up : Face.values()) {
                boolean expectValid = forward != up && forward != opposite(up);
                for (int mask = 0; mask <= MmTransformReader.MIRROR_MASK_MAX; mask++) {
                    String problem = MmTransformReader.problem(forward.name(), up.name(), mask);
                    Optional<Transform> parsed = MmTransformReader.read(forward.name(), up.name(), mask);
                    if (expectValid) {
                        valid++;
                        assertEquals("", problem);
                        assertTrue(parsed.isPresent());
                        assertEquals(new Transform(forward, up, mask), parsed.get());
                        assertTrue(MmTransformReader.isValid(parsed.get()));
                    } else {
                        invalid++;
                        assertEquals("notOrthogonal", problem);
                        assertTrue(parsed.isEmpty());
                        assertFalse(MmTransformReader.isValid(new Transform(forward, up, mask)));
                    }
                }
            }
        }
        assertEquals(192, valid);
        assertEquals(96, invalid);
        assertEquals(new Transform(Face.SOUTH, Face.UP, 5), MmTransformReader.read(" south ", "UP", 5).orElseThrow());
        assertEquals("unknownForward", MmTransformReader.problem("SIDEWAYS", "UP", 0));
        assertEquals("unknownUp", MmTransformReader.problem("NORTH", "Ceiling", 0));
        assertEquals("unknownForward", MmTransformReader.problem(null, "UP", 0));
        assertEquals("unknownUp", MmTransformReader.problem("NORTH", null, 0));
        assertEquals("mirrorMaskOutOfRange", MmTransformReader.problem("NORTH", "UP", -1));
        assertEquals("mirrorMaskOutOfRange", MmTransformReader.problem("NORTH", "UP", 8));
        assertTrue(MmTransformReader.parseFace("north").isPresent());
        assertTrue(MmTransformReader.parseFace("sideways").isEmpty());
        assertTrue(MmTransformReader.parseFace(null).isEmpty());
        assertTrue(MmTransformReader.isValid(MmTransformReader.placeholder()));
        assertFalse(MmTransformReader.isValid(null));
    }

    @Test
    void nbtReaderProjectsOnlyWhitelistedFieldsAsImmutableCopies() {
        Map<String, Object> raw = base();
        raw.put("installedUpgrades", new ArrayList<>(List.of("range", "speed", "speed")));
        raw.put("charge", 250);
        raw.put("Items", new ArrayList<>(List.of(Map.of("id", "secret"))));
        raw.put("Inventory", Map.of("owner", "private"));
        raw.put("owner", "private");
        raw.put("energy", Map.of("stored", 999));
        Map<String, Object> copy = deepCopy(raw);

        MmNbtReader.Result result = MmNbtReader.read(raw);
        assertTrue(result.ok());
        assertEquals("", result.code());
        assertTrue(result.notes().isEmpty());
        MmNbtSnapshot snapshot = result.snapshot();
        assertEquals(Optional.of("MOVING"), snapshot.placeMode());
        assertEquals(Optional.of(new GridPos(1, 64, 0)), snapshot.coordA());
        assertEquals(Optional.of(new GridPos(2, 64, 0)), snapshot.coordB());
        assertEquals(Optional.of(new GridPos(3, 64, 0)), snapshot.coordC());
        assertEquals(Optional.of(new GridPos(2, 0, -1)), snapshot.arraySpan());
        assertEquals(Optional.of(new Transform(Face.SOUTH, Face.UP, 5)), snapshot.transform());
        assertEquals(Optional.of("mm:wire"), snapshot.cable());
        assertEquals(OptionalLong.of(250L), snapshot.charge());
        assertEquals(Optional.of(Set.of("range", "speed")), snapshot.installedUpgrades());
        assertThrows(UnsupportedOperationException.class,
                () -> snapshot.installedUpgrades().orElseThrow().add("warp"));
        assertEquals(copy, raw, "input compound must not be modified");

        // Unknown/dangerous keys are never projected into the snapshot (the immutable view has no
        // raw map or write handle at all).
        for (java.lang.reflect.RecordComponent component : MmNbtSnapshot.class.getRecordComponents()) {
            assertFalse(component.getName().equals("Items") || component.getName().equals("Inventory")
                    || component.getName().equals("owner") || component.getName().equals("energy"));
        }

        MmNbtReader.Result nullRaw = MmNbtReader.read(null);
        assertTrue(nullRaw.ok());
        assertEquals(MmNbtSnapshot.empty(), nullRaw.snapshot());
        assertEquals(Optional.empty(), nullRaw.snapshot().placeMode());
        assertEquals(OptionalLong.empty(), nullRaw.snapshot().charge());
        assertEquals(Optional.empty(), nullRaw.snapshot().installedUpgrades());
        assertTrue(MmNbtReader.read(Map.of()).ok());
        assertTrue(MmNbtReader.read(Map.of()).snapshot().equals(MmNbtSnapshot.empty()));

        Map<String, Object> minimal = new LinkedHashMap<>();
        minimal.put("placeMode", "MOVING");
        minimal.put("coordA", grid(-1, 0, 1));
        minimal.put("arraySpan", grid(-3, -4, -5));
        minimal.put("installedUpgrades", new ArrayList<>());
        MmNbtSnapshot sparse = MmNbtReader.read(minimal).snapshot();
        assertEquals(Optional.of("MOVING"), sparse.placeMode());
        assertEquals(Optional.of(new GridPos(-1, 0, 1)), sparse.coordA());
        assertEquals(Optional.empty(), sparse.coordB());
        assertEquals(Optional.empty(), sparse.coordC());
        assertEquals(Optional.empty(), sparse.transform());
        assertEquals(Optional.of(new GridPos(-3, -4, -5)), sparse.arraySpan());
        assertEquals(Optional.empty(), sparse.cable());
        assertEquals(OptionalLong.empty(), sparse.charge());
        assertEquals(Optional.of(Set.of()), sparse.installedUpgrades());
        assertTrue(MmNbtReader.WHITELIST_KEYS.contains("placeMode"));
        assertEquals(9, MmNbtReader.WHITELIST_KEYS.size());
    }

    private static Map<String, Object> deepCopy(Map<String, Object> raw) {
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : raw.entrySet()) {
            Object value = entry.getValue();
            if (value instanceof Map<?, ?> map) {
                Map<String, Object> nested = new LinkedHashMap<>();
                for (Map.Entry<?, ?> inner : map.entrySet()) {
                    nested.put((String) inner.getKey(), inner.getValue());
                }
                copy.put(entry.getKey(), nested);
            } else if (value instanceof List<?> list) {
                copy.put(entry.getKey(), new ArrayList<>(list));
            } else {
                copy.put(entry.getKey(), value);
            }
        }
        return copy;
    }

    private static void assertRejected(Map<String, Object> raw, String note) {
        MmNbtReader.Result result = MmNbtReader.read(raw);
        assertEquals(MmNbtReader.Status.REJECTED, result.status(), note);
        assertEquals("RTS-BLD-028", result.code());
        assertEquals(MmNbtSnapshot.empty(), result.snapshot());
        assertTrue(result.notes().contains(note), note + " in " + result.notes());
    }

    @Test
    void malformedOversizeOrOverdeepNbtIsRejectedWith028AndStableNotes() {
        Map<String, Object> raw;
        raw = base();
        raw.put("placeMode", 17);
        assertRejected(raw, "invalidPlaceMode");
        raw = base();
        raw.put("placeMode", "   ");
        assertRejected(raw, "invalidPlaceMode");
        raw = base();
        raw.put("coordA", Map.of("x", 1, "y", 2));
        assertRejected(raw, "invalidCoordinate:coordA");
        raw = base();
        raw.put("coordB", Map.of("x", 1, "y", 2, "z", 3, "w", 4));
        assertRejected(raw, "invalidCoordinate:coordB");
        raw = base();
        raw.put("coordC", Map.of("x", 1.5, "y", 2, "z", 3));
        assertRejected(raw, "invalidCoordinate:coordC");
        raw = base();
        raw.put("coordC", Map.of("x", 3_000_000_000L, "y", 2, "z", 3));
        assertRejected(raw, "invalidCoordinate:coordC");
        raw = base();
        raw.put("transform", transform("UP", "DOWN", 0));
        assertRejected(raw, "invalidTransform:notOrthogonal");
        raw = base();
        raw.put("transform", transform("SIDEWAYS", "UP", 0));
        assertRejected(raw, "invalidTransform:unknownForward");
        raw = base();
        raw.put("transform", Map.of("forward", "NORTH", "up", "UP"));
        assertRejected(raw, "invalidTransform:missingField");
        raw = base();
        raw.put("transform", transform("NORTH", "UP", "0"));
        assertRejected(raw, "invalidTransform:mirrorMaskType");
        raw = base();
        raw.put("transform", transform("NORTH", "UP", 8));
        assertRejected(raw, "invalidTransform:mirrorMaskOutOfRange");
        raw = base();
        raw.put("charge", -1);
        assertRejected(raw, "invalidCharge");
        raw = base();
        raw.put("charge", 1.5);
        assertRejected(raw, "invalidCharge");
        raw = base();
        raw.put("charge", "100");
        assertRejected(raw, "invalidCharge");
        raw = base();
        raw.put("cable", 5);
        assertRejected(raw, "invalidCable");
        raw = base();
        raw.put("installedUpgrades", "speed");
        assertRejected(raw, "invalidInstalledUpgrades");
        raw = base();
        raw.put("installedUpgrades", List.of(5));
        assertRejected(raw, "invalidInstalledUpgrades");
        raw = base();
        raw.put("installedUpgrades", List.of(""));
        assertRejected(raw, "invalidInstalledUpgrades");
        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i <= MmNbtReader.MAX_UPGRADES; i++) {
            tooMany.add("u" + i);
        }
        raw = base();
        raw.put("installedUpgrades", tooMany);
        assertRejected(raw, "tooManyInstalledUpgrades");

        raw = base();
        raw.put("unknownNull", null);
        assertRejected(raw, "nbtNullValue");
        raw = base();
        raw.put("unknownObject", new Object());
        assertRejected(raw, "nbtUnsupportedValueType");
        raw = base();
        raw.put("huge", "a".repeat(MmNbtReader.MAX_STRING_LENGTH + 1));
        assertRejected(raw, "nbtStringTooLong");
        raw = base();
        List<Integer> hugeList = new ArrayList<>();
        for (int i = 0; i <= MmNbtReader.MAX_COLLECTION_SIZE; i++) {
            hugeList.add(i);
        }
        raw.put("hugeList", hugeList);
        assertRejected(raw, "nbtCollectionTooLarge");
        raw = base();
        raw.put("nan", Double.NaN);
        assertRejected(raw, "nbtNonFiniteNumber");

        raw = base();
        Object deep = "leaf";
        for (int i = 0; i < 36; i++) {
            Map<String, Object> wrapper = new LinkedHashMap<>();
            wrapper.put("n" + i, deep);
            deep = wrapper;
        }
        raw.put("deep", deep);
        assertRejected(raw, "nbtDepthExceeded");

        raw = base();
        List<Object> manyNodes = new ArrayList<>();
        for (int i = 0; i < 3000; i++) {
            manyNodes.add(List.of(i, i + 1));
        }
        raw.put("many", manyNodes);
        assertRejected(raw, "nbtNodeLimitExceeded");

        Map<Object, Object> badKeys = new HashMap<>();
        badKeys.put(1, "x");
        @SuppressWarnings("unchecked")
        Map<String, Object> typed = (Map<String, Object>) (Map<?, ?>) badKeys;
        assertRejected(typed, "nbtInvalidKey");

        Map<String, Object> untouched = base();
        Map<String, Object> before = deepCopy(untouched);
        untouched.put("coordA", Map.of("x", 1, "y", 2));
        MmNbtReader.read(untouched);
        assertTrue(untouched.containsKey("coordA"));
        assertFalse(before.containsKey("changed"));
    }

    @Test
    void selectionCoordinatesAreOptionalSameDimensionAndBoundCheckedWithoutClamping() {
        MmNbtSnapshot full = MmNbtReader.read(base()).snapshot();
        MmSelection selection = MmSelection.from(full);
        assertEquals(Optional.of("MOVING"), selection.placeMode());
        MmCoordinates.Result coordinates = MmCoordinates.resolve(selection, 7);
        assertTrue(coordinates.valid());
        assertEquals(7, coordinates.dimension());
        assertEquals(Optional.of(new GridPos(1, 64, 0)), coordinates.coordA());
        assertEquals(Optional.of(new GridPos(2, 64, 0)), coordinates.coordB());
        assertEquals(Optional.of(new GridPos(3, 64, 0)), coordinates.coordC());
        assertEquals(Optional.of(new GridPos(2, 0, -1)), coordinates.arraySpan());
        assertTrue(coordinates.notes().isEmpty());

        MmSelection boundary = new MmSelection(Optional.of("MOVING"),
                Optional.of(new GridPos(100, 0, -100)), Optional.of(new GridPos(101, 0, 0)),
                Optional.empty(), Optional.of(new GridPos(99_999, -99_999, 5)));
        MmCoordinates.Result at100 = MmCoordinates.resolve(boundary, -1, 100);
        assertFalse(at100.valid());
        assertEquals(-1, at100.dimension());
        assertEquals(List.of("coordinateOutOfRange:coordB"), at100.notes());
        assertEquals(Optional.of(new GridPos(99_999, -99_999, 5)), at100.arraySpan());
        MmCoordinates.Result at101 = MmCoordinates.resolve(boundary, -1, 101);
        assertTrue(at101.valid());
        assertTrue(at101.notes().isEmpty());

        MmSelection worldEdge = new MmSelection(Optional.empty(),
                Optional.of(new GridPos(30_000_000, -30_000_000, 30_000_000)),
                Optional.of(new GridPos(30_000_001, 0, 0)),
                Optional.of(new GridPos(0, 0, -30_000_001)), Optional.empty());
        MmCoordinates.Result edges = MmCoordinates.resolve(worldEdge, 0);
        assertEquals(30_000_000, MmCoordinates.WORLD_COORDINATE_LIMIT);
        assertFalse(edges.valid());
        assertEquals(List.of("coordinateOutOfRange:coordB", "coordinateOutOfRange:coordC"), edges.notes());

        MmSelection empty = new MmSelection(Optional.empty(), Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.empty());
        MmCoordinates.Result emptyResult = MmCoordinates.resolve(empty, 0);
        assertTrue(emptyResult.valid());
        assertTrue(emptyResult.coordA().isEmpty());
        assertTrue(emptyResult.coordB().isEmpty());
        assertTrue(emptyResult.coordC().isEmpty());
        assertTrue(emptyResult.arraySpan().isEmpty());
        assertEquals(MmSelection.from(MmNbtSnapshot.empty()),
                new MmSelection(Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                        Optional.empty()));

        assertThrows(IllegalArgumentException.class, () -> MmCoordinates.resolve(selection, 0, -1));
        assertThrows(NullPointerException.class, () -> MmCoordinates.resolve(null, 0));
        assertThrows(NullPointerException.class, () -> MmSelection.from(null));
        assertThrows(NullPointerException.class, () -> new MmSelection(null, Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.empty()));
        assertThrows(NullPointerException.class, () -> new MmNbtSnapshot(null, Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), OptionalLong.empty(),
                Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> new MmNbtSnapshot(Optional.of(""), Optional.empty(),
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                OptionalLong.empty(), Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> new MmNbtSnapshot(Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.of(new Transform(Face.UP, Face.DOWN, 0)),
                Optional.empty(), OptionalLong.empty(), Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> new MmNbtSnapshot(Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                OptionalLong.of(-1L), Optional.empty()));
        assertThrows(NullPointerException.class, () -> new MmNbtReader.Result(null, MmNbtSnapshot.empty(), "",
                List.of()));
        assertThrows(IllegalArgumentException.class, () -> new MmNbtReader.Result(MmNbtReader.Status.OK,
                MmNbtSnapshot.empty(), "RTS-BLD-028", List.of()));
    }
}
