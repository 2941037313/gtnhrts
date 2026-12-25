package com.gtnhrts.rts.architect.blueprint.library;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class BlueprintLibraryQuotaTest {
    @TempDir Path tmp;

    @Test
    void pureQuotaBoundariesAndDeletedAssetsAreExcludedFromActiveUsage() {
        assertEquals(512, BlueprintLibraryLimits.MAX_ASSETS);
        assertEquals(16, BlueprintLibraryLimits.MAX_VERSIONS_PER_ASSET);
        assertEquals(32, BlueprintLibraryLimits.MAX_UNDO_DEPTH);
        assertEquals(4 * 1024 * 1024, BlueprintLibraryLimits.MAX_INDEX_BYTES);
        assertTrue(BlueprintLibraryQuota.within(new BlueprintLibraryQuota.Usage(512, 1024, 2048, 3072)));
        assertFalse(BlueprintLibraryQuota.within(new BlueprintLibraryQuota.Usage(513, 1024, 2048, 3072)));
        assertTrue(BlueprintLibraryQuota.within(new BlueprintLibraryQuota.Usage(1, (1L << 30) - 100, 100, 1L << 30)));
        assertFalse(BlueprintLibraryQuota.within(new BlueprintLibraryQuota.Usage(1, (1L << 30) + 1, 0, (1L << 30) + 1)));
        assertFalse(BlueprintLibraryQuota.within(new BlueprintLibraryQuota.Usage(1, 100, 4 * 1024 * 1024 + 1, 4 * 1024 * 1024 + 101)));
        LibraryFixture f = LibraryFixture.open(tmp);
        var active = f.add("a", "Alpha").value().meta();
        f.add("b", "Beta");
        BlueprintLibraryIndex index = f.store.load().library().index();
        assertEquals(2, BlueprintLibraryQuota.usage(index, 1000, 2000).activeAssets());
        assertEquals(3000, BlueprintLibraryQuota.usage(index, 1000, 2000).totalBytes());
        assertTrue(BlueprintLibraryQuota.summary(BlueprintLibraryQuota.usage(index, 1000, 2000)).contains("assets=2/512"));
        f.service.delete(active.assetId());
        BlueprintLibraryIndex afterDelete = f.store.load().library().index();
        assertEquals(1, BlueprintLibraryQuota.usage(afterDelete, 1000, 2000).activeAssets());
        assertTrue(f.service.view().assets().stream().filter(a -> a.meta().assetId().equals(active.assetId())).findFirst().orElseThrow().deleted());
        assertThrows(IllegalArgumentException.class, () -> new BlueprintLibraryQuota.Usage(-1, 0, 0, 0));
    }

    @Test
    void tagAndDescriptionAndVersionOverflowFailBeforePersistence() {
        LibraryFixture f = LibraryFixture.open(tmp);
        var asset = f.add("a", "Alpha").value();
        String id = asset.meta().assetId();
        long rev = f.service.view().libraryRevision();
        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i < 17; i++) tooMany.add("t" + i);
        assertEquals(LibraryCodes.QUOTA_EXCEEDED, f.service.setTags(id, tooMany).code());
        assertEquals(LibraryCodes.QUOTA_EXCEEDED, f.service.setTags(id, List.of("x".repeat(25))).code());
        assertEquals(LibraryCodes.QUOTA_EXCEEDED, f.service.setTags(id, List.of("   ")).code());
        assertEquals(LibraryCodes.QUOTA_EXCEEDED, f.service.setDescription(id, "d".repeat(513)).code());
        assertEquals(rev, f.service.view().libraryRevision());
        assertEquals(List.of("alpha", "beta"), f.service.get(id).value().meta().tags());
        assertEquals("description-Alpha", f.service.get(id).value().meta().description());
        // Replacing content 15 times builds versions 1..16; the next replacement is rejected with no writes.
        for (int i = 1; i <= 15; i++) {
            String variant = i % 2 == 0 ? "c" : "b";
            var replaced = f.service.replaceContent(id, LibraryFixture.blueprint(variant));
            assertTrue(replaced.ok(), "iteration " + i + ": " + replaced.code() + " " + replaced.detail());
            assertEquals(i + 1, replaced.value().versions().size());
        }
        long beforeOverflow = f.service.view().libraryRevision();
        var overflow = f.service.replaceContent(id, LibraryFixture.blueprint("a"));
        assertFalse(overflow.ok());
        assertEquals(LibraryCodes.QUOTA_EXCEEDED, overflow.code());
        assertEquals(beforeOverflow, f.service.view().libraryRevision());
        assertEquals(16, f.service.get(id).value().versions().size());
        assertEquals(16, f.store.load().library().index().assets().get(id).currentVersion());
        assertTrue(f.store.loadContent(id + ".v15").present());
        f.service.delete(id);
        assertEquals(LibraryCodes.ASSET_STATE, f.service.replaceContent(id, LibraryFixture.blueprint("a")).code());
    }
}
