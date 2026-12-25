package com.gtnhrts.rts.automation.recipe.favorite;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteEntry;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteException;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteSelectionMode;
import com.gtnhrts.rts.core.scope.DataRoot;
import com.gtnhrts.rts.core.scope.ScopePaths;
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

class FavoriteRepositoryPersistenceTest {

    private static final UUID PLAYER = UUID.fromString("12345678-1234-5678-9abc-def012345678");

    private static final class Env {
        final Path game;
        final DataRoot root;
        final List<DiagnosticEvent> events = new ArrayList<>();
        final DiagnosticSink sink = events::add;
        final KindRegistry kinds = new KindRegistry();
        final McTestClock clock = new McTestClock(Instant.parse("2026-12-25T12:00:00Z").toEpochMilli());
        int nextStore = 1;

        Env(Path game) {
            this.game = game;
            this.root = DataRoot.of(game);
            FavoriteStore.registerKind(kinds);
        }

        DataStoreImpl store() {
            return new DataStoreImpl(root, kinds, new NioStoreFileOps(), clock, sink,
                    "p077-session-" + nextStore++);
        }

        FavoriteRepository repository(ScopeId scope) {
            return new FavoriteRepository(store(), scope, sink);
        }
    }

    @Test
    void globalAndPlayerScopesPersistReopenAndStayIsolated(@TempDir Path temp) {
        Env env = new Env(temp.resolve("game"));
        ScopeId global = ScopeId.global();
        ScopeId player = ScopeId.solo("My World").player(PLAYER);
        FavoriteRepository globalRepo = env.repository(global);
        assertTrue(globalRepo.load().isEmpty());
        assertEquals(FavoriteStore.State.READY, globalRepo.state());

        FavoriteEntry draftA = FavoriteAutomationFixtures.entry("fav-a", "Circuit A",
                FavoriteAutomationFixtures.recipeA(), FavoriteSelectionMode.PINNED);
        FavoriteEntry draftWire = FavoriteAutomationFixtures.entry("fav-wire", "Wire A",
                FavoriteAutomationFixtures.recipeWire(), FavoriteSelectionMode.PREFERRED);
        FavoriteEntry addedA = globalRepo.add(draftA);
        assertEquals("global", addedA.ownerScope());
        FavoriteEntry addedWire = globalRepo.add(draftWire);
        assertEquals("global", addedWire.ownerScope());
        assertEquals(2, globalRepo.list().size());
        assertEquals(2L, globalRepo.list().revision());

        FavoriteEntry duplicate = globalRepo.add(draftA);
        assertEquals(addedA, duplicate);
        assertEquals(2, globalRepo.list().size(), "identical same-name favorite is deduplicated");
        assertEquals(2L, globalRepo.list().revision());

        FavoriteRepository playerRepo = env.repository(player);
        assertTrue(playerRepo.load().isEmpty());
        FavoriteEntry draftB = FavoriteAutomationFixtures.entry("fav-b", "Player circuit B",
                FavoriteAutomationFixtures.recipeB(), FavoriteSelectionMode.PINNED);
        FavoriteEntry addedB = playerRepo.add(draftB);
        String playerOwner = ScopeKey.of(player).value();
        assertEquals(playerOwner, addedB.ownerScope());
        assertTrue(playerOwner.contains("/players/" + PLAYER));
        assertEquals(1, playerRepo.list().size());
        assertEquals(2, globalRepo.list().size(), "player add cannot mutate global list");

        FavoriteRepository reopenedGlobal = env.repository(global);
        assertEquals(2, reopenedGlobal.load().size());
        assertEquals("Circuit A", reopenedGlobal.list().findById("fav-a").orElseThrow().name());
        assertEquals("Wire A", reopenedGlobal.list().findById("fav-wire").orElseThrow().name());
        assertTrue(reopenedGlobal.list().findById("fav-b").isEmpty());

        FavoriteRepository reopenedPlayer = env.repository(player);
        assertEquals(1, reopenedPlayer.load().size());
        FavoriteEntry playerEntry = reopenedPlayer.list().findById("fav-b").orElseThrow();
        assertEquals(playerOwner, playerEntry.ownerScope());
        assertEquals("Player circuit B", playerEntry.name());
        assertTrue(reopenedPlayer.list().findById("fav-a").isEmpty());

        assertTrue(reopenedGlobal.remove("fav-a"));
        assertFalse(reopenedGlobal.remove("missing"));
        assertEquals(1, reopenedGlobal.list().size());
        assertEquals(3L, reopenedGlobal.list().revision());
        FavoriteRepository afterDelete = env.repository(global);
        assertEquals(1, afterDelete.load().size());
        assertTrue(afterDelete.list().findById("fav-a").isEmpty());
        assertEquals(1, env.repository(player).load().size(), "global delete leaves player data alone");
    }

