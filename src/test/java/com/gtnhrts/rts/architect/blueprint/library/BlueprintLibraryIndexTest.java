package com.gtnhrts.rts.architect.blueprint.library;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintBuilder;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class BlueprintLibraryIndexTest {
    @TempDir Path tmp;

    @Test
    void addIndexesMetadataAndReopenedServiceReadsSameContent() {
        LibraryFixture f = LibraryFixture.open(tmp);
        var added = f.add("a", "  Main Blueprint  ");
        assertTrue(added.ok());
        var asset = added.value();
        assertTrue(asset.meta().assetId().matches("bp-[a-f0-9]{12}"));
        assertEquals("Main Blueprint", asset.meta().name());
        assertEquals(List.of("alpha", "beta"), asset.meta().tags());
        assertEquals(BlueprintFormat.R2_JSON, asset.meta().format());
        assertEquals("source-hash-a", asset.meta().sourceHash());
        assertEquals(1, asset.currentVersion());
        assertEquals(1, asset.versions().size());
        assertTrue(asset.versions().get(0).current());
        assertEquals(added.libraryRevision(), 1L);
        assertFalse(asset.deleted());
        assertFalse(asset.unreadable());
        assertTrue(asset.totalBytes() > 0);
        var list = f.service.list(false);
        assertTrue(list.ok());
        assertEquals(1, list.value().size());
        var read = f.service.readCurrent(asset.meta().assetId());
        assertTrue(read.ok());
        assertEquals("minecraft:stone", read.value().cells().get(new GridPos(0, 0, 0)).blockId());
        assertEquals("north", read.value().cells().get(new GridPos(0, 0, 0)).props().get("facing"));
        var reopened = f.reopen();
        assertEquals(1, reopened.service.list(false).value().size());
        assertTrue(reopened.service.readCurrent(asset.meta().assetId()).ok());
        assertEquals(1L, reopened.service.view().libraryRevision());
        assertTrue(f.sink.snapshot().stream().allMatch(e -> e.fields().keySet().stream().noneMatch(k -> k.equals("content") || k.equals("description"))));
    }

    @Test
    void addIsIdempotentForSameSourceHashAndRejectsSameNameDifferentContent() {
        LibraryFixture f = LibraryFixture.open(tmp);
        var first = f.service.add(LibraryFixture.blueprint("a"), "Alpha", "d", List.of("t"), null, null);
        assertTrue(first.ok());
        String id = first.value().meta().assetId();
        long rev = first.libraryRevision();
        var again = f.service.add(LibraryFixture.blueprint("a"), "Completely different", "x", List.of(), null, null);
        assertTrue(again.ok());
        assertEquals(id, again.value().meta().assetId());
        assertEquals("Alpha", again.value().meta().name());
        assertEquals(rev, again.libraryRevision());
        assertEquals(1, f.service.list(false).value().size());
        var conflict = f.service.add(LibraryFixture.blueprint("c"), "alpha", "other", List.of(), null, null);
        assertFalse(conflict.ok());
        assertEquals(LibraryCodes.NAME_CONFLICT, conflict.code());
        assertEquals(LibraryCodes.NAME_CONFLICT_KEY, conflict.messageKey());
        assertEquals(rev, f.service.view().libraryRevision());
        // Same sourceHash but explicit sourceName/sourceHash override keeps supplied source metadata.
        var override = f.service.add(LibraryFixture.blueprint("d"), "Delta", "desc", List.of(), "safe-name.nbt", "hash-custom");
        assertTrue(override.ok());
        assertEquals("safe-name.nbt", override.value().meta().sourceName());
        assertEquals("hash-custom", override.value().meta().sourceHash());
    }

    @Test
    void addRejectsInvalidNameAndBlockingContentBeforeAnyWrite() {
        LibraryFixture f = LibraryFixture.open(tmp);
        for (String name : List.of("", "   ", "a".repeat(65), "bad\nname", "bad\u0000name")) {
            var result = f.service.add(LibraryFixture.blueprint("a"), name, "", List.of(), null, null);
            assertFalse(result.ok(), "name=" + name);
            assertEquals(LibraryCodes.NAME_INVALID, result.code());
        }
        Blueprint invalid = new BlueprintBuilder().name("bad").sourceHash("hash")
                .cell(new BlueprintCell(new GridPos(0, 0, 0), "minecraft:stone", 0,
                        Map.of("facing", "north", "unknownProp", "x"), Map.of(), Map.of(), List.of(StructureRole.ANY))).build();
        var invalidContent = f.service.add(invalid, "Valid Name", "", List.of(), null, null);
        assertFalse(invalidContent.ok());
        assertEquals(LibraryCodes.CONTENT_INVALID, invalidContent.code());
        var badTags = f.service.add(LibraryFixture.blueprint("a"), "Valid Name", "", List.of("x".repeat(25)), null, null);
        assertFalse(badTags.ok());
        assertEquals(LibraryCodes.QUOTA_EXCEEDED, badTags.code());
        assertEquals(0, f.service.list(true).value().size());
        assertFalse(f.service.view().quarantined());
    }

    @Test
    void codecIsStrictAboutUnknownAndMissingFieldsAndContentRoundTrips() {
        BlueprintLibraryCodec codec = new BlueprintLibraryCodec();
        assertEquals(1, codec.dataVersion());
        Blueprint blueprint = LibraryFixture.blueprint("a");
        Json encoded = codec.contentCodec().encode(new EncodeContext("blueprints", "global"), blueprint);
        Blueprint decoded = codec.contentCodec().decode(new DecodeContext("blueprints", "global"), encoded);
        assertEquals(blueprint.cells(), decoded.cells());
        assertEquals("R2_JSON", ((Json.Obj) encoded).fields().get("format").toString().contains("R2_JSON") ? "R2_JSON" : "");
        Json encryptedLike = codec.encode(new EncodeContext("blueprint-index", "global"),
                new BlueprintLibrary(BlueprintLibraryIndex.empty(), Map.of()));
        Json.Obj root = (Json.Obj) encryptedLike;
        LinkedHashMap<String, Json> extra = new LinkedHashMap<>(root.fields());
        extra.put("unknown", new Json.Str("x"));
        assertThrows(DataCodecException.class, () -> codec.decode(new DecodeContext("blueprint-index", "global"), new Json.Obj(extra)));
        LinkedHashMap<String, Json> missing = new LinkedHashMap<>(root.fields());
        missing.remove("assets");
        assertThrows(DataCodecException.class, () -> codec.decode(new DecodeContext("blueprint-index", "global"), new Json.Obj(missing)));
        assertThrows(DataCodecException.class, () -> codec.contentCodec().decode(new DecodeContext("blueprints", "global"),
                new Json.Obj(new LinkedHashMap<>(Map.of("format", new Json.Str("R2_JSON"), "formatVersion", new Json.Num(BigDecimal.ONE),
                        "payload", new Json.Str("not-base64***"))))));
        Blueprint blocking = new BlueprintBuilder().name("bad").sourceHash("hash")
                .cell(new BlueprintCell(new GridPos(0, 0, 0), "minecraft:stone", 0,
                        Map.of("facing", "north", "unknownProp", "x"), Map.of(), Map.of(), List.of(StructureRole.ANY))).build();
        assertThrows(DataCodecException.class, () -> codec.contentCodec().encode(new EncodeContext("blueprints", "global"), blocking));
    }
}
