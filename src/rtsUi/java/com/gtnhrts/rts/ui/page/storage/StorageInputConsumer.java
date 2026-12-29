package com.gtnhrts.rts.ui.page.storage;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.api.ui.UiInputReply;
import com.gtnhrts.rts.ui.core.runtime.InputConsumer;
import com.gtnhrts.rts.ui.core.runtime.InputRouter;
import com.gtnhrts.rts.ui.kit.widget.TextInputModel;
import java.util.List;
import java.util.Objects;
import org.lwjgl.input.Keyboard;

/**
 * PAGE-owned input only. It never registers IME/NEI/global keys or captures the pointer. Focused
 * text fields receive characters (including B/P/K) locally; composing Enter only commits preedit
 * and never submits a command, while the next plain Enter submits the focused field once.
 */
public final class StorageInputConsumer implements InputConsumer {
    public enum Field {
        NONE, FILTER, RENAME_WORKSPACE, LIST_TARGET, PRIORITY
    }

    private static final List<Field> CYCLE = List.of(Field.FILTER, Field.RENAME_WORKSPACE,
            Field.LIST_TARGET, Field.PRIORITY);

    private final StoragePage page;
    private Field focused = Field.NONE;
    private TextInputModel model;

    public StorageInputConsumer(StoragePage page) { this.page = Objects.requireNonNull(page, "page"); }

    public Field focusedField() { return focused; }
    public boolean focused() { return focused != Field.NONE && model != null; }
    public boolean composing() { return model != null && model.composing(); }
    public String draftText() { return model == null ? "" : model.text(); }
    public String preedit() { return model == null ? "" : model.preedit(); }

    public boolean focus(Field field) {
        if (field == null || field == Field.NONE) { blur(); return false; }
        if (page.catalogOnly() && field != Field.FILTER) return false;
        if (field == focused && model != null) return true;
        if (focused != Field.NONE) blur();
        StorageViewState state = page.state();
        String key = draftKey(field);
        String initial = state.draft(key);
        if (initial.isEmpty()) {
            if (field == Field.FILTER) initial = state.filter(StorageViewState.FILTER_QUERY);
            else if (field == Field.RENAME_WORKSPACE) {
                StorageWorkspaceView.Workspace workspace = page.workspaceView().selected(state);
                if (workspace != null) initial = workspace.name();
            } else if (field == Field.PRIORITY) {
                StorageRegionView.Region region = page.regionView().find(state.selectedRegionId());
                if (region != null) initial = Integer.toString(region.priority());
            }
        }
        model = new TextInputModel(initial, field == Field.PRIORITY ? 12 : 256, false, "");
        focused = field;
        return true;
    }

    public boolean focusRenameWorkspace() { return focus(Field.RENAME_WORKSPACE); }
    public boolean focusListTarget() { return focus(Field.LIST_TARGET); }
    public boolean focusPriority() { return focus(Field.PRIORITY); }
    public boolean focusFilter() { return focus(Field.FILTER); }

    public boolean blur() {
        if (focused == Field.NONE || model == null) { focused = Field.NONE; model = null; return false; }
        syncDraft();
        model.setComposing(false);
        focused = Field.NONE;
        model = null;
        return true;
    }

    private String draftKey(Field field) {
        return switch (field) {
            case FILTER -> StorageViewState.DRAFT_FILTER;
            case RENAME_WORKSPACE -> StorageViewState.DRAFT_RENAME;
            case LIST_TARGET -> StorageViewState.DRAFT_LIST_TARGET;
            case PRIORITY -> StorageViewState.DRAFT_PRIORITY;
            case NONE -> "";
        };
    }

    private void syncDraft() {
        if (focused == Field.NONE || model == null) return;
        long now = Math.max(0L, page.state().lastTick());
        page.state().setDraft(draftKey(focused), model.text(), now);
        if (focused == Field.FILTER)
            page.state().setFilter(StorageViewState.FILTER_QUERY, model.text(), now);
    }

    private static UiInputReply reply(boolean handled, boolean stop, boolean requestTextFocus) {
        return new UiInputReply(handled, InputOwner.PAGE, handled && stop, handled, false, false,
                handled && requestTextFocus);
    }

    private static String eventText(UiInputEvent event) {
        if (event.kind() == UiInputKind.CHAR) return event.ch() == 0 ? "" : String.valueOf(event.ch());
        if (event.kind() == UiInputKind.TEXT) return event.text() == null ? "" : event.text();
        return "";
    }