    @Test
    void localAddKeepsSameNameAndSameIdConflictsWithSuffixes(@TempDir Path temp) {
        Env env = new Env(temp.resolve("game"));
        FavoriteRepository repo = env.repository(ScopeId.global());
        assertTrue(repo.load().isEmpty());
        FavoriteEntry draftA = FavoriteAutomationFixtures.entry("fav-a", "Best circuit",
                FavoriteAutomationFixtures.recipeA(), FavoriteSelectionMode.PINNED);
        FavoriteEntry first = repo.add(draftA);
        assertEquals(draftA, first);
        FavoriteEntry conflicting = FavoriteAutomationFixtures.entry("fav-a", "Best circuit",
                FavoriteAutomationFixtures.recipeB(), FavoriteSelectionMode.PINNED);
        FavoriteEntry second = repo.add(conflicting);
        assertEquals("fav-a-2", second.id());
        assertEquals("Best circuit (2)", second.name());
        assertEquals(FavoriteAutomationFixtures.recipeB().id(), second.recipeId());
        assertEquals(2, repo.list().size());
        assertEquals("Best circuit", repo.list().findById("fav-a").orElseThrow().name());
        assertEquals("Best circuit (2)", repo.list().findById("fav-a-2").orElseThrow().name());
    }

    @Test
    void twoWritersUseP009CasAndStaleRepositoryMustReloadBeforeRetry(@TempDir Path temp) {
        Env env = new Env(temp.resolve("game"));
        FavoriteRepository first = env.repository(ScopeId.global());
        FavoriteRepository second = env.repository(ScopeId.global());
        assertTrue(first.load().isEmpty());
        assertTrue(second.load().isEmpty());
        FavoriteEntry winner = first.add(FavoriteAutomationFixtures.entry("fav-first", "First",
                FavoriteAutomationFixtures.recipeA(), FavoriteSelectionMode.PINNED));
        assertEquals("fav-first", winner.id());
        FavoriteException conflict = assertThrows(FavoriteException.class, () ->
                second.add(FavoriteAutomationFixtures.entry("fav-second", "Second",
                        FavoriteAutomationFixtures.recipeWire(), FavoriteSelectionMode.MANUAL)));
        assertEquals("RTS-FAV-006", conflict.code());
        assertEquals(1, first.list().size());
        assertTrue(second.list().isEmpty(), "stale in-memory state is unchanged after conflict");
        assertEquals(1, env.repository(ScopeId.global()).load().size());

        FavoriteRepository retried = env.repository(ScopeId.global());
        assertEquals(1, retried.load().size());
        retried.add(FavoriteAutomationFixtures.entry("fav-second", "Second",
                FavoriteAutomationFixtures.recipeWire(), FavoriteSelectionMode.MANUAL));
        assertEquals(2, retried.list().size());
        assertEquals(2, env.repository(ScopeId.global()).load().size());
    }

    @Test
    void explicitRollbackRestoresPreviousSavedVersionAndKeepsCurrentQuarantined(@TempDir Path temp) {
        Env env = new Env(temp.resolve("game"));
        FavoriteRepository repo = env.repository(ScopeId.global());
        assertTrue(repo.load().isEmpty());
        repo.add(FavoriteAutomationFixtures.entry("fav-a", "Circuit A",
                FavoriteAutomationFixtures.recipeA(), FavoriteSelectionMode.PINNED));
        env.clock.advanceMillis(1000L);
        repo.add(FavoriteAutomationFixtures.entry("fav-wire", "Wire A",
                FavoriteAutomationFixtures.recipeWire(), FavoriteSelectionMode.PREFERRED));
        env.clock.advanceMillis(1000L);
        FavoriteEntry third = repo.add(FavoriteAutomationFixtures.entry("fav-steam", "Steam A",
                FavoriteAutomationFixtures.recipeFluid(), FavoriteSelectionMode.MANUAL));
        assertEquals(3, repo.list().size());
        assertEquals(3L, repo.list().revision());
        assertEquals("steam", third.selection().recipe().outputs().get(0).fluid().fluidName());
        assertFalse(repo.backups().isEmpty());

        assertTrue(repo.rollbackLastBackup(), "P009 explicit restore should reload the previous list");
        assertEquals(FavoriteStore.State.READY, repo.state());
        assertEquals(2, repo.list().size());
        assertEquals(2L, repo.list().revision());
        assertFalse(repo.list().findById("fav-steam").isPresent());
        assertTrue(repo.list().findById("fav-a").isPresent());
        assertTrue(repo.list().findById("fav-wire").isPresent());

        FavoriteRepository reopened = env.repository(ScopeId.global());
        assertEquals(2, reopened.load().size());
        assertFalse(reopened.list().findById("fav-steam").isPresent());
        Path quarantine = env.root.directory().resolve("quarantine");
        assertTrue(Files.isDirectory(quarantine), "the displaced newer version is kept in quarantine");
    }

