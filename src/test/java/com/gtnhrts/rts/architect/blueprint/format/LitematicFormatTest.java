package com.gtnhrts.rts.architect.blueprint.format;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class LitematicFormatTest {
    private static final LitematicFormat FORMAT = new LitematicFormat();
    private static final FormatOptions OPTIONS = FormatOptions.standard();

    private static NbtTag swatch(String name, Map<String, String> props) {
        LinkedHashMap<String, NbtTag> c = new LinkedHashMap<>();
        c.put("Name", NbtTag.ofString(name));
        if (!props.isEmpty()) {
            LinkedHashMap<String, NbtTag> p = new LinkedHashMap<>();
            for (Map.Entry<String, String> e : props.entrySet()) p.put(e.getKey(), NbtTag.ofString(e.getValue()));
            c.put("Properties", NbtTag.ofCompound(p));
        }
        return NbtTag.ofCompound(c);
    }
    private static NbtTag region(int x, int y, int z, int w, int h, int l, List<NbtTag> palette,
            long[] states, NbtTag blockEntities) {
        LinkedHashMap<String, NbtTag> c = new LinkedHashMap<>();
        c.put("Position", FormatFixtures.cmp("x", NbtTag.ofInt(x), "y", NbtTag.ofInt(y), "z", NbtTag.ofInt(z)));
        c.put("Size", FormatFixtures.cmp("x", NbtTag.ofInt(w), "y", NbtTag.ofInt(h), "z", NbtTag.ofInt(l)));
        c.put("BlockStatePalette", NbtTag.ofList(NbtTag.Type.COMPOUND, palette));
        c.put("BlockStates", NbtTag.ofLongArray(states));
        if (blockEntities != null) c.put("BlockEntities", NbtTag.ofList(NbtTag.Type.COMPOUND, List.of(blockEntities)));
        return NbtTag.ofCompound(c);
    }
    private static byte[] gzip(int version, Map<String, NbtTag> regions) {
        LinkedHashMap<String, NbtTag> tags = new LinkedHashMap<>();
        tags.put("Version", NbtTag.ofInt(version));
        tags.put("Regions", NbtTag.ofCompound(regions));
        return FormatFixtures.gzip("Litematic", NbtTag.ofCompound(tags));
    }
    private static long[] pack(int[] values, int bits) {
        long[] out = new long[(values.length * bits + 63) / 64];
        long mask = (1L << bits) - 1L;
        for (int i = 0; i < values.length; i++) {
            long bit = (long) i * bits;
            int start = (int) (bit >>> 6), offset = (int) (bit & 63);
            long v = values[i] & mask;
            out[start] |= v << offset;
            if (offset + bits > 64) out[start + 1] |= v >>> (64 - offset);
        }
        return out;
    }

    @Test
    void multiRegionPalettePackingMergesBoundsAndExtractsWhitelistedBlockEntities() {
        List<NbtTag> paletteA = List.of(swatch("minecraft:stone", Map.of()), swatch("minecraft:glass", Map.of()),
                swatch("mod:missing_block", Map.of("facing", "east")));
        NbtTag beNbt = NbtTag.ofCompound(new LinkedHashMap<>(Map.of(
                "tier", NbtTag.ofString("3"),
                "color", NbtTag.ofInt(5),
                "channel", NbtTag.ofString("red"),
                "Inventory", NbtTag.ofString("secret"))));
        NbtTag be = FormatFixtures.cmp("pos", FormatFixtures.cmp("x", NbtTag.ofInt(1), "y", NbtTag.ofInt(0), "z", NbtTag.ofInt(0)),
                "nbt", beNbt);
        NbtTag regionA = region(0, 0, 0, 2, 1, 1, paletteA, pack(new int[]{0, 1}, 2), be);
        NbtTag regionB = region(2, 0, 0, 1, 1, 1, List.of(swatch("minecraft:oak_log", Map.of("axis", "x"))),
                new long[0], null);
        LinkedHashMap<String, NbtTag> regions = new LinkedHashMap<>();
        regions.put("b", regionB);
        regions.put("a", regionA);
        FormatResult result = FORMAT.read(gzip(6, regions), OPTIONS);
        assertTrue(result.success(), () -> "diagnostics " + result.diagnostics());
        Blueprint bp = result.blueprint().orElseThrow();
        assertEquals(com.gtnhrts.rts.api.blueprint.BlueprintFormat.LITEMATIC, bp.meta().format());
        assertEquals(6, bp.meta().formatVersion());
        assertEquals(new GridPos(3, 1, 1), bp.size());
        assertEquals(3, bp.cells().size());
        assertEquals("minecraft:stone", bp.cells().get(new GridPos(0, 0, 0)).blockId());
        assertEquals("minecraft:glass", bp.cells().get(new GridPos(1, 0, 0)).blockId());
        assertEquals("minecraft:oak_log", bp.cells().get(new GridPos(2, 0, 0)).blockId());
        assertEquals("x", bp.cells().get(new GridPos(2, 0, 0)).props().get("axis"));
        BlueprintCell glass = bp.cells().get(new GridPos(1, 0, 0));
        assertEquals("3", glass.config().get("tier"));
        assertEquals("{\"int\":5}", glass.beFields().get("color"));
        assertEquals("{\"string\":\"red\"}", glass.beFields().get("channel"));
        assertFalse(glass.beFields().containsKey("Inventory"));
        assertFalse(glass.config().containsKey("Inventory"));
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.messageKey().endsWith(".be_field_dropped")));
        BlueprintCell unknown = bp.cells().get(new GridPos(0, 0, 0));
        assertNotEquals(NbtMapper.UNKNOWN_BLOCK_ID, unknown.blockId());
        // Unknown is in palette index 2, not used in this region; no unknown diagnostic here.
        assertFalse(result.diagnostics().stream().anyMatch(d -> d.messageKey().endsWith(".unknown_block")));
    }

    @Test
    void packedStatesThatSpanLongBoundariesDecodeThreeValuePaletteAcrossFortyCells() {
        List<NbtTag> palette = List.of(swatch("minecraft:stone", Map.of()), swatch("minecraft:glass", Map.of()),
                swatch("minecraft:oak_log", Map.of("axis", "z")));
        int[] values = new int[40];
        for (int i = 0; i < values.length; i++) values[i] = i % 3;
        long[] packed = pack(values, 2);
        assertEquals(2, packed.length);
        NbtTag region = region(0, 0, 0, 40, 1, 1, palette, packed, null);
        Map<String, NbtTag> regions = new LinkedHashMap<>();
        regions.put("strip", region);
        FormatResult result = FORMAT.read(gzip(5, regions), OPTIONS);
        assertTrue(result.success(), () -> "diagnostics " + result.diagnostics());
        Blueprint bp = result.blueprint().orElseThrow();
        assertEquals(new GridPos(40, 1, 1), bp.size());
        assertEquals(40, bp.cells().size());
        for (int x = 0; x < 40; x++) {
            BlueprintCell cell = bp.cells().get(new GridPos(x, 0, 0));
            String expected = switch (x % 3) {
                case 0 -> "minecraft:stone";
                case 1 -> "minecraft:glass";
                default -> "minecraft:oak_log";
            };
            assertEquals(expected, cell.blockId(), "x=" + x);
        }
        assertTrue(result.diagnostics().isEmpty(), () -> "diagnostics " + result.diagnostics());
    }

    @Test
    void overlappingRegionsWarnAndLaterSortedRegionNameWins() {
        Map<String, NbtTag> regions = new LinkedHashMap<>();
        regions.put("z_later", region(0, 0, 0, 1, 1, 1, List.of(swatch("minecraft:glass", Map.of())), new long[0], null));
        regions.put("a_first", region(0, 0, 0, 1, 1, 1, List.of(swatch("minecraft:stone", Map.of())), new long[0], null));
        FormatResult result = FORMAT.read(gzip(6, regions), OPTIONS);
        assertTrue(result.success(), () -> "diagnostics " + result.diagnostics());
        Blueprint bp = result.blueprint().orElseThrow();
        assertEquals(1, bp.cells().size());
        assertEquals("minecraft:glass", bp.cells().get(new GridPos(0, 0, 0)).blockId());
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.messageKey().endsWith(".region_overlap")));
        assertTrue(bp.issues().stream().anyMatch(i -> i.code().equals("WARN_REGION_OVERLAP")));
    }

    @Test
    void versionCorruptionAndQuotaFailuresAreExplicit() {
        Map<String, NbtTag> one = new LinkedHashMap<>();
        one.put("a", region(0, 0, 0, 1, 1, 1, List.of(swatch("minecraft:stone", Map.of())), new long[0], null));
        FormatResult tooNew = FORMAT.read(gzip(7, one), OPTIONS);
        assertFalse(tooNew.success());
        assertEquals("RTS-BLD-010", tooNew.diagnostics().get(0).code());
        FormatResult unsupported = FORMAT.read(gzip(3, one), OPTIONS);
        assertFalse(unsupported.success());
        assertEquals("RTS-BLD-008", unsupported.diagnostics().get(0).code());
        Map<String, NbtTag> truncated = new LinkedHashMap<>();
        truncated.put("a", region(0, 0, 0, 2, 1, 1, List.of(swatch("minecraft:stone", Map.of()),
                swatch("minecraft:glass", Map.of())), new long[0], null));
        FormatResult shortStates = FORMAT.read(gzip(6, truncated), OPTIONS);
        assertFalse(shortStates.success());
        assertEquals("RTS-BLD-009", shortStates.diagnostics().get(0).code());
        Map<String, NbtTag> outOfRange = new LinkedHashMap<>();
        outOfRange.put("a", region(0, 0, 0, 1, 1, 1, List.of(swatch("minecraft:stone", Map.of()),
                swatch("minecraft:glass", Map.of()), swatch("minecraft:air", Map.of())), pack(new int[]{3}, 2), null));
        FormatResult badIndex = FORMAT.read(gzip(6, outOfRange), OPTIONS);
        assertFalse(badIndex.success());
        assertEquals("RTS-BLD-009", badIndex.diagnostics().get(0).code());
        Map<String, NbtTag> two = new LinkedHashMap<>(one);
        two.put("b", region(1, 0, 0, 1, 1, 1, List.of(swatch("minecraft:glass", Map.of())), new long[0], null));
        FormatResult regionLimit = FORMAT.read(gzip(6, two), OPTIONS.withRegions(1));
        assertFalse(regionLimit.success());
        assertEquals("RTS-BLD-007", regionLimit.diagnostics().get(0).code());
        FormatResult cellLimit = FORMAT.read(gzip(6, one),
                OPTIONS.withLimits(new BlueprintLimits(1_000_000, 0, 64, 32)));
        assertFalse(cellLimit.success());
        assertEquals("RTS-BLD-007", cellLimit.diagnostics().get(0).code());
        FormatResult garbage = FORMAT.read(new byte[]{9, 8, 7}, OPTIONS);
        assertFalse(garbage.success());
        assertFalse(FORMAT.write(FormatFixtures.baseBlueprint(), OPTIONS).success());
    }
}
