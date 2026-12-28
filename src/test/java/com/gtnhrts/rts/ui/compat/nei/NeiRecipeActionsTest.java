package com.gtnhrts.rts.ui.compat.nei;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.ui.SearchItem;
import com.gtnhrts.rts.api.ui.UiCommand;
import com.gtnhrts.rts.api.ui.UiResult;
import com.gtnhrts.rts.ui.commander.CommanderDialogs;
import com.gtnhrts.rts.ui.page.recipe.RecipeActions;
import com.gtnhrts.rts.ui.page.recipe.RecipeFavoritesView;
import com.gtnhrts.rts.ui.page.recipe.RecipePage;
import com.gtnhrts.rts.ui.page.recipe.RecipePreviewView;
import com.gtnhrts.rts.ui.page.recipe.RecipeSearchView;
import com.gtnhrts.rts.ui.page.recipe.RecipeTabs;
import com.gtnhrts.rts.ui.page.recipe.RecipeTreeView;
import com.gtnhrts.rts.ui.page.recipe.RecipeViewState;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

final class NeiRecipeActionsTest {
    private static final class RecordingSink implements DiagnosticSink {
        final List<DiagnosticEvent> events = new ArrayList<>();

        @Override
        public void emit(DiagnosticEvent event) {
            events.add(event);
        }
    }

    private static final class FakeVerifier implements NeiRecipeActions.RecipeVerifier {
        NeiRecipeActions.Verification result = NeiRecipeActions.Verification.verified("");
        boolean throwing;
        int calls;

        @Override
        public NeiRecipeActions.Verification verify(NeiRecipeActions.Selection selection) {
            calls++;
            if (throwing) {
                throw new IllegalStateException("catalog offline");
            }
            return result;
        }
    }

    private static final class Fixture {
        final List<UiCommand> commands = new ArrayList<>();
        final List<String> searched = new ArrayList<>();
        final RecipeViewState state = new RecipeViewState();
        final long[] now = {7L};
        final RecipePage page;
        Function<UiCommand, UiResult> handler = command ->
                new UiResult(command.requestId(), true, "ACCEPTED", "rts.ui.recipe.state.pending",
                        true, "rev2", null);

        Fixture() {
            RecipeActions actions = new RecipeActions(command -> {
                commands.add(command);
                return handler.apply(command);
            }, new RecipeActions.ConfirmSink() {
                @Override
                public String requestConfirm(CommanderDialogs.ConfirmRequest request) {
                    return request.id();
                }

                @Override
                public Optional<CommanderDialogs.ConfirmRequest> takeConfirmed(String dialogId) {
                    return Optional.empty();
                }
            });
            RecipeSearchView searchView = new RecipeSearchView((query, seq, revision) -> {
                searched.add(query);
                return new RecipeSearchView.SearchResult(RecipeSearchView.SourceStatus.READY,
                        List.of(new SearchItem(query, "item", List.of(query), "test", "", "", 1.0d)),
                        false, revision, seq, "");
            });
            RecipeTreeView treeView = new RecipeTreeView(() -> null);
            RecipePreviewView previewView = new RecipePreviewView(planId -> null);
            RecipeFavoritesView favoritesView = new RecipeFavoritesView(
                    () -> new RecipeFavoritesView.Snapshot("fav-0", List.of(), ""));
            page = new RecipePage(state, actions, treeView, searchView, previewView, favoritesView, () -> now[0]);
        }
    }

    private static NeiRecipeActions.Selection selection(long quantity) {
        return new NeiRecipeActions.Selection("handler-1", 0, "recipe-1", "node-1",
                "item:out", "Output", NeiEntry.Kind.ITEM, quantity);
    }

    private static NeiBridge available(RecordingSink sink) {
        return new NeiBridge(() -> NeiBridge.Detection.available("2.8.171-GTNH"), sink);
    }