    @Test
    void corruptOrTooNewFileBecomesReadOnlyAndOriginalBytesAreNeverOverwritten(@TempDir Path temp)
            throws Exception {
        Env env = new Env(temp.resolve("game-corrupt"));
        FavoriteRepository repo = env.repository(ScopeId.global());
        assertTrue(repo.load().isEmpty());
        repo.add(FavoriteAutomationFixtures.entry("fav-a", "Circuit A",
                FavoriteAutomationFixtures.recipeA(), FavoriteSelectionMode.PINNED));
        Path file = ScopePaths.data(env.root, FavoriteStore.key(ScopeId.global()),
                FavoriteStore.kindSpec());
        assertTrue(Files.isRegularFile(file));
        byte[] corrupt = "{definitely not an envelope".getBytes(StandardCharsets.UTF_8);
        Files.write(file, corrupt);

        FavoriteRepository corruptRepo = env.repository(ScopeId.global());
        assertTrue(corruptRepo.load().isEmpty());
        assertEquals(FavoriteStore.State.READ_ONLY, corruptRepo.state());
        assertEquals("RTS-FAV-007", corruptRepo.lastCode());
        assertEquals("RTS-DATA-001", corruptRepo.underlyingCode());
        assertTrue(java.util.Arrays.equals(corrupt, Files.readAllBytes(file)),
                "corrupt original bytes stay in place");
        FavoriteException refused = assertThrows(FavoriteException.class, () ->
                corruptRepo.add(FavoriteAutomationFixtures.entry("fav-b", "B",
                        FavoriteAutomationFixtures.recipeB(), FavoriteSelectionMode.PINNED)));
        assertEquals("RTS-FAV-007", refused.code());
        assertTrue(java.util.Arrays.equals(corrupt, Files.readAllBytes(file)));
        Path quarantine = env.root.directory().resolve("quarantine");
        assertTrue(Files.isDirectory(quarantine));
        try (var walk = Files.walk(quarantine)) {
            assertTrue(walk.anyMatch(Files::isRegularFile), "P009 keeps a quarantine copy");
        } catch (java.io.IOException failure) {
            throw new AssertionError(failure);
        }

        Env envFuture = new Env(temp.resolve("game-future"));
        FavoriteRepository futureRepo = envFuture.repository(ScopeId.global());
        assertTrue(futureRepo.load().isEmpty());
        futureRepo.add(FavoriteAutomationFixtures.entry("fav-a", "Circuit A",
                FavoriteAutomationFixtures.recipeA(), FavoriteSelectionMode.PINNED));
        Path futureFile = ScopePaths.data(envFuture.root, FavoriteStore.key(ScopeId.global()),
                FavoriteStore.kindSpec());
        String envelope = Files.readString(futureFile, StandardCharsets.UTF_8);
        String tooNew = envelope.replaceFirst("\"dataVersion\":1", "\"dataVersion\":2");
        assertFalse(envelope.equals(tooNew));
        byte[] tooNewBytes = tooNew.getBytes(StandardCharsets.UTF_8);
        Files.write(futureFile, tooNewBytes);
        FavoriteRepository futureReader = envFuture.repository(ScopeId.global());
        assertTrue(futureReader.load().isEmpty());
        assertEquals(FavoriteStore.State.READ_ONLY, futureReader.state());
        assertEquals("RTS-FAV-007", futureReader.lastCode());
        assertEquals("RTS-DATA-002", futureReader.underlyingCode());
        assertTrue(java.util.Arrays.equals(tooNewBytes, Files.readAllBytes(futureFile)),
                "too-new original bytes stay in place");
        assertTrue(envFuture.events.stream().anyMatch(event -> "RTS-FAV-007".equals(event.reasonCode())),
                "stable diagnostic code is emitted");
        for (DiagnosticEvent event : env.events) {
            if ("automation.recipe.favorite".equals(event.moduleId())) {
                assertFalse(event.fields().values().stream().anyMatch(value ->
                        value.contains("Circuit A") || value.contains("fav-a")),
                        "P077 diagnostics never contain favorite names or ids");
            }
        }
    }
}
