package com.gtnhrts.rts.automation.recipe.favorite;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteCodes;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteException;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteExportPreview;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteImportOptions;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteImportPlan;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteImporter;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteLimits;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteMatchStatus;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoritePolicy;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteSelectionMode;
import com.gtnhrts.rts.core.scope.DataRoot;
import com.gtnhrts.rts.core.store.DataStoreImpl;
import com.gtnhrts.rts.core.store.KindRegistry;
import com.gtnhrts.rts.core.store.NioStoreFileOps;
import com.gtnhrts.rts.testkit.McTestClock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FavoriteFileExchangeTest {

    private static final UUID PLAYER = UUID.fromString("87654321-4321-8765-cba9-876543210fed");

    private static final class Env {
        final DataRoot root;
        final List<DiagnosticEvent> events = new ArrayList<>();
        final DiagnosticSink sink = events::add;
        final KindRegistry kinds = new KindRegistry();
        final McTestClock clock = new McTestClock(Instant.parse("2026-12-25T12:00:00Z").toEpochMilli());
        final DataStoreImpl store;

        Env(Path game) {
            FavoriteStore.registerKind(kinds);
            root = DataRoot.of(game);
            store = new DataStoreImpl(root, kinds, new NioStoreFileOps(), clock, sink, "p077-file-test");
        }

        FavoriteRepository repository(ScopeId scope) {
            return new FavoriteRepository(store, scope, sink);
        }
    }

    @Test
    void previewThenExplicitFileExportRoundTripsAndImportsOnlyIntoCallerScope(@TempDir Path temp)
            throws Exception {
        Env env = new Env(temp.resolve("game"));
        ScopeId global = ScopeId.global();
        FavoriteRepository globalRepo = env.repository(global);
        assertTrue(globalRepo.load().isEmpty());
        globalRepo.add(FavoriteAutomationFixtures.entry("fav-a", "Circuit A",
                FavoriteAutomationFixtures.recipeA(), FavoriteSelectionMode.PINNED));
        globalRepo.add(FavoriteAutomationFixtures.entry("fav-wire", "Wire A",
                FavoriteAutomationFixtures.recipeWire(), FavoriteSelectionMode.PREFERRED));
        FavoriteService globalService = new FavoriteService(globalRepo, new FavoriteFileExchange());

        Path outDir = Files.createDirectories(temp.resolve("exports"));
        Path target = outDir.resolve("my-favorites.json");
        List<String> ids = List.of("fav-a", "fav-wire");
        FavoriteExportPreview preview = globalService.previewExport(ids);
        assertFalse(Files.exists(target), "preview alone never writes a file");
        FavoriteExportPreview written = globalService.exportToFile(ids, target);
        assertEquals(preview.checksum(), written.checksum());
        assertEquals(preview.entryCount(), written.entryCount());
        assertTrue(Files.isRegularFile(target));
        assertArrayEquals(preview.bytes(), Files.readAllBytes(target));
        try (var listing = Files.list(outDir)) {
            assertEquals(List.of("my-favorites.json"),
                    listing.map(path -> path.getFileName().toString()).sorted().toList(),
                    "atomic temporary file is moved away and cleaned");
        }
        String exportedText = Files.readString(target, StandardCharsets.UTF_8);
        assertTrue(exportedText.contains("\"ownerScope\":\"export\""));
        assertFalse(exportedText.contains("\"ownerScope\":\"global\""));

        // Explicit integration facade only reads the live catalog; it adds no automatic pin for PREFERRED.
        FavoritePolicy.Result policy = globalService.effectivePolicy(
                FavoriteAutomationFixtures.basePolicy(), FavoriteAutomationFixtures.catalog(
                        FavoriteAutomationFixtures.recipeA(), FavoriteAutomationFixtures.recipeWire()));
        assertTrue(policy.changed());
        assertEquals(FavoriteAutomationFixtures.recipeA().id(),
                policy.policy().pins().get(FavoriteAutomationFixtures.CIRCUIT));
        assertFalse(policy.policy().pins().containsKey(FavoriteAutomationFixtures.WIRE));
        assertTrue(policy.conflicts().isEmpty());

        ScopeId player = ScopeId.solo("Import Target").player(PLAYER);
        FavoriteRepository playerRepo = env.repository(player);
        assertTrue(playerRepo.load().isEmpty());
        FavoriteService playerService = new FavoriteService(playerRepo, new FavoriteFileExchange());
        var catalog = FavoriteAutomationFixtures.catalog(FavoriteAutomationFixtures.recipeA(),
                FavoriteAutomationFixtures.recipeWire());
        FavoriteImportPlan pending = playerService.previewImport(target, catalog,
                FavoriteImportOptions.NONE);
        assertEquals(2, pending.report().accepted());
        assertTrue(pending.needsWrite());
        assertTrue(playerRepo.list().isEmpty(), "previewImport performs no write");

        FavoriteImportPlan imported = playerService.importFromFile(target, catalog,
                FavoriteImportOptions.NONE);
        assertEquals(2, imported.report().accepted());
        assertEquals(0, imported.report().needsRepair());
        assertEquals(2, playerRepo.list().size());
        String playerOwner = ScopeKey.of(player).value();
        for (var entry : playerRepo.list().entries()) {
            assertEquals(playerOwner, entry.ownerScope());
            assertFalse("export".equals(entry.ownerScope()));
            assertFalse("global".equals(entry.ownerScope()));
        }
        assertNotNull(playerRepo.list().findById("fav-a").orElse(null));
        assertEquals(FavoriteAutomationFixtures.recipeWire().id(),
                playerRepo.list().findById("fav-wire").orElseThrow().recipeId());
        assertEquals(2, globalRepo.list().size());
        for (var entry : globalRepo.list().entries()) {
            assertEquals("global", entry.ownerScope());
        }

        long revisionBefore = playerRepo.list().revision();
        FavoriteImportPlan again = playerService.importFromFile(target, catalog,
                FavoriteImportOptions.NONE);
        assertEquals(0, again.report().accepted());
        assertEquals(2, again.report().skipped());
        assertFalse(again.needsWrite());
        assertEquals(revisionBefore, playerRepo.list().revision());
    }

    @Test
    void oversizedCorruptOrUnreadableFilesNeverModifyExistingFavorites(@TempDir Path temp)
            throws Exception {
        Env env = new Env(temp.resolve("game"));
        FavoriteRepository repo = env.repository(ScopeId.global());
        assertTrue(repo.load().isEmpty());
        repo.add(FavoriteAutomationFixtures.entry("fav-a", "Circuit A",
                FavoriteAutomationFixtures.recipeA(), FavoriteSelectionMode.PINNED));
        FavoriteService service = new FavoriteService(repo, new FavoriteFileExchange());
        FavoriteFileExchange exchange = new FavoriteFileExchange();
        var catalog = FavoriteAutomationFixtures.catalog(FavoriteAutomationFixtures.recipeA(),
                FavoriteAutomationFixtures.recipeB());
        int sizeBefore = repo.list().size();
        long revisionBefore = repo.list().revision();
        String checksumBefore = repo.store().checksum();

        byte[] huge = new byte[FavoriteLimits.DEFAULT.maxBytes() + 1];
        java.util.Arrays.fill(huge, (byte) ' ');
        Path hugeFile = temp.resolve("huge-favorites.json");
        Files.write(hugeFile, huge);
        FavoriteException readLimit = assertThrows(FavoriteException.class, () ->
                exchange.readImportFile(hugeFile));
        assertEquals(FavoriteCodes.LIMIT, readLimit.code());
        FavoriteImportPlan hugePlan = service.importFromFile(hugeFile, catalog,
                FavoriteImportOptions.NONE);
        assertEquals(1, hugePlan.report().rejected());
        assertEquals(FavoriteCodes.LIMIT, hugePlan.report().code());
        assertEquals(FavoriteMatchStatus.LIMIT_EXCEEDED,
                hugePlan.report().items().get(0).matchStatus());
        assertEquals(-1, hugePlan.report().items().get(0).sourceIndex());
        assertFalse(hugePlan.needsWrite());
        assertEquals(FavoriteCodes.LIMIT, service.previewImport(hugeFile, catalog,
                FavoriteImportOptions.NONE).report().code());
        assertEquals(huge.length, Files.size(hugeFile));

        Path smallerLimitFile = temp.resolve("small-limit.json");
        Files.write(smallerLimitFile, new byte[5000]);
        FavoriteException smallerLimit = assertThrows(FavoriteException.class, () ->
                exchange.readImportFile(smallerLimitFile,
                        new FavoriteLimits(64, 64, 64, 32, 16, 4096)));
        assertEquals(FavoriteCodes.LIMIT, smallerLimit.code());

        Path bad = temp.resolve("bad-favorites.json");
        Files.writeString(bad, "{ not valid json", StandardCharsets.UTF_8);
        FavoriteImportPlan badPlan = service.importFromFile(bad, catalog,
                FavoriteImportOptions.NONE);
        assertEquals(1, badPlan.report().rejected());
        assertEquals(FavoriteCodes.CORRUPT, badPlan.report().code());
        assertEquals(FavoriteMatchStatus.CORRUPT, badPlan.report().items().get(0).matchStatus());
        assertFalse(badPlan.needsWrite());

        Path bom = temp.resolve("bom-favorites.json");
        Files.write(bom, new byte[]{(byte) 0xef, (byte) 0xbb, (byte) 0xbf, '{', '}'});
        assertEquals(FavoriteCodes.CORRUPT, service.importFromFile(bom, catalog,
                FavoriteImportOptions.NONE).report().code());

        FavoriteException missing = assertThrows(FavoriteException.class, () ->
                exchange.readImportFile(temp.resolve("does-not-exist.json")));
        assertEquals(FavoriteCodes.NOT_FOUND, missing.code());
        Path directory = Files.createDirectory(temp.resolve("not-a-file"));
        FavoriteException directoryRead = assertThrows(FavoriteException.class, () ->
                exchange.readImportFile(directory));
        assertEquals(FavoriteCodes.IO, directoryRead.code());

        assertEquals(sizeBefore, repo.list().size());
        assertEquals(revisionBefore, repo.list().revision());
        assertEquals(checksumBefore, repo.store().checksum());
        assertEquals("Circuit A", repo.list().findById("fav-a").orElseThrow().name());

        Path missingParent = temp.resolve("absent-dir").resolve("out.json");
        FavoriteException writeFailure = assertThrows(FavoriteException.class, () ->
                service.exportToFile(List.of("fav-a"), missingParent));
        assertEquals(FavoriteCodes.IO, writeFailure.code());
        assertFalse(Files.exists(missingParent.getParent()));
        FavoriteException directoryTarget = assertThrows(FavoriteException.class, () ->
                service.exportToFile(List.of("fav-a"), directory));
        assertEquals(FavoriteCodes.IO, directoryTarget.code());
        assertTrue(Files.isDirectory(directory));
        try (var listing = Files.list(temp)) {
            assertFalse(listing.anyMatch(path -> path.getFileName().toString().contains(".tmp-")),
                    "failed writes never leave temporary output behind");
        }
    }
}