    @Test
    void absentNeiHidesButtonAndNeverSendsR2CommandOrSearch() {
        Fixture fixture = new Fixture();
        FakeVerifier verifier = new FakeVerifier();
        NeiRecipeActions actions = new NeiRecipeActions(new NeiBridge(() -> NeiBridge.Detection.absent(),
                new RecordingSink()), verifier, fixture.page, () -> fixture.now[0]);

        NeiRecipeActions.RegionButton button = actions.recipeButton(true, selection(1L));
        assertFalse(button.visible(), "no NEI means no button entry at all");
        assertFalse(button.enabled());
        NeiActionResult recipe = actions.onRecipe(selection(1L));
        assertEquals(NeiActionResult.Status.INCOMPATIBLE, recipe.status());
        assertEquals(NeiBridge.CODE_NEI_UNAVAILABLE, recipe.code());
        assertEquals(NeiRecipeActions.MSG_UNAVAILABLE, recipe.messageKey());
        assertFalse(recipe.opened());
        NeiActionResult entry = actions.onEntry(NeiEntry.item("item:ore", "Ore", 1L));
        assertEquals(NeiActionResult.Status.INCOMPATIBLE, entry.status());
        assertEquals(NeiBridge.CODE_NEI_UNAVAILABLE, entry.code());
        assertTrue(fixture.commands.isEmpty());
        assertTrue(fixture.searched.isEmpty());
        assertEquals(RecipeTabs.TREE, fixture.state.activeTab());
        assertEquals(0, verifier.calls, "absent NEI never invokes recipe verification");
    }

    @Test
    void onlyStructurallyValidVerifiedRecipeWithinQuantityReachesP110Select() {
        Fixture fixture = new Fixture();
        FakeVerifier verifier = new FakeVerifier();
        RecordingSink sink = new RecordingSink();
        NeiRecipeActions actions = new NeiRecipeActions(available(sink), verifier, fixture.page,
                () -> fixture.now[0]);

        NeiRecipeActions.Selection valid = selection(3L);
        NeiRecipeActions.RegionButton button = actions.recipeButton(true, valid);
        assertTrue(button.visible());
        assertTrue(button.enabled());
        assertEquals("", button.reasonKey());
        assertFalse(actions.recipeButton(false, valid).visible(), "button hides when NEI recipe page is gone");
        assertFalse(actions.recipeButton(true, null).enabled());
        assertEquals(NeiRecipeActions.MSG_INVALID_SELECTION, actions.recipeButton(true, null).reasonKey());
        assertTrue(actions.recipeButton(true, selection(0L)).visible());
        assertFalse(actions.recipeButton(true, selection(0L)).enabled());
        assertEquals(NeiRecipeActions.MSG_INVALID_QUANTITY, actions.recipeButton(true, selection(0L)).reasonKey());
        int verificationCallsFromButton = verifier.calls;
        assertTrue(verificationCallsFromButton >= 1, "enabled button evaluates verification");

        NeiActionResult zeroQuantity = actions.onRecipe(selection(0L));
        assertEquals(NeiActionResult.Status.INCOMPATIBLE, zeroQuantity.status());
        assertEquals(NeiRecipeActions.CODE_REJECTED, zeroQuantity.code());
        assertEquals(NeiRecipeActions.MSG_INVALID_QUANTITY, zeroQuantity.messageKey());
        NeiActionResult tooMany = actions.onRecipe(selection(NeiRecipeActions.MAX_QUANTITY + 1L));
        assertEquals(NeiRecipeActions.MSG_INVALID_QUANTITY, tooMany.messageKey());
        assertTrue(fixture.commands.isEmpty());
        NeiActionResult invalid = actions.onRecipe(new NeiRecipeActions.Selection("", 0, "r", "n",
                "k", "name", NeiEntry.Kind.ITEM, 1L));
        assertEquals(NeiRecipeActions.MSG_INVALID_SELECTION, invalid.messageKey());
        NeiActionResult invalidKind = actions.onRecipe(new NeiRecipeActions.Selection("h", 0, "r", "n",
                "k", "name", NeiEntry.Kind.QUANTITY, 1L));
        assertEquals(NeiRecipeActions.MSG_INVALID_SELECTION, invalidKind.messageKey());
        assertEquals(verificationCallsFromButton, verifier.calls,
                "structurally invalid selections are rejected before verification");

        verifier.result = NeiRecipeActions.Verification.unverified("not-in-catalog");
        NeiRecipeActions.RegionButton unverifiedButton = actions.recipeButton(true, valid);
        assertTrue(unverifiedButton.visible());
        assertFalse(unverifiedButton.enabled());
        assertEquals(NeiRecipeActions.MSG_UNVERIFIABLE, unverifiedButton.reasonKey());
        NeiActionResult unverified = actions.onRecipe(valid);
        assertEquals(NeiActionResult.Status.INCOMPATIBLE, unverified.status());
        assertEquals("", unverified.code());
        assertEquals(NeiRecipeActions.MSG_UNVERIFIABLE, unverified.messageKey());
        assertTrue(fixture.commands.isEmpty(), "unverifiable NEI recipe must never create a command");

        verifier.throwing = true;
        NeiActionResult verifierFailed = actions.onRecipe(valid);
        assertEquals(NeiActionResult.Status.INCOMPATIBLE, verifierFailed.status());
        assertEquals(NeiRecipeActions.MSG_UNVERIFIABLE, verifierFailed.messageKey());
        assertFalse(sink.events.isEmpty());
        assertEquals("nei.verify", sink.events.get(sink.events.size() - 1).operationId());
        assertTrue(fixture.commands.isEmpty());

        verifier.throwing = false;
        verifier.result = NeiRecipeActions.Verification.verified("node-canonical");
        NeiActionResult opened = actions.onRecipe(valid);
        assertEquals(NeiActionResult.Status.OPENED, opened.status());
        assertEquals("recipe.req.1", opened.requestId());
        assertEquals(1, fixture.commands.size());
        UiCommand command = fixture.commands.get(0);
        assertEquals(RecipeActions.SELECT, command.type());
        assertEquals(CommandOrigin.PLAYER_UI, command.origin());
        assertEquals("node-canonical", command.args().get("nodeKey"), "verifier may resolve the canonical tree node");
        assertEquals("recipe-1", command.args().get("recipeKey"));
        assertEquals(2, command.args().size());
        assertFalse(command.args().containsKey("alternativeKey"));
        assertFalse(command.dryRun());
        assertEquals("", command.confirmToken() == null ? "" : command.confirmToken());
        assertEquals("", fixture.state.selectedNodeKey(), "command acceptance is not optimistic selection");
        assertEquals(0, fixture.searched.size(), "recipe selection never triggers search/order");

        NeiActionResult duplicate = actions.onRecipe(valid);
        assertEquals(NeiActionResult.Status.ERROR, duplicate.status());
        assertEquals(NeiRecipeActions.CODE_PENDING_OR_TIMEOUT, duplicate.code());
        assertEquals(NeiRecipeActions.MSG_PENDING, duplicate.messageKey());
        assertEquals("recipe.req.1", duplicate.requestId());
        assertEquals(1, fixture.commands.size(), "pending recipe intent is never resubmitted");
    }

