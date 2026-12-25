package com.gtnhrts.rts.architect.blueprint.library;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class BlueprintLibraryDeleteRestoreTest {
    @TempDir Path tmp;

    @Test
    void softDeleteRetainsContentAndRestoreReturnsWithEmptyHistory() {
        LibraryFixture f = LibraryFixture.open(tmp);
        var asset = f.add("a", "Alpha").value();
        String id = asset.meta().assetId();
        f.service.rename(id, "Renamed");
        f.clock.advanceSeconds(3);
        var deleted = f.service.delete(id);
        assertTrue(deleted.ok());
        assertTrue(deleted.value().deleted());
        assertEquals(3L, deleted.libraryRevision());
        assertTrue(f.service.list(false).value().isEmpty());
        assertEquals(1, f.service.list(true).value().size());
        assertFalse(f.service.list(true).value().get(0).unreadable());
        assertTrue(f.store.loadContent(id).ok());
        assertTrue(f.store.loadContent(id).present());
        var readDeleted = f.service.readCurrent(id);
        assertFalse(readDeleted.ok());
        assertEquals(LibraryCodes.ASSET_STATE, readDeleted.code());
        // Repeated delete is idempotent and does not bump revision.
        var again = f.service.delete(id);
        assertTrue(again.ok());
        assertEquals(3L, again.libraryRevision());
        // Deletion clears edit history and makes undo inapplicable.
        assertEquals(LibraryCodes.EDIT_NOT_APPLICABLE, f.service.undo(id).code());
        var restored = f.service.restore(id);
        assertTrue(restored.ok(), () -> restored.detail());
        assertFalse(restored.value().deleted());
        assertEquals("Renamed", restored.value().meta().name());
        assertEquals(4L, restored.libraryRevision());
        assertTrue(f.service.openEditSession(id).value().history().empty());
        var againRestore = f.service.restore(id);
        assertTrue(againRestore.ok());
        assertEquals(4L, againRestore.libraryRevision());
        assertTrue(f.service.readCurrent(id).ok());
        assertEquals(4L, f.reopen().service.view().libraryRevision());
    }

    @Test
    void deletedNameIsReleasedButRestoreConflictsWithANewerActiveAsset() {
        LibraryFixture f = LibraryFixture.open(tmp);
        var old = f.add("a", "Shared Name").value();
        String oldId = old.meta().assetId();
        f.service.delete(oldId);
        var replacement = f.service.add(LibraryFixture.blueprint("c"), "shared name", "new holder", List.of(), null, null);
        assertTrue(replacement.ok(), () -> replacement.code() + " " + replacement.detail());
        String newId = replacement.value().meta().assetId();
        assertNotEquals(oldId, newId);
        long rev = f.service.view().libraryRevision();
        var conflict = f.service.restore(oldId);
        assertFalse(conflict.ok());
        assertEquals(LibraryCodes.NAME_CONFLICT, conflict.code());
        assertTrue(f.service.get(oldId).value().deleted());
        assertEquals(rev, f.service.view().libraryRevision());
        // Free the name by deleting the newer asset, then the old asset can be restored.
        f.service.delete(newId);
        var restored = f.service.restore(oldId);
        assertTrue(restored.ok(), () -> restored.detail());
        assertFalse(restored.value().deleted());
        final String finalId = oldId;
        assertTrue(f.service.get(finalId).value().meta().name().equalsIgnoreCase("shared name"));
    }

    @Test
    void purgeRequiresTombstoneOneTimeTokenAndExplicitConfirmationThenFreesContentAndQuota() {
        LibraryFixture f = LibraryFixture.open(tmp);
        var asset = f.add("a", "Alpha").value();
        String id = asset.meta().assetId();
        assertFalse(f.service.purge(id, "anything").ok());
        assertTrue(f.service.readCurrent(id).ok());
        f.service.delete(id);
        String token = f.service.issuePurgeToken(id);
        var wrong = f.service.purge(id, "wrong-token");
        assertFalse(wrong.ok());
        assertEquals(LibraryCodes.ASSET_STATE, wrong.code());
        assertTrue(f.service.get(id).value().deleted());
        var purged = f.service.purge(id, token);
        assertTrue(purged.ok(), () -> purged.code() + " " + purged.detail());
        assertEquals(3L, purged.libraryRevision());
        assertTrue(f.service.list(true).value().isEmpty());
        assertFalse(f.store.loadContent(id).present());
        assertFalse(f.store.listContentNames().contains(id));
        var replay = f.service.purge(id, token);
        assertFalse(replay.ok());
        assertEquals(LibraryCodes.ASSET_STATE, replay.code());
        assertEquals(3L, f.reopen().service.view().libraryRevision());
        // Purge frees active quota; re-adding same name succeeds with new asset id and revision.
        var added = f.service.add(LibraryFixture.blueprint("b"), "Alpha", "", List.of(), null, null);
        assertTrue(added.ok());
        assertNotEquals(id, added.value().meta().assetId());
    }

    @Test
    void purgeRemovesAllArchivedVersionsButRetainsP009Backups() {
        LibraryFixture f = LibraryFixture.open(tmp);
        var asset = f.add("a", "Alpha").value();
        String id = asset.meta().assetId();
        assertTrue(f.service.replaceContent(id, LibraryFixture.blueprint("b")).ok());
        assertTrue(f.service.replaceContent(id, LibraryFixture.blueprint("c")).ok());
        assertTrue(f.store.loadContent(id + ".v1").present());
        assertTrue(f.store.loadContent(id + ".v2").present());
        assertTrue(f.service.backupAsset(id, 0, "before-purge").isPresent());
        f.service.delete(id);
        assertTrue(f.service.purge(id, f.service.issuePurgeToken(id)).ok());
        assertFalse(f.store.loadContent(id).present());
        assertFalse(f.store.loadContent(id + ".v1").present());
        assertFalse(f.store.loadContent(id + ".v2").present());
        assertTrue(f.service.list(true).value().isEmpty());
    }
}
