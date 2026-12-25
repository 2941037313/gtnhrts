package com.gtnhrts.rts.architect.blueprint.library;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class BlueprintLibraryRenameTest {
    @TempDir Path tmp;

    @Test
    void renameChangesMetadataOnlyPersistsHistoryAndAdvancesRevision() {
        LibraryFixture f = LibraryFixture.open(tmp);
        var asset = f.add("a", "Old Name").value();
        var readBefore = f.service.readCurrent(asset.meta().assetId()).value();
        f.clock.advanceSeconds(5);
        var renamed = f.service.rename(asset.meta().assetId(), "  New Name  ");
        assertTrue(renamed.ok(), () -> renamed.detail());
        assertEquals("New Name", renamed.value().meta().name());
        assertEquals(2L, renamed.libraryRevision());
        assertEquals(1, renamed.value().versions().size());
        assertEquals(asset.meta().sourceHash(), renamed.value().meta().sourceHash());
        assertNotEquals(asset.meta().updatedAt(), renamed.value().meta().updatedAt());
        assertEquals(asset.meta().createdAt(), renamed.value().meta().createdAt());
        assertEquals(readBefore.cells(), f.service.readCurrent(asset.meta().assetId()).value().cells());
        var session = f.service.openEditSession(asset.meta().assetId()).value();
        assertEquals(1, session.history().undoStack().size());
        assertEquals(BlueprintEditOp.Op.RENAME, session.history().undoStack().get(0).op());
        var reopened = f.reopen();
        assertEquals("New Name", reopened.service.get(asset.meta().assetId()).value().meta().name());
        assertEquals(1, reopened.service.openEditSession(asset.meta().assetId()).value().history().undoStack().size());
        assertEquals(2L, reopened.service.view().libraryRevision());
        // Renaming to the same normalized name is an idempotent no-op.
        var noop = reopened.service.rename(asset.meta().assetId(), "New Name");
        assertTrue(noop.ok());
        assertEquals(2L, noop.libraryRevision());
    }

    @Test
    void invalidConflictingOrDeletedRenameLeavesStateUntouched() {
        LibraryFixture f = LibraryFixture.open(tmp);
        var first = f.add("a", "First").value();
        f.add("c", "Second");
        long rev = f.service.view().libraryRevision();
        for (String bad : List.of("", " ", "x".repeat(65), "bad\nname", "bad\u007fname")) {
            var result = f.service.rename(first.meta().assetId(), bad);
            assertFalse(result.ok(), "bad=" + bad);
            assertEquals(LibraryCodes.NAME_INVALID, result.code());
        }
        var conflict = f.service.rename(first.meta().assetId(), "sEcOnD");
        assertFalse(conflict.ok());
        assertEquals(LibraryCodes.NAME_CONFLICT, conflict.code());
        assertEquals("First", f.service.get(first.meta().assetId()).value().meta().name());
        assertEquals(rev, f.service.view().libraryRevision());
        assertEquals(0, f.service.openEditSession(first.meta().assetId()).value().history().undoStack().size());
        var missing = f.service.rename("bp-000000000000", "X");
        assertEquals(LibraryCodes.ASSET_STATE, missing.code());
        f.service.delete(first.meta().assetId());
        var deleted = f.service.rename(first.meta().assetId(), "AfterDelete");
        assertEquals(LibraryCodes.ASSET_STATE, deleted.code());
        assertEquals("First", f.service.get(first.meta().assetId()).value().meta().name());
    }

    @Test
    void staleChecksumProducesRevisionConflictAndNoOverwrite() {
        LibraryFixture f = LibraryFixture.open(tmp);
        var asset = f.add("a", "First").value();
        BlueprintLibraryStore.LoadResult loaded = f.store.load();
        assertEquals(f.service.view().libraryRevision(), loaded.library().index().libraryRevision());
        BlueprintLibrary candidate = new BlueprintLibrary(
                new BlueprintLibraryIndex(2L, loaded.library().index().assets(), loaded.library().index().orphanAssets()),
                loaded.library().histories());
        var first = f.store.saveIndex(candidate, loaded.checksum());
        assertTrue(first.success(), () -> first.code());
        var stale = f.store.saveIndex(candidate, loaded.checksum());
        assertFalse(stale.success());
        assertEquals(LibraryCodes.REVISION_CONFLICT, stale.code());
        assertEquals(LibraryCodes.REVISION_CONFLICT_KEY, stale.messageKey());
        assertEquals(2L, f.store.load().library().index().libraryRevision());
        // Service reloads current revision, so a normal rename still succeeds with fresh CAS.
        assertTrue(f.service.rename(asset.meta().assetId(), "AfterConflict").ok());
        assertEquals(3L, f.service.view().libraryRevision());
    }
}