    @Test
    void selectedEntryOpensR2SearchPrefillOrP110PickAndNeverOrders() {
        Fixture fixture = new Fixture();
        NeiRecipeActions actions = new NeiRecipeActions(available(new RecordingSink()),
                new FakeVerifier(), fixture.page, () -> fixture.now[0]);

        NeiActionResult search = actions.onEntry(NeiEntry.item("item:ore", "Ore", 5L));
        assertEquals(NeiActionResult.Status.OPENED, search.status());
        assertEquals("", search.requestId());
        assertEquals(RecipeTabs.SEARCH, fixture.state.activeTab());
        assertEquals("item:ore", fixture.page.searchView().input().text());
        assertEquals(List.of("item:ore"), fixture.searched, "debounce tick issued the R2 search once");
        assertEquals(1, fixture.page.searchView().items().size());
        assertTrue(fixture.commands.isEmpty(), "opening search never submits order/pick commands by itself");

        Fixture second = new Fixture();
        NeiRecipeActions actions2 = new NeiRecipeActions(available(new RecordingSink()),
                new FakeVerifier(), second.page, () -> second.now[0]);
        NeiEntry withRecipe = new NeiEntry(NeiEntry.Kind.ITEM, "item:ore", "Ore", "recipe-9", 2L);
        NeiActionResult picked = actions2.onEntry(withRecipe);
        assertEquals(NeiActionResult.Status.OPENED, picked.status());
        assertEquals("recipe.req.1", picked.requestId());
        assertEquals(1, second.commands.size());
        UiCommand pick = second.commands.get(0);
        assertEquals(RecipeActions.PICK, pick.type());
        assertEquals("item:ore", pick.args().get("itemKey"));
        assertEquals("recipe-9", pick.args().get("recipeKey"));
        assertEquals(CommandOrigin.PLAYER_UI, pick.origin());
        assertEquals(RecipeTabs.TREE, second.state.activeTab());
        assertTrue(second.searched.isEmpty());

        Fixture third = new Fixture();
        NeiRecipeActions actions3 = new NeiRecipeActions(available(new RecordingSink()),
                new FakeVerifier(), third.page, () -> third.now[0]);
        NeiActionResult fluid = actions3.onEntry(new NeiEntry(NeiEntry.Kind.FLUID, "fluid:steam", "Steam",
                "recipe-ignored", 1000L));
        assertEquals(NeiActionResult.Status.OPENED, fluid.status());
        assertEquals(RecipeTabs.SEARCH, third.state.activeTab());
        assertEquals(List.of("fluid:steam"), third.searched);
        assertTrue(third.commands.isEmpty());
    }

