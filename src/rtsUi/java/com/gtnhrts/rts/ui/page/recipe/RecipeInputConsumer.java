package com.gtnhrts.rts.ui.page.recipe;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.api.ui.UiInputReply;
import com.gtnhrts.rts.ui.core.runtime.InputConsumer;
import com.gtnhrts.rts.ui.core.runtime.InputRouter;
import java.util.Objects;
import java.util.function.LongSupplier;
import org.lwjgl.input.Keyboard;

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
    private RecipeTerminal terminal;
    private Rect tabs;
    private java.util.function.Consumer<RecipeTabs> select;

    void terminal(RecipeTerminal terminal) { this.terminal = terminal; }

    void tabs(Rect bounds, java.util.function.Consumer<RecipeTabs> select) {
        this.tabs = bounds;
        this.select = select;
    }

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
        if (terminal != null && state.activeTab() == RecipeTabs.SEARCH && !event.composing()
                && !search.input().composing() && terminal.handle(event, search, state, now)) {
            return reply(true, true, search.input().focused());
        }
        if (kind == UiInputKind.MOUSE_DOWN && event.button() == 0 && tabs != null && !event.composing()
                && !search.input().composing() && event.mouseY() >= tabs.y() && event.mouseY() < tabs.y() + tabs.h()
                && event.mouseX() >= tabs.x() && event.mouseX() < tabs.x() + tabs.w()) {
            int index = (int) ((event.mouseX() - tabs.x()) * RecipeTabs.values().length / tabs.w());
            select.accept(RecipeTabs.values()[index]);
            return reply(true, true, state.activeTab() == RecipeTabs.SEARCH);
        }
        if (state.activeTab() == RecipeTabs.SEARCH) state.setQueryDraft(search.input().text(), now);

        // Composition is owned by the IME/TEXT_FIELD consumer. These guards are defensive for
        // direct PAGE delivery in headless tests and never steal IME ownership in the real router.
        if (event.composing()) {
            if (kind == UiInputKind.TEXT) {
                search.onPreedit(event.text(), now);
                return reply(true, true, false);
            }
            if (kind == UiInputKind.KEY_DOWN && event.keyCode() == Keyboard.KEY_RETURN) {
                search.commitComposition();
                return reply(true, true, false);
            }
            if (kind == UiInputKind.KEY_DOWN && event.keyCode() == Keyboard.KEY_ESCAPE && event.composing()) {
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
            // The real P107 host forwards LWJGL Keyboard event codes; never mix AWT VK codes here.
            if (key == Keyboard.KEY_ESCAPE) { // Esc: composition, search focus/detail, then parent page/host.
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
                if (key == Keyboard.KEY_BACK) {
                    String before = search.input().text();
                    if (!before.isEmpty()) {
                        String next = before.substring(0, before.offsetByCodePoints(before.length(), -1));
                        if (next.isEmpty()) { search.resetForLeave(); search.focus(now); }
                        search.applyDraft(next, now, state);
                    }
                    return reply(true, true, true);
                }
                if (key == Keyboard.KEY_RETURN) {
                    search.submitNow(now, state);
                    return reply(true, true, true);
                }
                if (key == Keyboard.KEY_TAB || key == Keyboard.KEY_UP || key == Keyboard.KEY_DOWN)
                    return reply(false, false, false);
                // The host emits printable input as KEY_DOWN (with ch/text), not CHAR. Insert like
                // P108 CommandBar so B/P/K and every other printable key belong to the focused field.
                if ((event.modifiers() & (2 | 4 | 8)) == 0) {
                    String incoming = event.text().isEmpty()
                            ? (event.ch() == '\0' ? "" : String.valueOf(event.ch())) : event.text();
                    if (!incoming.isEmpty() && incoming.charAt(0) >= 32)
                        search.onTextInput(incoming, now, state);
                }
                return reply(true, true, true);
            }
            if (state.activeTab() == RecipeTabs.TREE) {
                if (key == Keyboard.KEY_RETURN || key == Keyboard.KEY_SPACE) {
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