    @Override
    public UiInputReply handle(InputOwner owner, UiInputEvent event, InputRouter.Context context) {
        if (owner != InputOwner.PAGE || event == null) return reply(false, false, false);
        UiInputKind kind = event.kind();
        if (kind == UiInputKind.MOUSE_DOWN && event.button() == 0 && !event.composing() && !composing()) {
            if (page.stockPanel() != null && page.stockPanel().click(event.mouseX(), event.mouseY()))
                return reply(true, true, page.stockPanel().countFocused());
            if (page.clickBrowser(event.mouseX(), event.mouseY())) return reply(true, true, focused());
            if (page.clickTab(event.mouseX(), event.mouseY())) return reply(true, true, false);
        }
        if (kind == UiInputKind.FOCUS_LOST) {
            if (page.stockPanel() != null) page.stockPanel().blur();
            boolean had = blur();
            return reply(had, false, false);
        }
        if (event.composing() || composing()) {
            if (!focused()) return reply(false, false, false);
            if (kind == UiInputKind.KEY_DOWN && event.keyCode() == Keyboard.KEY_RETURN) {
                String committed = model.commitPreedit();
                model.setComposing(false);
                if (!committed.isEmpty()) model.insert(committed);
                syncDraft();
                return reply(true, true, true);
            }
            if (kind == UiInputKind.KEY_DOWN && event.keyCode() == Keyboard.KEY_ESCAPE) {
                model.cancelPreedit();
                model.setComposing(false);
                return reply(true, true, true);
            }
            if (kind == UiInputKind.TEXT || kind == UiInputKind.CHAR) {
                String text = eventText(event);
                if (!text.isEmpty()) { model.setPreedit(text); model.setComposing(true); }
                return reply(true, true, true);
            }
            return reply(true, true, true);
        }
        if (kind == UiInputKind.KEY_DOWN) {
            int key = event.keyCode();
            if (page.stockPanel() != null && page.stockPanel().countFocused()
                    && page.stockPanel().handleKey(event)) {
                return reply(true, true, true);
            }
            if (focused()) {
                // Real host key events carry LWJGL Keyboard codes (see P107 McUiScreen/CommandBar).
                if (key == Keyboard.KEY_ESCAPE) { blur(); return reply(true, true, false); }
                if (key == Keyboard.KEY_RETURN) { page.submitFocusedField(); return reply(true, true, true); }
                if (key == Keyboard.KEY_TAB) {
                    if (page.catalogOnly()) { blur(); return reply(true, true, false); }
                    int index = CYCLE.indexOf(focused);
                    focus(CYCLE.get((index + 1) % CYCLE.size()));
                    return reply(true, true, true);
                }
                if (key == Keyboard.KEY_BACK) { model.backspace(); syncDraft(); return reply(true, true, true); }
                if (key == Keyboard.KEY_DELETE) { model.deleteForward(); syncDraft(); return reply(true, true, true); }
                if (key == Keyboard.KEY_LEFT) { model.moveCaret(-1); return reply(true, true, true); }
                if (key == Keyboard.KEY_RIGHT) { model.moveCaret(1); return reply(true, true, true); }
                if (key == 0) return reply(true, true, true);
                // Host printable input arrives as KEY_DOWN with ch/text; never use numeric key
                // ranges to decide printability (LWJGL letter codes start below 32).
                if ((event.modifiers() & (2 | 4 | 8)) == 0) {
                    String incoming = event.text().isEmpty()
                            ? (event.ch() == '\0' ? "" : String.valueOf(event.ch())) : event.text();
                    if (!incoming.isEmpty() && incoming.charAt(0) >= 32) {
                        model.insert(incoming);
                        syncDraft();
                    }
                }
                return reply(true, true, true);
            }
            if (key == Keyboard.KEY_ESCAPE) return reply(page.popLayer(), true, false);
            if (key == Keyboard.KEY_TAB) {
                if (page.catalogOnly()) {
                    if (page.state().detailOpen()) page.popLayer();
                    return reply(focusFilter(), true, true);
                }
                page.selectTab(page.state().activeTab().next(1));
                return reply(true, true, false);
            }
            if (key == Keyboard.KEY_UP) return reply(page.moveSelection(-1), true, false);
            if (key == Keyboard.KEY_DOWN) return reply(page.moveSelection(1), true, false);
            if (key == Keyboard.KEY_PRIOR) return reply(page.moveSelection(-5), true, false);
            if (key == Keyboard.KEY_NEXT) return reply(page.moveSelection(5), true, false);
            if (key == Keyboard.KEY_HOME) return reply(page.moveSelection(Integer.MIN_VALUE), true, false);
            if (key == Keyboard.KEY_END) return reply(page.moveSelection(Integer.MAX_VALUE), true, false);
            if (key == Keyboard.KEY_RETURN || key == Keyboard.KEY_SPACE)
                return reply(page.activateCurrentSelection(), true, false);
            return reply(false, false, false);
        }
        if (kind == UiInputKind.CHAR || kind == UiInputKind.TEXT) {
            if (page.stockPanel() != null && page.stockPanel().countFocused()
                    && page.stockPanel().handleKey(event)) {
                return reply(true, true, true);
            }
            if (!focused()) return reply(false, false, false);
            String text = eventText(event);
            if (text.isEmpty()) return reply(true, true, true);
            model.setPreedit("");
            model.setComposing(false);
            model.insert(text);
            syncDraft();
            return reply(true, true, true);
        }
        if (kind == UiInputKind.WHEEL && !focused()) {
            if (event.wheel() == 0) return reply(false, false, false);
            int step = Integer.signum(event.wheel());
            return reply(page.moveSelection(page.catalogOnly() ? -step : step), true, false);
        }
        return reply(false, false, false);
    }

    public boolean tick(long now) {
        page.state().touch(now);
        page.actions().observeRevision(page.state(), page.state().revision());
        return false;
    }
}