    @Test
    void invalidEntryOrQuantityIsRejectedAndCommandFailureIsReportedNotRetried() {
        Fixture fixture = new Fixture();
        NeiRecipeActions actions = new NeiRecipeActions(available(new RecordingSink()),
                new FakeVerifier(), fixture.page, () -> fixture.now[0]);
        NeiActionResult nullEntry = actions.onEntry(null);
        assertEquals(NeiRecipeActions.MSG_INVALID_ENTRY, nullEntry.messageKey());
        NeiActionResult recipeEntry = actions.onEntry(NeiEntry.recipe("recipe:x", "X"));
        assertEquals(NeiRecipeActions.MSG_INVALID_ENTRY, recipeEntry.messageKey());
        NeiActionResult huge = actions.onEntry(new NeiEntry(NeiEntry.Kind.ITEM, "item:ore", "Ore", "",
                NeiRecipeActions.MAX_QUANTITY + 1L));
        assertEquals(NeiRecipeActions.MSG_INVALID_QUANTITY, huge.messageKey());
        assertEquals(NeiRecipeActions.CODE_REJECTED, huge.code());
        assertTrue(fixture.commands.isEmpty());
        assertTrue(fixture.searched.isEmpty());
        assertEquals(RecipeTabs.TREE, fixture.state.activeTab());

        fixture.handler = command -> {
            throw new IllegalStateException("transport lost");
        };
        NeiActionResult uncertain = actions.onEntry(new NeiEntry(NeiEntry.Kind.ITEM, "item:ore", "Ore",
                "recipe-1", 1L));
        assertEquals(NeiActionResult.Status.ERROR, uncertain.status());
        assertEquals(NeiRecipeActions.CODE_PENDING_OR_TIMEOUT, uncertain.code());
        assertEquals(NeiRecipeActions.MSG_PENDING, uncertain.messageKey());
        assertEquals("recipe.req.1", uncertain.requestId());
        assertEquals(1, fixture.commands.size(), "thrown submission is recorded once and never replayed");
        NeiActionResult retry = actions.onEntry(new NeiEntry(NeiEntry.Kind.ITEM, "item:ore", "Ore",
                "recipe-1", 1L));
        assertEquals(NeiActionResult.Status.ERROR, retry.status());
        assertEquals(1, fixture.commands.size(), "pending intent blocks another attempt until readback revision");

        Fixture rejectedFixture = new Fixture();
        rejectedFixture.handler = command -> new UiResult(command.requestId(), false, "RTS-UI-003",
                "rts.ui.recipe.state.rejected", false, "", null);
        NeiRecipeActions rejecting = new NeiRecipeActions(available(new RecordingSink()),
                new FakeVerifier(), rejectedFixture.page, () -> rejectedFixture.now[0]);
        NeiActionResult rejected = rejecting.onRecipe(selection(1L));
        assertEquals(NeiActionResult.Status.ERROR, rejected.status());
        assertEquals("RTS-UI-003", rejected.code());
        assertEquals(NeiRecipeActions.MSG_REJECTED, rejected.messageKey());
        assertEquals(1, rejectedFixture.commands.size(), "definitive rejection is not auto-retried");
    }

    @Test
    void favoriteSinkOnlySendsP110FavoriteCommandAndReportsAcceptanceOrRejection() {
        Fixture fixture = new Fixture();
        NeiRecipeActions actions = new NeiRecipeActions(available(new RecordingSink()),
                new FakeVerifier(), fixture.page, () -> fixture.now[0]);
        NeiFavorites.ImportSink sink = actions.favoriteImportSink();
        assertTrue(sink.add(NeiEntry.item("item:new", "New", 1L)));
        assertEquals(1, fixture.commands.size());
        UiCommand add = fixture.commands.get(0);
        assertEquals(RecipeActions.FAVORITE, add.type());
        assertEquals("add", add.args().get("action"));
        assertEquals("item", add.args().get("targetKind"));
        assertEquals("item:new", add.args().get("targetKey"));
        assertEquals(CommandOrigin.PLAYER_UI, add.origin());

        fixture.handler = command -> new UiResult(command.requestId(), false, "RTS-UI-003",
                "rts.ui.recipe.state.rejected", false, "", null);
        assertFalse(sink.add(NeiEntry.fluid("fluid:steam", "Steam", 1000L)),
                "rejected favorite command must not be reported as accepted");
        assertEquals(2, fixture.commands.size());
        assertEquals("fluid", fixture.commands.get(1).args().get("targetKind"));
        assertEquals("fluid:steam", fixture.commands.get(1).args().get("targetKey"));
        assertEquals(2, fixture.commands.size(), "rejected favorite add is not retried automatically");
    }
}
