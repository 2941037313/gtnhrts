package com.gtnhrts.rts.ui.compat.nei;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class NeiFavoritesTest {
    @Test
    void missingOrUnreadableNeiNeverTouchesR2FavoritesAndReportsExplicitStatus() {
        NeiEntry r2Favorite = NeiEntry.item("item:a", "A", 1L);
        AtomicInteger sinkCalls = new AtomicInteger();
        NeiFavorites unavailable = new NeiFavorites(() -> NeiFavorites.Snapshot.unavailable("no-nei"));
        NeiFavorites.ImportPlan plan = unavailable.plan(List.of(r2Favorite));
        assertEquals(NeiFavorites.SourceStatus.UNAVAILABLE, plan.sourceStatus());
        assertEquals("no-nei", plan.detailCode());
        assertTrue(plan.additions().isEmpty());
        assertFalse(plan.hasAdditions());
        NeiFavorites.ApplyResult result = unavailable.apply(plan, entry -> {
            sinkCalls.incrementAndGet();
            return true;
        });
        assertEquals(NeiFavorites.ApplyStatus.UNAVAILABLE, result.status());
        assertEquals(0, sinkCalls.get());

        NeiFavorites throwing = new NeiFavorites(() -> {
            throw new IllegalStateException("broken");
        });
        assertEquals(NeiFavorites.SourceStatus.UNREADABLE, throwing.read().status());
        assertEquals("read-failed", throwing.read().detailCode());
        assertEquals(NeiFavorites.SourceStatus.UNREADABLE, throwing.plan(List.of(r2Favorite)).sourceStatus());
        assertEquals(NeiFavorites.ApplyStatus.UNREADABLE, throwing.apply(throwing.plan(List.of(r2Favorite)), null).status());

        NeiFavorites nullPort = new NeiFavorites(() -> null);
        assertEquals("null-snapshot", nullPort.read().detailCode());
        assertFalse(nullPort.read().readable());
    }

    @Test
    void importPlanAddsOnlyAbsentKeysAndReportsConflictsDuplicatesAndInvalidEntries() {
        NeiEntry itemA = NeiEntry.item("item:a", "A", 1L);
        NeiEntry r2B = new NeiEntry(NeiEntry.Kind.ITEM, "item:b", "R2 B", "r2-recipe", 1L);
        NeiEntry neiB = new NeiEntry(NeiEntry.Kind.ITEM, "item:b", "NEI B", "nei-recipe", 1L);
        NeiEntry itemC = NeiEntry.item("item:c", "C", 3L);
        NeiEntry quantity = new NeiEntry(NeiEntry.Kind.QUANTITY, "item:q", "Q", "", 2L);
        NeiEntry dup1 = NeiEntry.item("item:d", "D", 1L);
        NeiEntry dup2 = NeiEntry.item("item:d", "D", 1L);
        NeiFavorites.Snapshot snapshot = new NeiFavorites.Snapshot(NeiFavorites.SourceStatus.READY, "nei-r1",
                List.of(itemA, neiB, itemA, itemC, quantity, dup1, dup2), "");
        NeiFavorites favorites = new NeiFavorites(() -> snapshot);

        NeiFavorites.ImportPlan plan = favorites.plan(List.of(itemA, r2B));
        assertEquals(NeiFavorites.SourceStatus.READY, plan.sourceStatus());
        assertEquals("nei-r1", plan.revision());
        assertEquals(List.of(itemC, dup1), plan.additions(),
                "only absent, valid keys are added, duplicate key is kept once and order is preserved");
        assertEquals(List.of(itemA), plan.alreadyPresent());
        assertEquals(1, plan.conflicts().size());
        assertEquals("item:b", plan.conflicts().get(0).key());
        assertEquals("item|r2-recipe", plan.conflicts().get(0).r2Value());
        assertEquals("item|nei-recipe", plan.conflicts().get(0).neiValue());
        assertEquals(List.of("item:a", "item:q", "item:d"), plan.skipped());
        assertTrue(plan.additions().stream().noneMatch(e -> e.key().equals("item:a") || e.key().equals("item:b")),
                "existing R2 keys and conflicts are never proposed for overwrite");
    }

    @Test
    void duplicateNeiKeysWithDifferentSignaturesConflictAndAreNotAddedTwice() {
        NeiEntry firstFluid = NeiEntry.fluid("fluid:x", "X fluid", 1000L);
        NeiEntry secondFluid = NeiEntry.fluid("fluid:x", "X fluid", 2000L);
        NeiEntry differentRecipe = new NeiEntry(NeiEntry.Kind.FLUID, "fluid:x", "X", "other-recipe", 1000L);
        NeiFavorites favorites = new NeiFavorites(() -> new NeiFavorites.Snapshot(
                NeiFavorites.SourceStatus.READY, "r", List.of(firstFluid, secondFluid, differentRecipe), ""));
        NeiFavorites.ImportPlan plan = favorites.plan(List.of());
        assertEquals(List.of(firstFluid), plan.additions());
        assertEquals(1, plan.conflicts().size());
        assertEquals("fluid:x", plan.conflicts().get(0).key());
        assertEquals("fluid|", plan.conflicts().get(0).r2Value());
        assertEquals("fluid|other-recipe", plan.conflicts().get(0).neiValue());
        assertEquals(1, plan.skipped().size(), "same signature duplicate is skipped, not added twice");
    }

    @Test
    void applyAddsEachPlannedKeyOnceAndNeverRetriesRejectedOrThrowingSink() {
        NeiEntry c = NeiEntry.item("item:c", "C", 1L);
        NeiEntry d = NeiEntry.item("item:d", "D", 1L);
        NeiFavorites favorites = new NeiFavorites(() -> new NeiFavorites.Snapshot(
                NeiFavorites.SourceStatus.READY, "r", List.of(c, d), ""));
        NeiFavorites.ImportPlan plan = favorites.plan(List.of());
        assertEquals(2, plan.additions().size());
        List<String> calls = new ArrayList<>();
        NeiFavorites.ApplyResult ok = favorites.apply(plan, entry -> {
            calls.add(entry.key());
            return true;
        });
        assertEquals(NeiFavorites.ApplyStatus.IMPORTED, ok.status());
        assertTrue(ok.complete());
        assertEquals(List.of("item:c", "item:d"), ok.acceptedKeys());
        assertEquals(List.of("item:c", "item:d"), calls, "each planned entry submitted exactly once");

        List<String> rejectedCalls = new ArrayList<>();
        NeiFavorites.ApplyResult rejected = favorites.apply(plan, entry -> {
            rejectedCalls.add(entry.key());
            if (entry.key().equals("item:d")) {
                throw new IllegalStateException("transport lost");
            }
            return true;
        });
        assertEquals(NeiFavorites.ApplyStatus.REJECTED, rejected.status());
        assertFalse(rejected.complete());
        assertEquals(List.of("item:c"), rejected.acceptedKeys());
        assertEquals(List.of("item:d"), rejected.rejectedKeys());
        assertEquals(List.of("item:c", "item:d"), rejectedCalls, "no retry after a failure");

        NeiFavorites.ApplyResult falseReply = favorites.apply(plan, entry -> false);
        assertEquals(NeiFavorites.ApplyStatus.REJECTED, falseReply.status());
        assertEquals(2, falseReply.rejectedKeys().size());

        NeiFavorites.ImportPlan empty = new NeiFavorites(() -> new NeiFavorites.Snapshot(
                NeiFavorites.SourceStatus.READY, "r", List.of(c), "")).plan(List.of(c));
        assertEquals(NeiFavorites.ApplyStatus.NOTHING_TO_IMPORT, favorites.apply(empty, null).status());
        assertEquals(NeiFavorites.ApplyStatus.REJECTED, favorites.apply(null, null).status());
    }

    @Test
    void exportUsesOnlyAWritableNeiApiAndNeverClaimsPartialSuccessAsComplete() {
        NeiEntry a = NeiEntry.item("item:a", "A", 1L);
        NeiEntry c = NeiEntry.item("item:c", "C", 1L);
        NeiFavorites favorites = new NeiFavorites(() -> NeiFavorites.Snapshot.unavailable("x"));
        List<String> seen = new ArrayList<>();
        NeiFavorites.ExportPort readOnly = new NeiFavorites.ExportPort() {
            @Override public boolean writable() {
                return false;
            }

            @Override public boolean add(NeiEntry entry) {
                seen.add(entry.key());
                return true;
            }
        };
        assertEquals(NeiFavorites.ExportStatus.UNSUPPORTED, favorites.export(List.of(a), readOnly).status());
        assertTrue(seen.isEmpty());
        assertEquals(NeiFavorites.ExportStatus.UNSUPPORTED, favorites.export(List.of(a), null).status());
        assertEquals(NeiFavorites.ExportStatus.EMPTY, favorites.export(List.of(), readOnly).status());

        NeiFavorites.ExportPort partial = new NeiFavorites.ExportPort() {
            @Override public boolean writable() {
                return true;
            }

            @Override public boolean add(NeiEntry entry) {
                seen.add(entry.key());
                return !entry.key().equals("item:a");
            }
        };
        NeiFavorites.ExportResult partialResult = favorites.export(List.of(a, c), partial);
        assertEquals(NeiFavorites.ExportStatus.PARTIAL, partialResult.status());
        assertEquals(List.of("item:c"), partialResult.exportedKeys());
        assertEquals(List.of("item:a"), partialResult.rejectedKeys());
        assertEquals(List.of("item:a", "item:c"), seen, "one explicit attempt per selected entry, no retry");

        NeiFavorites.ExportPort all = new NeiFavorites.ExportPort() {
            @Override public boolean writable() {
                return true;
            }

            @Override public boolean add(NeiEntry entry) {
                return true;
            }
        };
        NeiFavorites.ExportResult allResult = favorites.export(List.of(a, c), all);
        assertEquals(NeiFavorites.ExportStatus.EXPORTED, allResult.status());
        assertEquals(2, allResult.exportedKeys().size());
        NeiFavorites.ExportPort throwing = new NeiFavorites.ExportPort() {
            @Override public boolean writable() {
                return true;
            }

            @Override public boolean add(NeiEntry entry) {
                throw new IllegalStateException("api failed");
            }
        };
        assertEquals(NeiFavorites.ExportStatus.REJECTED, favorites.export(List.of(a), throwing).status());
    }
}
