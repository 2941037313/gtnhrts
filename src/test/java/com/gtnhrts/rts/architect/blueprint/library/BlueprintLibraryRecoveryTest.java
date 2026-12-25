package com.gtnhrts.rts.architect.blueprint.library;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.core.store.Backup;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class BlueprintLibraryRecoveryTest {
    @TempDir Path tmp;

    @Test
    void corruptIndexQuarantinesReadOnlyPreservesBytesAndRestoresOnlyFromExplicitBackup() throws Exception {
        LibraryFixture f = LibraryFixture.open(tmp);
        var asset = f.add("a", "Alpha").value();
        Backup indexBackup = f.service.backupIndex("before-corruption").orElseThrow();
        Path indexFile = f.dataFile("blueprint-index", "index");
        assertNotNull(indexFile, "index file should exist under P009 data root");
        byte[] corrupt = "{definitely-corrupt-index".getBytes(StandardCharsets.UTF_8);
        Files.write(indexFile, corrupt);
        LibraryFixture reopened = f.reopen();
        BlueprintLibraryView view = reopened.service.view();
        assertTrue(view.quarantined());
        assertTrue(view.assets().isEmpty());
        assertFalse(view.quarantineCode().isEmpty());
        var blockedAdd = reopened.service.add(LibraryFixture.blueprint("b"), "Blocked", "", List.of(), null, null);
        assertFalse(blockedAdd.ok());
        assertEquals(LibraryCodes.CONTENT_INVALID, reopened.service.add(null, "Bad", "", List.of(), null, null).code());
        assertArrayEquals(corrupt, Files.readAllBytes(indexFile), "quarantine must preserve original bytes");
        var refused = reopened.service.recoverFromBackup(null, indexBackup, false);
        assertFalse(refused.ok());
        assertEquals(LibraryCodes.RECOVERY_FAILED, refused.code());
        var restored = reopened.service.recoverFromBackup(null, indexBackup, true);
        assertTrue(restored.ok(), () -> restored.code() + " " + restored.detail());
        BlueprintLibraryView after = reopened.service.view();
        assertFalse(after.quarantined());
        assertEquals(1, after.assets().size());
        assertEquals(asset.meta().assetId(), after.assets().get(0).meta().assetId());
        assertTrue(reopened.service.readCurrent(asset.meta().assetId()).ok());
    }

    @Test
    void corruptOrMissingContentMarksOnlyThatAssetUnreadableAndRecoversFromContentBackup() throws Exception {
        LibraryFixture f = LibraryFixture.open(tmp);
        var asset = f.add("a", "Alpha").value();
        String id = asset.meta().assetId();
        Backup contentBackup = f.service.backupAsset(id, 0, "before-corruption").orElseThrow();
        Path contentFile = f.dataFile("blueprints", id);
        assertNotNull(contentFile);
        Files.write(contentFile, new byte[]{1, 2, 3, 4, 5});
        LibraryFixture reopened = f.reopen();
        BlueprintLibraryView view = reopened.service.view();
        assertFalse(view.quarantined());
        assertEquals(1, view.assets().size());
        assertTrue(view.assets().get(0).unreadable());
        assertFalse(reopened.service.readCurrent(id).ok());
        var badRecovery = reopened.service.recoverFromBackup(id, contentBackup, false);
        assertFalse(badRecovery.ok());
        assertEquals(LibraryCodes.RECOVERY_FAILED, badRecovery.code());
        var missingBackup = reopened.service.recoverFromBackup(id, null, true);
        assertEquals(LibraryCodes.RECOVERY_FAILED, missingBackup.code());
        var restored = reopened.service.recoverFromBackup(id, contentBackup, true);
        assertTrue(restored.ok(), () -> restored.code() + " " + restored.detail());
        assertFalse(reopened.service.view().assets().get(0).unreadable());
        var read = reopened.service.readCurrent(id);
        assertTrue(read.ok());
        assertEquals("minecraft:stone", read.value().cells().get(new com.gtnhrts.rts.api.blueprint.GridPos(0, 0, 0)).blockId());
        assertEquals(LibraryCodes.ASSET_STATE, reopened.service.recoverFromBackup("bp-ffffffffffff", contentBackup, true).code());
    }

    @Test
    void unreferencedContentFilesAreReportedAsOrphansAndNeverAutomaticallyDeleted() throws Exception {
        LibraryFixture f = LibraryFixture.open(tmp);
        var first = f.add("a", "Alpha").value();
        var orphanHandle = f.dataStore.handle(BlueprintLibraryStore.contentKey("orphan-bp"), f.store.codec().contentCodec());
        orphanHandle.save(LibraryFixture.blueprint("d"), null);
        orphanHandle.close();
        LibraryFixture reopened = f.reopen();
        BlueprintLibraryView view = reopened.service.view();
        assertTrue(view.orphanAssets().contains("orphan-bp"));
        assertEquals(Set.of("orphan-bp"), view.orphanAssets());
        assertTrue(reopened.store.loadContent("orphan-bp").present());
        // Ordinary metadata edits do not delete or silently absorb the orphan.
        assertTrue(reopened.service.rename(first.meta().assetId(), "Beta").ok());
        assertTrue(reopened.service.view().orphanAssets().contains("orphan-bp"));
        assertTrue(reopened.store.loadContent("orphan-bp").present());
    }

    @Test
    void multiKeyWriteFailureUsesWalRecoveryAndNeverLeavesIndexPointingAtMissingContent() {
        LibraryFixture f = LibraryFixture.open(tmp);
        var first = f.add("a", "Alpha").value();
        String firstId = first.meta().assetId();
        f.ops.failMoveTargetContaining = "blueprint-index";
        var failed = f.service.add(LibraryFixture.blueprint("c"), "Second", "desc", List.of(), null, null);
        assertFalse(failed.ok());
        assertEquals("RTS-DATA-004", failed.code());
        f.ops.failMoveTargetContaining = null;
        f.store.recoverJournal();
        LibraryFixture after = f.reopen();
        BlueprintLibraryView view = after.service.view();
        assertFalse(view.quarantined());
        assertTrue(view.assets().size() == 1 || view.assets().size() == 2, "either whole change applied or none");
        for (var asset : view.assets()) {
            assertFalse(asset.unreadable(), "index must never point to missing content: " + asset.meta().assetId());
            assertTrue(after.service.readCurrent(asset.meta().assetId()).ok());
        }
        assertTrue(after.service.readCurrent(firstId).ok());
        if (view.assets().size() == 2) {
            String secondId = view.assets().stream().map(a -> a.meta().assetId()).filter(id -> !id.equals(firstId)).findFirst().orElseThrow();
            assertTrue(after.store.loadContent(secondId).present());
            assertEquals("minecraft:oak_log", after.service.readCurrent(secondId).value().cells().get(new com.gtnhrts.rts.api.blueprint.GridPos(0, 0, 0)).blockId());
        }
    }
}
