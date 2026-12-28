package com.gtnhrts.rts.ui.commander;

import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.api.ui.UiCommand;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.api.ui.UiResult;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import com.gtnhrts.rts.ui.kit.text.TextStyle;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import com.gtnhrts.rts.ui.kit.widget.TextInputModel;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

/** Command input parses contributed command types only; it never executes scripts/P015 logic. */
public final class CommandBar {
    public static final int MAX_HISTORY = 20;
    public record CommandSpec(String type, boolean requiresConfirm, boolean dangerous, String confirmToken) {
        public CommandSpec { Objects.requireNonNull(type); if (!type.matches("[a-z][a-z0-9_-]*\\.[a-z][a-z0-9_-]*")) throw new IllegalArgumentException("command type"); }
    }
    private final CommanderViewState view; private final CommanderDialogs dialogs; private final DiagnosticSink diagnostics;
    private final Map<String,CommandSpec> specs; private Function<UiCommand,UiResult> submitter; private Function<CommanderDialogs.ConfirmRequest,String> confirmer; private final Runnable onStateChanged;
    private final TextInputModel model = new TextInputModel(256, false, "rts.ui.commander.command.placeholder");
    private boolean focused, pending; private long sequence; private String feedbackKey = "", lastRequestId = "", activeDialog = "";
    private CommandSpec pendingConfirmSpec; private Map<String,Object> pendingArgs = Map.of(); private String pendingVerb = "";
    public CommandBar(CommanderViewState view, CommanderDialogs dialogs, DiagnosticSink diagnostics, Map<String,CommandSpec> specs,
            Function<UiCommand,UiResult> submitter, Function<CommanderDialogs.ConfirmRequest,String> confirmer) {
        this(view, dialogs, diagnostics, specs, submitter, confirmer, () -> { });
    }
    public CommandBar(CommanderViewState view, CommanderDialogs dialogs, DiagnosticSink diagnostics, Map<String,CommandSpec> specs,
            Function<UiCommand,UiResult> submitter, Function<CommanderDialogs.ConfirmRequest,String> confirmer, Runnable onStateChanged) {
        this.view = Objects.requireNonNull(view); this.dialogs = Objects.requireNonNull(dialogs); this.diagnostics = Objects.requireNonNull(diagnostics);
        this.specs = new LinkedHashMap<>(Objects.requireNonNull(specs)); this.submitter = Objects.requireNonNull(submitter); this.confirmer = Objects.requireNonNull(confirmer);
        this.onStateChanged = Objects.requireNonNull(onStateChanged);
        this.model.setText(view.draft());
    }
    public boolean focused() { return focused; } public boolean pending() { return pending; } public String feedbackKey() { return feedbackKey; }
    public String lastRequestId() { return lastRequestId; } public String activeDialog() { return activeDialog; } public String text() { return model.text(); }
    public String preedit() { return model.preedit(); } public boolean composing() { return model.composing(); }
    public synchronized void focus() { focused = true; view.commandBarOpen(true); model.setText(view.draft()); feedbackKey = ""; }
    public synchronized boolean registerSpec(String verb, CommandSpec spec) { if (verb == null || verb.isBlank() || spec == null || specs.containsKey(verb)) return false; specs.put(verb, spec); return true; }
    public synchronized void blur() { if (model.composing()) model.cancelPreedit(); view.draft(model.text()); focused = false; view.commandBarOpen(false); onStateChanged.run(); }
    /** A separate overview button must not replace an unfinished command. */
    synchronized boolean submitShortcut(String verb) {
        String draft = view.draft();
        boolean accepted = submitText(verb);
        if (accepted && !draft.isEmpty()) {
            model.setText(draft);
            view.draft(draft);
            onStateChanged.run();
        }
        return accepted;
    }
    public synchronized boolean submitText(String text) {
        if (pending) { feedbackKey = "rts.ui.commander.command.pending"; return false; }
        if (text == null || text.isBlank()) return false;
        String slash = text.trim(); int first = 0; while (first < slash.length() && !Character.isWhitespace(slash.charAt(first))) first++;
        String verb = slash.substring(0, first); CommandSpec spec = specs.get(verb);
        if (spec == null) { feedbackKey = "rts.ui.commander.command.rejected"; return false; }
        LinkedHashMap<String,Object> args = new LinkedHashMap<>(); String rest = slash.substring(first).trim();
        if (!rest.isEmpty()) for (String part : rest.split("\\s+")) { int eq = part.indexOf('='); if (eq <= 0 || eq == part.length() - 1) { feedbackKey = "rts.ui.commander.command.rejected"; return false; } args.put(part.substring(0, eq), part.substring(eq + 1)); }
        if (spec.requiresConfirm()) {
            if (!activeDialog.isEmpty() && dialogs.isOpen(activeDialog)) return false;
            String id = "cmd-confirm-" + (++sequence);
            pendingConfirmSpec = spec; pendingArgs = Map.copyOf(args); pendingVerb = verb;
            try {
                activeDialog = confirmer.apply(new CommanderDialogs.ConfirmRequest(id, "rts.ui.commander.confirm.title", "rts.ui.commander.confirm.title", verb, spec.dangerous()));
            } catch (RuntimeException failure) { activeDialog = ""; pendingConfirmSpec = null; feedbackKey = "rts.ui.commander.command.rejected"; return false; }
            feedbackKey = ""; return false;
        }
        return send(spec, args, verb, text.trim(), null);
    }
    private boolean send(CommandSpec spec, Map<String,Object> args, String verb, String rawText, String confirmToken) {
        String requestId = "cmd-" + (++sequence);
        UiResult result;
        try { result = submitter.apply(new UiCommand(requestId, CommandOrigin.PLAYER_UI, spec.type(), args, confirmToken, false)); }
        catch (RuntimeException failure) { result = null; }
        lastRequestId = requestId;
        if (result == null) { feedbackKey = "rts.ui.commander.command.rejected"; return false; }
        if (result.pending() && result.ok()) { pending = true; feedbackKey = "rts.ui.commander.command.pending"; view.addHistoryVerb(verb); model.setText(""); view.draft(""); onStateChanged.run(); return true; }
        if (result.ok()) { feedbackKey = ""; view.addHistoryVerb(verb); model.setText(""); view.draft(""); onStateChanged.run(); return true; }
        feedbackKey = result.messageKey() == null || result.messageKey().isEmpty() ? "rts.ui.commander.command.rejected" : result.messageKey();
        return false;
    }
    /** Drains one confirmed dialog exactly once; cancellation never sends. */
    public synchronized boolean resolveDialog() {
        if (activeDialog.isEmpty() || pendingConfirmSpec == null) return false;
        Optional<CommanderDialogs.ConfirmRequest> confirmed = dialogs.takeConfirmed(activeDialog);
        if (confirmed.isEmpty()) { if (dialogs.isResolved(activeDialog)) { activeDialog = ""; pendingConfirmSpec = null; pendingArgs = Map.of(); pendingVerb = ""; } return false; }
        CommandSpec spec = pendingConfirmSpec; Map<String,Object> args = pendingArgs; String verb = pendingVerb;
        activeDialog = ""; pendingConfirmSpec = null; pendingArgs = Map.of(); pendingVerb = "";
        return send(spec, args, verb, "", spec.confirmToken());
    }
    /** Asynchronous terminal result from an owner; only matching pending id released, never resent. */
    public synchronized void acceptResult(UiResult result) {
        if (result == null || !pending || !result.requestId().equals(lastRequestId)) return;
        pending = false;
        if (result.ok()) feedbackKey = ""; else feedbackKey = result.messageKey() == null || result.messageKey().isEmpty() ? "rts.ui.commander.command.rejected" : result.messageKey();
    }
    /** P107/P104 text/IME guard. Returns true when this focused bar consumed the event. */
    public synchronized boolean handleEvent(UiInputEvent event) {
        if (event == null || !focused) return false;
        if (event.kind() == UiInputKind.FOCUS_LOST) { blur(); return true; }
        if (event.kind() == UiInputKind.KEY_UP) return true;
        if (event.kind() == UiInputKind.MOUSE_DOWN || event.kind() == UiInputKind.MOUSE_UP || event.kind() == UiInputKind.MOUSE_MOVE || event.kind() == UiInputKind.WHEEL) return false;
        if (event.kind() == UiInputKind.CHAR || event.kind() == UiInputKind.TEXT) {
            String incoming = event.kind() == UiInputKind.CHAR ? String.valueOf(event.ch()) : event.text();
            if (incoming.isEmpty() || incoming.charAt(0) == '\0') return true;
            if (event.composing()) { model.setComposing(true); model.setPreedit(incoming); }
            else { if (model.composing()) { String pre = model.commitPreedit(); if (!pre.isEmpty()) model.insert(pre); } model.insert(incoming); view.draft(model.text()); onStateChanged.run(); }
            return true;
        }
        if (event.kind() != UiInputKind.KEY_DOWN) return true;
        int key = event.keyCode();
        if (key == 1) { if (model.composing()) { model.cancelPreedit(); return true; } blur(); return true; } // Esc: clear composition, then blur
        if (key == 28) { if (model.composing()) { String pre = model.commitPreedit(); if (!pre.isEmpty()) model.insert(pre); view.draft(model.text()); onStateChanged.run(); return true; } submitText(model.text()); return true; } // Enter
        if (key == 14) { model.backspace(); view.draft(model.text()); onStateChanged.run(); return true; }
        if (key == 211) { model.deleteForward(); view.draft(model.text()); onStateChanged.run(); return true; }
        if (key == 203) { model.moveCaret(-1); return true; } if (key == 205) { model.moveCaret(1); return true; }
        if ((event.modifiers() & (2 | 4 | 8)) != 0) return true;
        String incoming = event.text().isEmpty() ? (event.ch() == '\0' ? "" : String.valueOf(event.ch())) : event.text();
        if (!incoming.isEmpty() && incoming.charAt(0) >= 32 && key != 15) { if (model.composing()) { String pre = model.commitPreedit(); if (!pre.isEmpty()) model.insert(pre); } model.insert(incoming); view.draft(model.text()); onStateChanged.run(); }
        return true;
    }
    public void render(Canvas2D canvas, Rect bounds, ThemeStyle theme, double fontScale) {
        canvas.fillRoundRect(bounds, theme.argb(ThemeKeys.BG_PANEL), 5);
        canvas.strokeRoundRect(bounds, theme.argb(focused ? ThemeKeys.FOCUS : ThemeKeys.BORDER), 1, 5);
        String shown = model.text().substring(0, model.caret()) + model.preedit() + (focused ? "|" : "") + model.text().substring(model.caret());
        boolean placeholder = shown.isEmpty();
        if (placeholder) shown = "rts.ui.commander.command.placeholder";
        double room = Math.max(0, bounds.w() - 16), split = feedbackKey.isEmpty() ? room : room * .48;
        canvas.drawText(shown, new Rect(bounds.x() + 8, bounds.y(), split, bounds.h()), TextStyle.of(fontScale, theme.argb(placeholder ? ThemeKeys.TEXT_MUTED : ThemeKeys.TEXT), false, TextAlign.LEFT));
        if (!feedbackKey.isEmpty()) canvas.drawText(feedbackKey, new Rect(bounds.x() + 8 + split, bounds.y(), room - split, bounds.h()), TextStyle.of(fontScale, theme.argb(ThemeKeys.WARN), false, TextAlign.RIGHT));
    }
}
