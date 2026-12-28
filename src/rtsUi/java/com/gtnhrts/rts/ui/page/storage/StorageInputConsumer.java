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
        if (kind == UiInputKind.FOCUS_LOST) {
            boolean had = blur();
            return reply(had, false, false);
        }
        if (event.composing() || composing()) {
            if (!focused()) return reply(false, false, false);
            if (kind == UiInputKind.KEY_DOWN && event.keyCode() == 10) {
                String committed = model.commitPreedit();
                model.setComposing(false);
                if (!committed.isEmpty()) model.insert(committed);
                syncDraft();
                return reply(true, true, true);
            }
            if (kind == UiInputKind.KEY_DOWN && event.keyCode() == 27) {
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
            if (focused()) {
                if (key == 27) { blur(); return reply(true, true, false); }
                if (key == 10) { page.submitFocusedField(); return reply(true, true, true); }
                if (key == 9) {
                    int index = CYCLE.indexOf(focused);
                    focus(CYCLE.get((index + 1) % CYCLE.size()));
                    return reply(true, true, true);
                }
                if (key == 8) { model.backspace(); syncDraft(); return reply(true, true, true); }
                if (key == 46) { model.deleteForward(); syncDraft(); return reply(true, true, true); }
                if (key == 37) { model.moveCaret(-1); return reply(true, true, true); }
                if (key == 39) { model.moveCaret(1); return reply(true, true, true); }
                if (key == 0) return reply(true, true, true);
                if (key >= 32) {
                    if (event.ch() != 0) { model.insert(String.valueOf(event.ch())); syncDraft(); }
                    return reply(true, true, true);
                }
                return reply(false, false, true);
            }
            if (key == 27) return reply(page.popLayer(), true, false);
            if (key == 9) {
                page.selectTab(page.state().activeTab().next(1));
                return reply(true, true, false);
            }
            if (key == 38) return reply(page.moveSelection(-1), true, false);
            if (key == 40) return reply(page.moveSelection(1), true, false);
            if (key == 33) return reply(page.moveSelection(-5), true, false);
            if (key == 34) return reply(page.moveSelection(5), true, false);
            if (key == 36) return reply(page.moveSelection(Integer.MIN_VALUE), true, false);
            if (key == 35) return reply(page.moveSelection(Integer.MAX_VALUE), true, false);
            if (key == 10 || key == 32) return reply(page.activateCurrentSelection(), true, false);
            return reply(false, false, false);
        }
        if (kind == UiInputKind.CHAR || kind == UiInputKind.TEXT) {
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
            return reply(page.moveSelection(event.wheel() > 0 ? 1 : -1), true, false);
        }
        return reply(false, false, false);
    }

    public boolean tick(long now) {
        page.state().touch(now);
        page.actions().observeRevision(page.state(), page.state().revision());
        return false;
    }
}
