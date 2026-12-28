package com.gtnhrts.rts.ui.page.recipe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.ui.UiResult;
import java.util.List;
import org.junit.jupiter.api.Test;

final class RecipeFavoritesTest {
    @Test
    void favoritesAreReadOnlyCommandsWithoutOptimisticMutationAndPendingBlocksDuplicates() {
        RecipeTestFixture f = new RecipeTestFixture();
        assertEquals(RecipeFavoritesView.LoadState.EMPTY, f.favoritesView.refresh());
        assertTrue(f.favoritesView.items().isEmpty());
        assertEquals(0, f.commands.size());
        RecipeActions.Outcome add = f.actions.favorite(f.state, true, "ITEM", "gt:ore");
        assertTrue(add.submitted());
        assertTrue(add.awaitingVerification());
        assertEquals(1, f.commands.size());
        var command = f.commands.get(0);
        assertEquals(RecipeActions.FAVORITE, command.type());
        assertEquals(com.gtnhrts.rts.api.core.CommandOrigin.PLAYER_UI, command.origin());
        assertEquals("add", command.args().get("action"));
        assertEquals("ITEM", command.args().get("targetKind"));
        assertEquals("gt:ore", command.args().get("targetKey"));
        assertEquals(3, command.args().size());
        assertFalse(command.dryRun());
        assertEquals("", command.confirmToken() == null ? "" : command.confirmToken());
        assertTrue(f.favoritesView.items().isEmpty(), "ok/pending never optimistically inserts a favorite");
        assertEquals(0, f.favoritesView.visibleItems(f.state).size());
        RecipeActions.Outcome duplicate = f.actions.favorite(f.state, true, "ITEM", "gt:ore");
        assertFalse(duplicate.submitted());
        assertEquals(RecipeActions.CODE_PENDING_OR_TIMEOUT, duplicate.code());
        assertEquals(1, f.commands.size());

        f.favoriteSnapshot = new RecipeFavoritesView.Snapshot("fav2", List.of(
                new RecipeFavoritesView.Item("fav1", "Iron ore", "gt:ore", "recipe-iron", "PINNED",
                        List.of("ore"), true, false)), "");
        f.actions.observeRevision(f.state, "fav2");
        assertEquals(RecipeFavoritesView.LoadState.READY, f.favoritesView.refresh());
        assertEquals(List.of("fav1"), f.favoritesView.items().stream().map(RecipeFavoritesView.Item::id).toList());
        RecipeActions.Outcome remove = f.actions.favorite(f.state, false, "ITEM", "gt:ore");
        assertTrue(remove.submitted());
        assertEquals(2, f.commands.size());
        assertEquals("remove", f.commands.get(1).args().get("action"));
        assertFalse(f.commands.get(1).requestId().equals(f.commands.get(0).requestId()));
        assertEquals(1, f.favoritesView.items().size(), "remove accepted is not optimistic disappearance");
        f.actions.observeRevision(f.state, "fav3");
        f.favoriteSnapshot = new RecipeFavoritesView.Snapshot("fav3", List.of(), "");
        assertEquals(RecipeFavoritesView.LoadState.EMPTY, f.favoritesView.refresh());
        assertTrue(f.favoritesView.items().isEmpty());
    }

    @Test
    void rejectedFavoriteKeepsReadbackAndSourceFailureNeverTurnsIntoEmpty() {
        RecipeTestFixture f = new RecipeTestFixture();
        f.favoriteSnapshot = new RecipeFavoritesView.Snapshot("fav1", List.of(
                new RecipeFavoritesView.Item("fav1", "Iron ore", "gt:ore", "recipe-iron", "MANUAL",
                        List.of("ore"), false, false)), "");
        assertEquals(RecipeFavoritesView.LoadState.READY, f.favoritesView.refresh());
        f.commandHandler = cmd -> new UiResult(cmd.requestId(), false, "RTS-UI-003", "rts.ui.recipe.state.outcomeUnknown",
                false, "fav1", null);
        RecipeActions.Outcome rejected = f.actions.favorite(f.state, false, "ITEM", "gt:ore");
        assertFalse(rejected.submitted());
        assertEquals(RecipeActions.CODE_REJECTED, rejected.code());
        assertFalse(f.actions.isPending("favorite|remove|ITEM|gt:ore"), "definitive rejection releases guard");
        assertEquals(1, f.favoritesView.items().size());
        f.favoriteSnapshot = new RecipeFavoritesView.Snapshot("fav1", List.of(), "RTS-UI-010");
        assertEquals(RecipeFavoritesView.LoadState.UNAVAILABLE, f.favoritesView.refresh());
        assertTrue(f.favoritesView.stale());
        assertEquals("RTS-UI-010", f.favoritesView.errorCode());
        assertEquals(List.of("fav1"), f.favoritesView.items().stream().map(RecipeFavoritesView.Item::id).toList(),
                "read failure retains previously confirmed items and never becomes EMPTY");
        RecipeFavoritesView throwing = new RecipeFavoritesView(() -> {
            throw new IllegalStateException("source unavailable");
        });
        assertEquals(RecipeFavoritesView.LoadState.IDLE, throwing.refresh(),
                "initial failure is unavailable/idle, never EMPTY");
        assertTrue(throwing.items().isEmpty());
    }

    @Test
    void favoriteSelectionAndReadOnlySourceDoNotIssueWritesAndSelectionSurvivesRefresh() {
        RecipeTestFixture f = new RecipeTestFixture();
        RecipeFavoritesView.Item pin = new RecipeFavoritesView.Item("fav1", "Native", "gt:native", "r1", "PINNED",
                List.of("native"), true, false);
        RecipeFavoritesView.Item other = new RecipeFavoritesView.Item("fav2", "Other", "gt:other", "r2", "MANUAL",
                List.of(), true, false);
        f.favoriteSnapshot = new RecipeFavoritesView.Snapshot("fav1", List.of(pin, other), "");
        f.favoritesView.refresh();
        f.state.setFavoriteSelected("fav2");
        List<RecipeFavoritesView.Item> visible = f.favoritesView.visibleItems(f.state);
        assertFalse(visible.get(0).selected());
        assertTrue(visible.get(1).selected());
        assertTrue(visible.get(1).sourceReadOnly());
        assertEquals(f.favoriteSnapshot.items(), RecipeFavoritesViewProbe.originals(f));
        assertEquals(0, f.commands.size(), "selection/readback never writes or sends a command");
        f.favoritesView.refresh();
        assertEquals("fav2", f.state.favoriteSelected());
        assertEquals(RecipeFavoritesView.LoadState.READY, f.favoritesView.state());
    }

    private static final class RecipeFavoritesViewProbe {
        static List<RecipeFavoritesView.Item> originals(RecipeTestFixture f) {
            return f.favoriteSnapshot.items();
        }
    }
}
