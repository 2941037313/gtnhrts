package com.gtnhrts.rts.architect.blueprint.library;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class BlueprintLibraryUndoRedoTest {
    @TempDir Path tmp;

    @Test
    void undoAndRedoMetadataOpsPersistAndNewEditClearsRedo() {
        LibraryFixture f = LibraryFixture.open(tmp);
        var asset = f.add("a", "Alpha").value();
        String id = asset.meta().assetId();
        assertTrue(f.service.rename(id, "Beta").ok());
        assertTrue(f.service.setTags(id, List.of("red")).ok());
        assertTrue(f.service.setDescription(id, "new description").ok());
        assertEquals("new description", f.service.get(id).value().meta().description());
        var undoneDesc = f.service.undo(id);
        assertTrue(undoneDesc.ok());
        assertEquals("description-Alpha", undoneDesc.value().meta().description());
        assertEquals(List.of("red"), undoneDesc.value().meta().tags());
        assertEquals("Beta", undoneDesc.value().meta().name());
        var undoneTags = f.service.undo(id);
        assertTrue(undoneTags.ok());
        assertEquals(List.of("alpha", "beta"), undoneTags.value().meta().tags());
        var undoneName = f.service.undo(id);
        assertTrue(undoneName.ok());
        assertEquals("Alpha", undoneName.value().meta().name());
        assertEquals(LibraryCodes.EDIT_NOT_APPLICABLE, f.service.undo(id).code());
        var redoneName = f.service.redo(id);
        assertTrue(redoneName.ok());
        assertEquals("Beta", redoneName.value().meta().name());
        var redoneTags = f.service.redo(id);
        assertTrue(redoneTags.ok());
        assertEquals(List.of("red"), redoneTags.value().meta().tags());
        // A new edit clears the remaining redo branch.
        assertTrue(f.service.setDescription(id, "branch").ok());
        assertEquals(LibraryCodes.EDIT_NOT_APPLICABLE, f.service.redo(id).code());
        var history = f.reopen().service.openEditSession(id).value().history();
        assertTrue(history.redoStack().isEmpty());
        assertEquals(3, history.undoStack().size());
        var reopenedAsset = f.reopen().service.get(id).value();
        assertEquals("branch", reopenedAsset.meta().description());
        assertEquals("Beta", reopenedAsset.meta().name());
        assertEquals(List.of("red"), reopenedAsset.meta().tags());
    }

    @Test
    void switchVersionUndoRedoMovesContentAndArchivesWithoutDeletingVersions() {
        LibraryFixture f = LibraryFixture.open(tmp);
        var asset = f.add("a", "Alpha").value();
        String id = asset.meta().assetId();
        assertTrue(f.service.replaceContent(id, LibraryFixture.blueprint("b")).ok());
        assertTrue(f.service.replaceContent(id, LibraryFixture.blueprint("c")).ok());
        assertEquals("minecraft:oak_log", f.service.readCurrent(id).value().cells().get(new GridPos(0, 0, 0)).blockId());
        var switched = f.service.switchVersion(id, 1);
        assertTrue(switched.ok(), () -> switched.code() + " " + switched.detail());
        assertEquals(1, switched.value().currentVersion());
        assertEquals(3, switched.value().versions().size());
        assertEquals("minecraft:stone", f.service.readCurrent(id).value().cells().get(new GridPos(0, 0, 0)).blockId());
        assertTrue(f.store.loadContent(id + ".v2").present());
        assertFalse(f.store.loadContent(id + ".v1").present());
        var undone = f.service.undo(id);
        assertTrue(undone.ok(), () -> undone.code() + " " + undone.detail());
        assertEquals(3, undone.value().currentVersion());
        assertEquals("minecraft:oak_log", f.service.readCurrent(id).value().cells().get(new GridPos(0, 0, 0)).blockId());
        assertTrue(f.store.loadContent(id + ".v2").present());
        assertFalse(f.store.loadContent(id + ".v3").present());
        assertEquals(LibraryCodes.EDIT_NOT_APPLICABLE, f.service.undo(id).code());
        var redone = f.service.redo(id);
        assertTrue(redone.ok(), () -> redone.code() + " " + redone.detail());
        assertEquals(1, redone.value().currentVersion());
        assertEquals("minecraft:stone", f.service.readCurrent(id).value().cells().get(new GridPos(0, 0, 0)).blockId());
        assertEquals(3, f.service.get(id).value().versions().size());
        assertTrue(f.store.loadContent(id + ".v2").present());
        assertFalse(f.store.loadContent(id + ".v1").present());
        assertEquals(1, f.reopen().service.get(id).value().currentVersion());
    }

    @Test
    void undoConflictDeletedAndEmptyStackReturnCodesWithoutPartialChanges() {
        LibraryFixture f = LibraryFixture.open(tmp);
        var first = f.add("a", "Alpha").value();
        String id = first.meta().assetId();
        assertTrue(f.service.rename(id, "Beta").ok());
        f.add("c", "Alpha");
        long rev = f.service.view().libraryRevision();
        var conflict = f.service.undo(id);
        assertFalse(conflict.ok());
        assertEquals(LibraryCodes.NAME_CONFLICT, conflict.code());
        assertEquals("Beta", f.service.get(id).value().meta().name());
        assertEquals(rev, f.service.view().libraryRevision());
        assertEquals(1, f.service.openEditSession(id).value().history().undoStack().size());
        // Rename the newer asset away, then undo succeeds.
        String otherId = f.service.list(false).value().stream().filter(a -> !a.meta().assetId().equals(id)).findFirst().orElseThrow().meta().assetId();
        assertTrue(f.service.rename(otherId, "Gamma").ok());
        assertTrue(f.service.undo(id).ok());
        assertEquals("Alpha", f.service.get(id).value().meta().name());
        assertEquals(LibraryCodes.ASSET_STATE, f.service.undo("bp-ffffffffffff").code());
        f.service.delete(id);
        assertEquals(LibraryCodes.EDIT_NOT_APPLICABLE, f.service.undo(id).code());
        assertEquals(LibraryCodes.EDIT_NOT_APPLICABLE, f.service.redo(id).code());
    }

    @Test
    void historyDepthIsCappedAt32DiscardsOldestAndRemainsPersistent() {
        EditHistory history = EditHistory.none();
        for (int i = 1; i <= 33; i++) {
            EditHistory.Pushed pushed = history.push(BlueprintEditOp.rename("bp-000000000001", "n" + (i - 1), "n" + i));
            assertEquals(i >= 33, pushed.droppedOldest());
            history = pushed.history();
        }
        assertEquals(32, history.undoStack().size());
        assertTrue(history.undoStack().get(0).newName().equals("n2"));
        assertFalse(history.undoStack().get(0).newName().equals("n0"));
        LibraryFixture f = LibraryFixture.open(tmp);
        var asset = f.add("a", "n0").value();
        String id = asset.meta().assetId();
        for (int i = 1; i <= 33; i++) assertTrue(f.service.rename(id, "n" + i).ok());
        var session = f.reopen().service.openEditSession(id).value();
        assertEquals(32, session.history().undoStack().size());
        int undos = 0;
        while (f.service.undo(id).ok()) undos++;
        assertEquals(32, undos);
        assertEquals("n1", f.service.get(id).value().meta().name());
        assertEquals(LibraryCodes.EDIT_NOT_APPLICABLE, f.service.undo(id).code());
        assertTrue(f.sink.snapshot().stream().anyMatch(e -> e.reasonCode().equals("RTS-LIB-007")));
    }
}
