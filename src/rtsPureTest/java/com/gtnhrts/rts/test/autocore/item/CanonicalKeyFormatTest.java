package com.gtnhrts.rts.test.autocore.item;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.resource.Unit;
import com.gtnhrts.rts.autocore.item.CanonicalNbt;
import com.gtnhrts.rts.autocore.item.CanonicalNbtText;
import com.gtnhrts.rts.autocore.item.FluidKeyFactory;
import com.gtnhrts.rts.autocore.item.ItemIdentityException;
import com.gtnhrts.rts.autocore.item.ItemKeyFactory;
import com.gtnhrts.rts.autocore.item.NbtKind;
import com.gtnhrts.rts.autocore.item.NbtNode;
import com.gtnhrts.rts.autocore.item.NbtNormalizer;
import com.gtnhrts.rts.autocore.item.ResourceKeyCanonical;
import com.gtnhrts.rts.autocore.item.ResourceKeyValidator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class CanonicalKeyFormatTest {

    private final CanonicalNbtText text = new CanonicalNbtText();

    @Test
    void p004CanonicalMethodsMatchIndependentReferenceForItemsAndFluids() {
        ItemKey item = ItemKey.of("gregtech:gt.metaitem.01", 17000, "C1:{1:aL1;}");
        FluidKey fluid = FluidKey.of("steam", "D1.0;");
        assertEquals("i:23:gregtech:gt.metaitem.01:17000:11:C1:{1:aL1;}", ResourceKeyCanonical.canonical(item));
        assertEquals(item.canonical(), ResourceKeyCanonical.canonical(item));
        assertEquals(fluid.canonical(), ResourceKeyCanonical.canonical(fluid));
        assertEquals(ResourceKeyCanonical.canonical(item), ResourceKeyCanonical.canonical((ResourceKey) item));
        assertEquals(ResourceKeyCanonical.canonical(fluid), ResourceKeyCanonical.canonical((ResourceKey) fluid));
        assertNotEquals(item.canonical(), FluidKey.of("steam", "D1.0;").canonical());
    }

    @Test
    void frozenTextScalarsNumericArraysListsAndCompounds() {
        assertEquals("L9223372036854775807;", text.write(CanonicalNbt.ofLong(Long.MAX_VALUE)));
        assertEquals("D1.25;", text.write(CanonicalNbt.ofDouble(1.25d)));
        assertEquals("DNaN;", text.write(CanonicalNbt.ofDouble(Double.NaN)));
        assertEquals("DInfinity;", text.write(CanonicalNbt.ofDouble(Double.POSITIVE_INFINITY)));
        assertEquals("D-Infinity;", text.write(CanonicalNbt.ofDouble(Double.NEGATIVE_INFINITY)));
        assertEquals("D0.0;", text.write(CanonicalNbt.ofDouble(-0.0d)));
        assertEquals("S4:a§b\u0000", text.write(CanonicalNbt.ofString("a§b\u0000")));
        assertEquals("S2:\ud83d\ude00", text.write(CanonicalNbt.ofString("\ud83d\ude00")));
        assertEquals("A2:L1;L-2;;", text.write(CanonicalNbt.ofLongArray(new long[] {1, -2})));
        assertEquals("A0:;", text.write(CanonicalNbt.ofLongArray(new long[0])));
        assertEquals("X2:[D2.5;C1:{1:kL-4;}]", text.write(CanonicalNbt.ofList(List.of(
                CanonicalNbt.ofDouble(2.5), CanonicalNbt.ofCompound(Map.of("k", CanonicalNbt.ofLong(-4)))))));
        assertEquals("C2:{1:aL1;1:bS1:x}", text.write(CanonicalNbt.ofCompound(Map.of(
                "b", CanonicalNbt.ofString("x"), "a", CanonicalNbt.ofLong(1)))));
        assertEquals("", text.write(CanonicalNbt.EMPTY));
        assertEquals(CanonicalNbt.EMPTY, text.read(""));
    }

    @Test
    void roundTripIsStableForNestedAndExtremeValues() {
        CanonicalNbt value = new NbtNormalizer().normalize(new NbtNode(NbtKind.COMPOUND, Map.of(
                "list", new NbtNode(NbtKind.LIST, List.of(new NbtNode(NbtKind.LONG, 0L),
                        new NbtNode(NbtKind.LIST, List.of()))), "empty", new NbtNode(NbtKind.STRING, "S2:x"))));
        String written = text.write(value);
        assertEquals(value, text.read(written));
        assertEquals(written, text.write(text.read(written)));
        assertEquals(value.hashCode(), text.read(written).hashCode());
    }

    @Test
    void readRejectsEveryNonCanonicalOrMalformedTextAs015() {
        for (String invalid : List.of("C0:{}", "D1.00;", "D+Infinity;", "D-0.0;", "L+1;", "L01;", "S01:x",
                "S2:x", "S-1:", "A1:L01;;", "A1:L1;", "A0:;extra", "X1:[L1;", "C1:{2:a", "C2:{1:aL1;1:aL2;}",
                "C2:{1:bL1;1:aL2;}", "Z", "{}")) {
            ItemIdentityException failure = assertThrows(ItemIdentityException.class, () -> text.read(invalid), invalid);
            assertEquals("RTS-RES-015", failure.code());
            assertEquals("non-canonical-nbt", failure.reason());
        }
        assertThrows(ItemIdentityException.class, () -> text.read("D1.0;trailing"));
    }

    @Test
    void factoriesValidateIdsMetaFluidsAndNormalizeRawOrCanonicalNbt() {
        NbtNode raw = new NbtNode(NbtKind.COMPOUND, Map.of());
        assertEquals("", ItemKeyFactory.item("minecraft:stone", 0, raw).normalizedNbt());
        assertEquals("", ItemKeyFactory.item("minecraft:stone", 0, (NbtNode) null).normalizedNbt());
        assertEquals("", ItemKeyFactory.item("minecraft:stone", 0, CanonicalNbt.EMPTY).normalizedNbt());
        assertEquals("L1;", ItemKeyFactory.item("minecraft:stone", 0, new NbtNode(NbtKind.BYTE, (byte) 1)).normalizedNbt());
        assertEquals("L1;", FluidKeyFactory.fluid("water", CanonicalNbt.ofLong(1L)).normalizedNbt());
        assertEquals("L1;", ItemKeyFactory.item("mod_id:a/b.c-d_e", 32767, CanonicalNbt.ofLong(1L)).normalizedNbt());
        for (String id : List.of("", "Stone", "minecraft", "minecraft:Stone", ":stone", "minecraft:", "a:b c")) {
            ItemIdentityException bad = assertThrows(ItemIdentityException.class,
                    () -> ItemKeyFactory.item(id, 0, (NbtNode) null), id);
            assertEquals("RTS-RES-003", bad.code());
            assertEquals("unknown-item-id", bad.reason());
        }
        assertEquals("bad-meta", assertThrows(ItemIdentityException.class,
                () -> ItemKeyFactory.item("minecraft:stone", -1, (NbtNode) null)).reason());
        assertEquals("bad-meta", assertThrows(ItemIdentityException.class,
                () -> ItemKeyFactory.item("minecraft:stone", 32768, (NbtNode) null)).reason());
        for (String name : List.of("", "Water", "a:b:c", "a:b c", ":x")) {
            ItemIdentityException bad = assertThrows(ItemIdentityException.class,
                    () -> FluidKeyFactory.fluid(name, (NbtNode) null), name);
            assertEquals("RTS-RES-003", bad.code());
            assertEquals("unknown-fluid", bad.reason());
        }
    }

    @Test
    void validatorChecksCanonicalNbtIdMetaFluidAndUnitProblemCodes() {
        ItemKey valid = ItemKey.of("minecraft:stone", 0, "L1;");
        FluidKey fluid = FluidKey.of("water", "");
        assertEquals(java.util.Optional.empty(), ResourceKeyValidator.problem(valid));
        assertEquals(java.util.Optional.empty(), ResourceKeyValidator.problem(fluid));
        ResourceKeyValidator.requireValid(valid);
        assertEquals("unknown-item-id", ResourceKeyValidator.problem(ItemKey.of("Bad Id", 0, "")).orElseThrow());
        assertEquals("non-canonical-nbt", ResourceKeyValidator.problem(ItemKey.of("minecraft:stone", 0, "L01;")).orElseThrow());
        assertEquals("unknown-fluid", ResourceKeyValidator.problem(FluidKey.of("Bad Fluid", "")).orElseThrow());
        ResourceKey badUnit = new ResourceKey() {
            @Override public com.gtnhrts.rts.api.resource.ResourceKind kind() { return com.gtnhrts.rts.api.resource.ResourceKind.ITEM; }
            @Override public Unit unit() { return Unit.MB; }
            @Override public String canonical() { return "custom"; }
        };
        assertEquals("unit-mismatch", ResourceKeyValidator.problem(badUnit).orElseThrow());
        assertTrue(ResourceKeyValidator.problem(null).isPresent());
        ItemIdentityException invalid = assertThrows(ItemIdentityException.class,
                () -> ResourceKeyValidator.requireValid(ItemKey.of("minecraft:stone", 0, "S1:x;")));
        assertEquals("RTS-RES-015", invalid.code());
        assertFalse(ResourceKeyValidator.problem(valid).isPresent());
    }
}
