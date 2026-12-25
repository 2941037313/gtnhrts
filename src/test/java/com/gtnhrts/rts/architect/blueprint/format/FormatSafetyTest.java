package com.gtnhrts.rts.architect.blueprint.format;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.Test;

final class FormatSafetyTest {
    private static final FormatOptions OPTIONS = FormatOptions.standard();

    private static byte[] zip(Map<String, byte[]> entries) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(e.getKey()));
                zip.write(e.getValue());
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }
    private static FormatDiagnostic problem(Runnable action) {
        ZipSafety.ZipProblem p = assertThrows(ZipSafety.ZipProblem.class, action::run);
        return p.diagnostic();
    }
    private static byte[] spongeFixture() throws Exception {
        LinkedHashMap<String, NbtTag> palette = new LinkedHashMap<>();
        palette.put("minecraft:stone", NbtTag.ofInt(0));
        LinkedHashMap<String, NbtTag> root = new LinkedHashMap<>();
        root.put("Version", NbtTag.ofInt(2));
        root.put("Width", NbtTag.ofShort(1)); root.put("Height", NbtTag.ofShort(1)); root.put("Length", NbtTag.ofShort(1));
        root.put("Palette", NbtTag.ofCompound(palette));
        root.put("BlockData", NbtTag.ofByteArray(new byte[]{0}));
        return ZipSafety.gzip(NbtCodec.encode("Schematic", root));
    }

    @Test
    void gzipSafetyEnforcesLimitsRatioCorruptionAndFilenameSanitization() {
        byte[] zeros = new byte[100_000];
        byte[] compressed = ZipSafety.gzip(zeros);
        assertArrayEquals(zeros, ZipSafety.gunzip(compressed, OPTIONS.withArchiveLimit(64, 1000.0)));
        FormatDiagnostic ratio = problem(() -> ZipSafety.gunzip(compressed, OPTIONS.withArchiveLimit(64, 1.5)));
        assertEquals("RTS-BLD-009", ratio.code());
        assertTrue(ratio.messageKey().endsWith(".zip_unsafe"));
        FormatDiagnostic limit = problem(() -> ZipSafety.gunzip(compressed, OPTIONS.withUncompressedLimit(1000)));
        assertEquals("RTS-BLD-007", limit.code());
        assertTrue(limit.messageKey().endsWith(".limit_exceeded"));
        byte[] truncated = Arrays.copyOf(compressed, compressed.length - 3);
        FormatDiagnostic corrupt = problem(() -> ZipSafety.gunzip(truncated, OPTIONS));
        assertEquals("RTS-BLD-009", corrupt.code());
        assertEquals("blueprint", ZipSafety.sanitizeFileName(null));
        String dangerous = "../evil\u0000\\name*?.schem";
        String safe = ZipSafety.sanitizeFileName(dangerous);
        assertFalse(safe.contains(".."));
        assertFalse(safe.contains("/"));
        assertFalse(safe.contains("\\"));
        assertFalse(safe.contains("\u0000"));
        assertFalse(safe.contains("*"));
        assertTrue(safe.endsWith(".schem"));
        assertFalse(ZipSafety.sanitizeFileName("...").contains(".."));
        assertEquals("blueprint", ZipSafety.sanitizeFileName("..."));
    }

    @Test
    void zipSafetyRejectsSlipMultipleNestedBombAndMissingPayloadAndAcceptsOneSafeEntry() throws Exception {
        byte[] payload = spongeFixture();
        byte[] good = zip(Map.of("folder/template.schem", payload));
        assertTrue(ZipSafety.isZip(good));
        assertArrayEquals(payload, ZipSafety.extractSinglePayload(good, OPTIONS));
        byte[] slipArchive = zip(Map.of("../evil.schem", payload));
        byte[] multipleArchive = zip(Map.of("a.schem", payload, "b.schem", payload));
        byte[] nestedArchive = zip(Map.of("inner.schem", zip(Map.of("x.nbt", new byte[]{1}))));
        byte[] noPayloadArchive = zip(Map.of("readme.txt", "hello".getBytes(StandardCharsets.UTF_8)));
        byte[] bombArchive = zip(Map.of("bomb.schem", new byte[100_000]));
        byte[] entryLimitArchive = zip(Map.of("a.nbt", new byte[]{1}, "b.nbt", new byte[]{2}));
        assertTrue(problem(() -> ZipSafety.extractSinglePayload(slipArchive, OPTIONS))
                .messageKey().endsWith(".zip_unsafe"));
        assertTrue(problem(() -> ZipSafety.extractSinglePayload(multipleArchive, OPTIONS))
                .messageKey().endsWith(".zip_unsafe"));
        assertTrue(problem(() -> ZipSafety.extractSinglePayload(nestedArchive, OPTIONS))
                .messageKey().endsWith(".zip_unsafe"));
        assertTrue(problem(() -> ZipSafety.extractSinglePayload(noPayloadArchive, OPTIONS))
                .messageKey().endsWith(".unsupported_format"));
        assertEquals("RTS-BLD-009", problem(() -> ZipSafety.extractSinglePayload(bombArchive, OPTIONS.withArchiveLimit(64, 1.5))).code());
        assertEquals("RTS-BLD-007", problem(() -> ZipSafety.extractSinglePayload(bombArchive, OPTIONS.withUncompressedLimit(1000))).code());
        assertEquals("RTS-BLD-007", problem(() -> ZipSafety.extractSinglePayload(entryLimitArchive,
                OPTIONS.withArchiveLimit(1, 100.0))).code());
    }

    @Test
    void nbtCodecRoundTripsAllCommonTagTypesAndRejectsDepthTruncationBadType() {
        LinkedHashMap<String, NbtTag> tags = new LinkedHashMap<>();
        tags.put("byte", NbtTag.ofByte(7)); tags.put("short", NbtTag.ofShort(-1234));
        tags.put("int", NbtTag.ofInt(123456)); tags.put("long", NbtTag.ofLong(1234567890123L));
        tags.put("float", NbtTag.ofFloat(1.5f)); tags.put("double", NbtTag.ofDouble(2.25d));
        tags.put("string", NbtTag.ofString("hello"));
        tags.put("bytes", NbtTag.ofByteArray(new byte[]{1, -1, 127}));
        tags.put("ints", NbtTag.ofIntArray(new int[]{1, 2, 3}));
        tags.put("longs", NbtTag.ofLongArray(new long[]{4L, 5L}));
        tags.put("list", NbtTag.ofList(NbtTag.Type.INT, List.of(NbtTag.ofInt(9), NbtTag.ofInt(10))));
        tags.put("nested", NbtTag.ofCompound(new LinkedHashMap<>(Map.of("key", NbtTag.ofString("value")))));
        byte[] encoded = NbtCodec.encode("root", tags);
        NbtCodec.Root decoded = NbtCodec.decode(encoded, 16, encoded.length, 1000);
        assertEquals("root", decoded.name());
        assertEquals(7, decoded.get("byte").asByte());
        assertEquals(-1234, decoded.get("short").asShort());
        assertEquals(123456, decoded.get("int").asInt());
        assertEquals(1234567890123L, decoded.get("long").asLong());
        assertEquals(1.5f, decoded.get("float").asFloat());
        assertEquals(2.25d, decoded.get("double").asDouble());
        assertEquals("hello", decoded.get("string").asString());
        assertArrayEquals(new byte[]{1, -1, 127}, decoded.get("bytes").asByteArray());
        assertArrayEquals(new int[]{1, 2, 3}, decoded.get("ints").asIntArray());
        assertArrayEquals(new long[]{4L, 5L}, decoded.get("longs").asLongArray());
        assertEquals(10, decoded.get("list").asList().get(1).asInt());
        assertEquals("value", decoded.get("nested").asCompound().get("key").asString());
        LinkedHashMap<String, NbtTag> nested = new LinkedHashMap<>();
        nested.put("deep", NbtTag.ofCompound(new LinkedHashMap<>(Map.of("x", NbtTag.ofInt(1)))));
        byte[] deep = NbtCodec.encode("", nested);
        NbtCodec.NbtException depth = assertThrows(NbtCodec.NbtException.class,
                () -> NbtCodec.decode(deep, 1, deep.length, 1000));
        assertTrue(depth.limit());
        assertThrows(NbtCodec.NbtException.class, () -> NbtCodec.decode(encoded, 16, 4, 1000));
        NbtCodec.NbtException trunc = assertThrows(NbtCodec.NbtException.class,
                () -> NbtCodec.decode(Arrays.copyOf(encoded, encoded.length - 2), 16, encoded.length, 1000));
        assertFalse(trunc.limit());
        assertThrows(NbtCodec.NbtException.class, () -> NbtCodec.decode(new byte[]{13, 0, 0}, 16, 10, 1000));
        assertThrows(NbtCodec.NbtException.class, () -> NbtCodec.decode(new byte[]{10, 0, 0, 0, 0}, 4, 10, 100));
    }

    @Test
    void jsonSupportRejectsDuplicatesDepthAndMalformedInputButReadsEscapes() {
        Object parsed = JsonSupport.parse("{\"a\":[1,-2,true,false,null,\"x\\n\\u0041\"]}", 8, 1000);
        Map<String, Object> obj = JsonSupport.object(parsed);
        List<Object> arr = JsonSupport.array(obj.get("a"));
        assertEquals(1L, arr.get(0)); assertEquals(-2L, arr.get(1)); assertEquals(Boolean.TRUE, arr.get(2));
        assertEquals("x\nA", arr.get(5));
        assertEquals("\"a\\n\\\"b\\\\\"", JsonSupport.quote("a\n\"b\\"));
        assertThrows(JsonSupport.JsonException.class, () -> JsonSupport.parse("{\"a\":1,\"a\":2}", 8, 1000));
        assertThrows(JsonSupport.JsonException.class, () -> JsonSupport.parse("{\"a\":1,}", 8, 1000));
        assertThrows(JsonSupport.JsonException.class, () -> JsonSupport.parse("{\"a\":", 8, 1000));
        JsonSupport.JsonException depth = assertThrows(JsonSupport.JsonException.class,
                () -> JsonSupport.parse("{\"a\":{\"b\":1}}", 1, 1000));
        assertTrue(depth.limit());
        JsonSupport.JsonException chars = assertThrows(JsonSupport.JsonException.class,
                () -> JsonSupport.parse("{\"a\":1}", 8, 3));
        assertTrue(chars.limit());
        assertThrows(JsonSupport.JsonException.class, () -> JsonSupport.parse("[1,2", 8, 100));
    }

    @Test
    void registryUnwrapsSafeZipAndRejectsZipSlipAndOversizedInput() throws Exception {
        byte[] sponge = spongeFixture();
        BlueprintCodec codec = new BlueprintCodec();
        FormatResult viaZip = codec.read(zip(Map.of("demo.schem", sponge)), "archive.zip", OPTIONS);
        assertTrue(viaZip.success(), () -> "diagnostics " + viaZip.diagnostics());
        assertEquals(com.gtnhrts.rts.api.blueprint.BlueprintFormat.SPONGE_SCHEM, viaZip.blueprint().orElseThrow().meta().format());
        FormatResult slip = codec.read(zip(Map.of("../evil.schem", sponge)), "archive.zip", OPTIONS);
        assertFalse(slip.success());
        assertEquals("RTS-BLD-009", slip.diagnostics().get(0).code());
        FormatResult tooLarge = codec.read(new byte[200], "big.bin",
                OPTIONS.withLimits(new BlueprintLimits(100, 100, 10, 8)));
        assertFalse(tooLarge.success());
        assertEquals("RTS-BLD-007", tooLarge.diagnostics().get(0).code());
        FormatResult zipGzip = codec.read(zip(Map.of("demo.schem", ZipSafety.gzip(sponge))), "z.zip", OPTIONS);
        assertFalse(zipGzip.success());
        assertEquals("RTS-BLD-009", zipGzip.diagnostics().get(0).code());
    }

    @Test
    void blockStateParsingCanonicalizationAndCleanerDiagnosticRules() {
        NbtMapper.BlockStateText state = NbtMapper.parseBlockState("minecraft:stone[facing=north,waterlogged=false]");
        assertNotNull(state);
        assertEquals("minecraft:stone", state.blockId());
        assertEquals("north", state.props().get("facing"));
        assertEquals("minecraft:stone[facing=north,waterlogged=false]", NbtMapper.formatBlockState(state.blockId(), state.props()));
        assertEquals("minecraft:stone", NbtMapper.formatBlockState("minecraft:stone", Map.of()));
        assertNull(NbtMapper.parseBlockState(""));
        assertNull(NbtMapper.parseBlockState("bad id"));
        assertNull(NbtMapper.parseBlockState("minecraft:stone[facing]"));
        assertNull(NbtMapper.parseBlockState("minecraft:stone[facing=north]trailing"));
        assertTrue(NbtMapper.standardKnownBlocks().contains("minecraft:stone"));
        assertEquals("minecraft:stone", NbtMapper.legacyBlockName(1));
        FormatOptions options = OPTIONS;
        GridPos local = new GridPos(0, 0, 0);
        NbtMapper.CleanCell cleaned = NbtMapper.clean("mod:unknown", 0,
                new LinkedHashMap<>(Map.of("facing", "north", "waterlogged", "true", "Items", "secret")),
                Map.of("tier", "3", "Energy", "100"),
                Map.of("channel", "{\"string\":\"red\"}", "Inventory", "secret", "badField", "{\"int\":1}"),
                options, local);
        assertEquals(NbtMapper.UNKNOWN_BLOCK_ID, cleaned.cell().blockId());
        assertEquals("north", cleaned.cell().props().get("facing"));
        assertEquals("true", cleaned.cell().props().get("waterlogged"));
        assertFalse(cleaned.cell().props().containsKey("Items"));
        assertEquals(Map.of("tier", "3"), cleaned.cell().config());
        assertEquals(Map.of("channel", "{\"string\":\"red\"}"), cleaned.cell().beFields());
        assertEquals(4, cleaned.diagnostics().stream().filter(d -> d.messageKey().endsWith(".be_field_dropped")).count());
        assertTrue(cleaned.diagnostics().stream().anyMatch(d -> d.messageKey().endsWith(".unknown_block")));
        assertTrue(cleaned.diagnostics().stream().anyMatch(d -> d.messageKey().endsWith(".unknown_property")));
        assertThrows(IllegalArgumentException.class, () -> new FormatOptions(null, Set.of(), 1, 1, 2.0, 1));
        assertThrows(IllegalArgumentException.class, () -> new FormatOptions(OPTIONS.limits(), Set.of(), 0, 1, 2.0, 1));
        assertThrows(IllegalArgumentException.class, () -> new FormatOptions(OPTIONS.limits(), Set.of(), 1, 1, 1.0, 1));
        assertThrows(IllegalArgumentException.class, () -> new FormatOptions(OPTIONS.limits(), Set.of(), 1, 1, 2.0, 0));
    }
}
