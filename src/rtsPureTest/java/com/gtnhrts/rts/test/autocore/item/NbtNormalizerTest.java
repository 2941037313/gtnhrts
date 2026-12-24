package com.gtnhrts.rts.test.autocore.item;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.autocore.item.CanonicalNbt;
import com.gtnhrts.rts.autocore.item.CanonicalNbtText;
import com.gtnhrts.rts.autocore.item.ItemIdentityException;
import com.gtnhrts.rts.autocore.item.NbtKind;
import com.gtnhrts.rts.autocore.item.NbtNode;
import com.gtnhrts.rts.autocore.item.NbtNormalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class NbtNormalizerTest {

    private final NbtNormalizer normalizer = new NbtNormalizer();
    private final CanonicalNbtText text = new CanonicalNbtText();

    private static NbtNode integer(NbtKind kind, long value) {
        return NbtNode.integer(kind, value);
    }

    private static NbtNode compound(Object... pairs) {
        Map<String, NbtNode> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], (NbtNode) pairs[i + 1]);
        }
        return new NbtNode(NbtKind.COMPOUND, map);
    }

    @Test
    void keyOrderIntegerWidthFloatWidthAndArrayWidthNormalizeToSameExactValue() {
        NbtNode first = compound("z", integer(NbtKind.BYTE, 3), "a", integer(NbtKind.INT, 7),
                "f", new NbtNode(NbtKind.FLOAT, -0.0f), "arr", new NbtNode(NbtKind.BYTE_ARRAY, new byte[] {1, -2}));
        NbtNode second = compound("arr", new NbtNode(NbtKind.LONG_ARRAY, new long[] {1, -2}),
                "f", new NbtNode(NbtKind.DOUBLE, 0.0d), "a", integer(NbtKind.LONG, 7),
                "z", integer(NbtKind.SHORT, 3));
        CanonicalNbt a = normalizer.normalize(first);
        CanonicalNbt b = normalizer.normalize(second);
        assertEquals(a, b);
        assertEquals(text.write(a), text.write(b));
        assertEquals("C4:{1:aL7;3:arrA2:L1;L-2;;1:fD0.0;1:zL3;}", text.write(a));
        assertEquals(a, normalizer.normalize(first));
        assertEquals(a, text.read(text.write(a)));
        assertEquals(first, first);
    }

    @Test
    void listOrderAndDuplicatesArePreservedAndListsNeverSort() {
        NbtNode list12 = new NbtNode(NbtKind.LIST, List.of(integer(NbtKind.INT, 1), integer(NbtKind.INT, 2)));
        NbtNode list21 = new NbtNode(NbtKind.LIST, List.of(integer(NbtKind.INT, 2), integer(NbtKind.INT, 1)));
        NbtNode listDup = new NbtNode(NbtKind.LIST, List.of(integer(NbtKind.LONG, 1), integer(NbtKind.LONG, 1)));
        CanonicalNbt a = normalizer.normalize(list12);
        CanonicalNbt b = normalizer.normalize(list21);
        assertNotEquals(a, b);
        assertEquals("X2:[L1;L2;]", text.write(a));
        assertEquals("X2:[L2;L1;]", text.write(b));
        assertEquals(text.write(a), text.write(normalizer.normalize(list12)));
        assertEquals("X2:[L1;L1;]", text.write(normalizer.normalize(listDup)));
    }

    @Test
    void mixedAndNestedListsCanonicalizeEveryElementWithoutReordering() {
        List<NbtNode> mixed = List.of(integer(NbtKind.BYTE, 1), new NbtNode(NbtKind.STRING, "x"),
                new NbtNode(NbtKind.LIST, List.of(new NbtNode(NbtKind.FLOAT, 2.5f),
                        compound("k", integer(NbtKind.INT, -4)))));
        CanonicalNbt canonical = normalizer.normalize(new NbtNode(NbtKind.LIST, mixed));
        assertEquals("X3:[L1;S1:xX2:[D2.5;C1:{1:kL-4;}]]", text.write(canonical));
        assertEquals(canonical, text.read(text.write(canonical)));
    }

    @Test
    void normalizerIsIdempotentDeterministicAndDefensivelyCopiesArrays() {
        byte[] bytes = new byte[] {1, 2};
        NbtNode raw = new NbtNode(NbtKind.COMPOUND, new LinkedHashMap<>(Map.of("b", new NbtNode(NbtKind.BYTE_ARRAY, bytes))));
        bytes[0] = 99;
        CanonicalNbt first = normalizer.normalize(raw);
        CanonicalNbt second = normalizer.normalize(raw);
        assertEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());
        CanonicalNbt array = first.compoundValue().get("b");
        assertArrayEquals(new long[] {1, 2}, array.longArrayValue());
        long[] leaked = array.longArrayValue();
        leaked[0] = 77;
        assertArrayEquals(new long[] {1, 2}, array.longArrayValue());
        assertSame(CanonicalNbt.EMPTY, normalizer.normalize(compound()));
        assertEquals(CanonicalNbt.EMPTY, normalizer.normalize(null));
    }

    @Test
    void depthLimitThrows015AndDoesNotReturnPartialTree() {
        NbtNode raw = integer(NbtKind.INT, 1);
        for (int i = 0; i < NbtNormalizer.MAX_DEPTH; i++) {
            raw = new NbtNode(NbtKind.LIST, List.of(raw));
        }
        final NbtNode tooDeep = raw;
        ItemIdentityException failure = assertThrows(ItemIdentityException.class, () -> normalizer.normalize(tooDeep));
        assertEquals("RTS-RES-015", failure.code());
        assertEquals("too-deep", failure.reason());
        assertEquals(32L, failure.limit());
    }

    @Test
    void nodeLimitAndCharLimitThrow015WithoutTruncation() {
        List<NbtNode> items = new ArrayList<>();
        NbtNode one = integer(NbtKind.BYTE, 1);
        for (int i = 0; i < NbtNormalizer.MAX_NODES; i++) {
            items.add(one);
        }
        final NbtNode tooMany = new NbtNode(NbtKind.LIST, items);
        ItemIdentityException many = assertThrows(ItemIdentityException.class, () -> normalizer.normalize(tooMany));
        assertEquals("RTS-RES-015", many.code());
        assertEquals("too-many-nodes", many.reason());
        final NbtNode tooLong = new NbtNode(NbtKind.COMPOUND, Map.of("k", new NbtNode(NbtKind.STRING,
                "x".repeat(NbtNormalizer.MAX_CHARS))));
        ItemIdentityException longFailure = assertThrows(ItemIdentityException.class, () -> normalizer.normalize(tooLong));
        assertEquals("too-long", longFailure.reason());
        assertEquals(131072L, longFailure.limit());
        assertTrue(longFailure.getMessage().contains("RTS-RES-015"));
    }

    @Test
    void specialFloatsAreStableAndRawWrongTypesRejected() {
        assertEquals("DNaN;", text.write(normalizer.normalize(new NbtNode(NbtKind.DOUBLE, Double.NaN))));
        assertEquals("DInfinity;", text.write(normalizer.normalize(new NbtNode(NbtKind.FLOAT, Float.POSITIVE_INFINITY))));
        assertEquals("D-Infinity;", text.write(normalizer.normalize(new NbtNode(NbtKind.DOUBLE, Double.NEGATIVE_INFINITY))));
        assertEquals("D0.0;", text.write(normalizer.normalize(new NbtNode(NbtKind.FLOAT, -0.0f))));
        assertNotEquals(text.write(normalizer.normalize(new NbtNode(NbtKind.FLOAT, Float.NaN))),
                text.write(normalizer.normalize(new NbtNode(NbtKind.FLOAT, 1.0f))));
        assertThrows(IllegalArgumentException.class, () -> new NbtNode(NbtKind.INT, "not-an-int"));
        assertThrows(IllegalArgumentException.class, () -> new NbtNode(NbtKind.STRING, 1));
        assertThrows(IllegalArgumentException.class, () -> new NbtNode(NbtKind.LIST, List.of(1)));
    }
}
