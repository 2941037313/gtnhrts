package com.gtnhrts.rts.ui.page.recipe;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.api.ui.UiInputReply;
import com.gtnhrts.rts.ui.core.runtime.InputConsumer;
import com.gtnhrts.rts.ui.core.runtime.InputRouter;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Handles PAGE-owned input only. Never global keys, mouse capture, NEI or IME lifetime. Composing
 * Enter commits preedit but does not query/select; the next plain Enter triggers once.
 */
public final class RecipeInputConsumer implements InputConsumer {
    private final RecipeViewState state;
    private final RecipeTreeView tree;
    private final RecipeSearchView search;
    private final RecipeActions actions;
    private final LongSupplier tick;

    public RecipeInputConsumer(RecipeViewState state, RecipeTreeView tree, RecipeSearchView search,
            RecipeActions actions) {
        this(state, tree, search, actions, state == null ? () -> 0L : state::lastTick);
    }

    public RecipeInputConsumer(RecipeViewState state, RecipeTreeView tree, RecipeSearchView search,
            RecipeActions actions, LongSupplier tick) {
        this.state = Objects.requireNonNull(state, "state");
        this.tree = Objects.requireNonNull(tree, "tree");
        this.search = Objects.requireNonNull(search, "search");
        this.actions = Objects.requireNonNull(actions, "actions");
        this.tick = Objects.requireNonNull(tick, "tick");
    }

    private UiInputReply reply(boolean handled, boolean stop, boolean requestTextFocus) {
        return new UiInputReply(handled, InputOwner.PAGE, stop && handled, handled, false, false,
                handled && requestTextFocus);
    }

    @Override
    public UiInputReply handle(InputOwner owner, UiInputEvent event, InputRouter.Context context) {
        if (owner != InputOwner.PAGE || event == null) return reply(false, false, false);
        long now = Math.max(0L, tick.getAsLong());
        UiInputKind kind = event.kind();
        if (state.activeTab() == RecipeTabs.SEARCH) state.setQueryDraft(search.input().text(), now);

        // Composition is owned by the IME/TEXT_FIELD consumer. These guards are defensive for
        // direct PAGE delivery in headless tests and never steal IME ownership in the real router.
        if (event.composing()) {
            if (kind == UiInputKind.TEXT) {
                search.onPreedit(event.text(), now);
                return reply(true, true, false);
            }
            if (kind == UiInputKind.KEY_DOWN && event.keyCode() == 10) {
                search.commitComposition();
                return reply(true, true, false);
            }
            if (kind == UiInputKind.KEY_DOWN && event.keyCode() == 27 && event.composing()) {
                search.cancelComposition();
                return reply(true, true, false);
            }
            return reply(true, true, false);
        }

        if (kind == UiInputKind.FOCUS_LOST) {
            search.blur();
            return reply(true, false, false);
        }
        if (kind == UiInputKind.KEY_DOWN) {
            int key = event.keyCode();
            if (key == 27) { // Esc: composition, search focus/detail, then parent page/host.
                if (search.cancelComposition()) return reply(true, true, false);
                if (search.input().focused()) {
                    search.blur();
                    state.clearDetail();
                    return reply(true, true, false);
                }
                if (state.detailOpen()) {
                    state.popDetail();
                    return reply(true, true, false);
                }
                return reply(false, false, false);
            }
            if (key == 0) return reply(true, false, false);
            if (state.activeTab() == RecipeTabs.SEARCH && search.input().focused()) {
                if (key == 10) {
                    search.submitNow(now, state);
                    return reply(true, true, true);
                }
                if (key == 9 || key == 38 || key == 40) return reply(false, false, false);
                // Printable keys are consumed by the focused text field as characters, never as
                // page/NEI/global shortcuts (B/P/K included).
                if (key >= 32) return reply(true, true, true);
                return reply(false, false, false);
            }
            if (state.activeTab() == RecipeTabs.TREE) {
                if (key == 10 || key == 32) {
                    String focusKey = state.focusedNodeKey();
                    if (focusKey == null || focusKey.isBlank()) return reply(true, true, false);
                    RecipeTreeState.Node node = tree.node(focusKey);
                    if (node == null) {
                        state.markMissingTreeNode(focusKey);
                        return reply(true, true, false);
                    }
                    String recipeKey = node.recipeKeys().isEmpty() ? node.recipeKey() : node.recipeKeys().get(0);
                    actions.selectNode(state, node.nodeKey(), recipeKey, "");
                    return reply(true, true, false);
                }
                if (tree.handleKey(state, key)) return reply(true, true, false);
            }
            return reply(false, false, false);
        }
        if (kind == UiInputKind.CHAR || kind == UiInputKind.TEXT) {
            if (state.activeTab() != RecipeTabs.SEARCH || !search.input().focused()) {
                return reply(false, false, false);
            }
            String text = event.ch() != 0 ? String.valueOf(event.ch()) : event.text();
            if (event.ch() == 0 && (event.keyCode() != 0 && kind == UiInputKind.CHAR)) return reply(true, true, true);
            if (text == null || text.isEmpty()) return reply(true, true, true);
            if (search.onTextInput(text, now, state)) return reply(true, true, true);
            return reply(true, true, true);
        }
        if (kind == UiInputKind.WHEEL && state.activeTab() == RecipeTabs.TREE && !search.input().focused()) {
            return reply(tree.scroll(state, event.wheel()), true, false);
        }
        return reply(false, false, false);
    }

    /** Called by the host using an injected tick; no wall clock or background timer exists here. */
    public boolean tick(long now) {
        state.setQueryDraft(search.input().text(), now);
        boolean issued = search.onTick(now, state);
        actions.observeRevision(state, state.revision());
        return issued;
    }
}
