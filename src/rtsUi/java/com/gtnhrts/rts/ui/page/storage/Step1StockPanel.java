package com.gtnhrts.rts.ui.page.storage;

import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.api.ui.UiCommand;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.api.ui.UiResult;
import com.gtnhrts.rts.ui.commander.CommanderPage.PageFrame;
import com.gtnhrts.rts.ui.core.runtime.PendingCommand;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import com.gtnhrts.rts.ui.kit.text.TextStyle;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.lwjgl.input.Keyboard;

/**
 * First-step stock section for the storage page: real player/container confirmed counts from
 * {@code Step1StorageService.uiSnapshot()}, the W2 storage catalog availability and the three
 * synchronous commands {@code step1.storage.check/fetch/deposit}. It never invents counts, never
 * treats command acceptance as completion and disables actions while a task is in flight.
 *
 * <p>State semantics: pending (submitted, no terminal ack), accepted (task id only, task state read
 * from TaskService), failed (W3 rejection code/message), unknown (transport/timeout or missing
 * task), completed (only when the task itself is COMPLETED after real readback). Unknown counts
 * render as "unchecked"/"unknown", never as 0.
 */
public final class Step1StockPanel {
    public static final String CMD_CHECK = "step1.storage.check";
    public static final String CMD_FETCH = "step1.storage.fetch";
    public static final String CMD_DEPOSIT = "step1.storage.deposit";
    public static final int MIN_COUNT = 1;
    public static final int MAX_COUNT = 64;

    public record StockLine(String itemKey, String label, int count) {
        public StockLine {
            if (itemKey == null || itemKey.isBlank()) throw new IllegalArgumentException("itemKey");
            label = label == null || label.isBlank() ? itemKey : label;
            if (count < 0) throw new IllegalArgumentException("count");
        }
    }

    public record StorageRow(String storageId, String providerId, String kind, String label,
            boolean reachable, boolean read, List<StockLine> stock, String reasonKey) {
        public StorageRow {
            if (storageId == null || storageId.isBlank()) throw new IllegalArgumentException("storageId");
            providerId = providerId == null ? "" : providerId;
            kind = kind == null ? "" : kind;
            label = label == null || label.isBlank() ? storageId : label;
            stock = stock == null ? List.of() : List.copyOf(stock);
            reasonKey = reasonKey == null ? "" : reasonKey;
        }
    }

    public record TaskInfo(String taskId, String kind, String state, String failureCode,
            String failureMessageKey) {
        public TaskInfo {
            taskId = taskId == null ? "" : taskId;
            kind = kind == null ? "" : kind;
            state = state == null ? "" : state;
            failureCode = failureCode == null ? "" : failureCode;
            failureMessageKey = failureMessageKey == null ? "" : failureMessageKey;
        }

        public boolean terminal() {
            return "COMPLETED".equals(state) || "FAILED".equals(state) || "CANCELLED".equals(state);
        }
    }

    public record Snapshot(boolean known, String unknownReasonKey, long stockRevision, long observedAtTick,
            long worldRevision, List<String> discoveryStatusCodes, List<StorageRow> storages,
            List<StockLine> playerStock, List<StockLine> storageStock, List<StockLine> confirmedStock) {
        public Snapshot {
            unknownReasonKey = unknownReasonKey == null ? "" : unknownReasonKey;
            discoveryStatusCodes = discoveryStatusCodes == null ? List.of() : List.copyOf(discoveryStatusCodes);
            storages = storages == null ? List.of() : List.copyOf(storages);
            playerStock = playerStock == null ? List.of() : List.copyOf(playerStock);
            storageStock = storageStock == null ? List.of() : List.copyOf(storageStock);
            confirmedStock = confirmedStock == null ? List.of() : List.copyOf(confirmedStock);
        }
    }

    /** Read-only data source provided by the forge bridge; null snapshot means "not wired/ready". */
    public interface Source {
        Snapshot read();

        TaskInfo task(String taskId);
    }

    @FunctionalInterface
    public interface CommandSink {
        UiResult submit(UiCommand command);
    }

    private static final Source EMPTY_SOURCE = new Source() {
        @Override public Snapshot read() { return null; }
        @Override public TaskInfo task(String taskId) { return null; }
    };

    private final Source source;
    private CommandSink commands;
    private Snapshot snapshot;
    private TaskInfo lastTask;
    private String selectedStorageId = "";
    private String selectedItemKey = "";
    private int count = 1;
    private String countText = "1";
    private String lastCountText = "1";
    private boolean countFocused;
    private boolean countReplacing;
    private String pendingAction = "";
    private String pendingRequestId = "";
    private String lastTaskId = "";
    private String feedbackKey = "";
    private String feedbackCode = "";
    private String feedbackDetail = "";
    private long sessionGeneration = Long.MIN_VALUE;
    private long sequence;
    private boolean dirty;

    private Rect checkButton, countField, minusButton, plusButton, fetchButton, depositButton;
    private Rect lastArea;
    private final List<RowHit> storageHits = new ArrayList<>();
    private final List<RowHit> itemHits = new ArrayList<>();

    private record RowHit(Rect rect, String key) { }

    public Step1StockPanel(Source source) {
        this.source = source == null ? EMPTY_SOURCE : source;
    }

    public void attach(CommandSink sink) {
        this.commands = Objects.requireNonNull(sink, "sink");
    }

    public Snapshot snapshot() { return snapshot; }
    public String selectedStorageId() { return selectedStorageId; }
    public String selectedItemKey() { return selectedItemKey; }
    public int count() { return count; }
    public boolean countFocused() { return countFocused; }
    public String lastTaskId() { return lastTaskId; }
    public TaskInfo lastTask() { return lastTask; }
    public String feedbackKey() { return feedbackKey; }
    public String feedbackCode() { return feedbackCode; }
    public String pendingAction() { return pendingAction; }
    public boolean busy() {
        if (!pendingRequestId.isBlank() || !pendingAction.isBlank()) return true;
        return !lastTaskId.isBlank() && lastTask != null && !lastTask.terminal();
    }

    public boolean consumeChanged() {
        boolean changed = dirty;
        dirty = false;
        return changed;
    }

    private void markChanged() { dirty = true; }

    /** Resets local selection/feedback when the world session generation changes. */
    public void session(long generation) {
        if (sessionGeneration == generation) return;
        boolean initial = sessionGeneration == Long.MIN_VALUE;
        sessionGeneration = generation;
        if (initial) return;
        selectedStorageId = "";
        selectedItemKey = "";
        count = 1;
        countText = "1";
        lastCountText = "1";
        countFocused = false;
        countReplacing = false;
        pendingAction = "";
        pendingRequestId = "";
        lastTaskId = "";
        lastTask = null;
        feedbackKey = "";
        feedbackCode = "";
        feedbackDetail = "";
        snapshot = null;
        markChanged();
    }

    public boolean tick(long now) {
        Snapshot next;
        try { next = source.read(); } catch (RuntimeException unavailable) { next = null; }
        if (!Objects.equals(next, snapshot)) {
            snapshot = next;
            sanitizeSelection();
            markChanged();
        }
        TaskInfo task = null;
        if (!lastTaskId.isBlank()) {
            try { task = source.task(lastTaskId); } catch (RuntimeException unavailable) { task = null; }
        }
        if (!Objects.equals(task, lastTask)) {
            lastTask = task;
            if (task != null && task.terminal() && feedbackKey.startsWith("rts.ui.step1.stock.notice.")) {
                feedbackKey = "";
                feedbackDetail = "";
            }
            markChanged();
        }
        return consumeChanged();
    }

    private void sanitizeSelection() {
        if (!selectedStorageId.isBlank()) {
            boolean found = false;
            if (snapshot != null) for (StorageRow row : snapshot.storages()) {
                if (row.storageId().equals(selectedStorageId)) { found = true; break; }
            }
            if (!found) selectedStorageId = "";
        }
        if (!selectedItemKey.isBlank()) {
            boolean found = false;
            if (snapshot != null) for (StockLine line : snapshot.confirmedStock()) {
                if (line.itemKey().equals(selectedItemKey)) { found = true; break; }
            }
            if (!found) selectedItemKey = "";
        }
    }

    private StorageRow selectedStorage() {
        if (snapshot == null || selectedStorageId.isBlank()) return null;
        for (StorageRow row : snapshot.storages()) {
            if (row.storageId().equals(selectedStorageId)) return row;
        }
        return null;
    }

    private int countOn(List<StockLine> lines, String itemKey) {
        if (lines == null || itemKey == null || itemKey.isBlank()) return 0;
        for (StockLine line : lines) if (line.itemKey().equals(itemKey)) return line.count();
        return 0;
    }

    public boolean canCheck() {
        return commands != null && snapshot != null && !busy();
    }

    public boolean canFetch() {
        StorageRow row = selectedStorage();
        return commands != null && snapshot != null && snapshot.known() && row != null && row.reachable()
                && !busy() && currentCount() > 0 && countOn(snapshot.storageStock(), selectedItemKey) > 0;
    }

    public boolean canDeposit() {
        StorageRow row = selectedStorage();
        return commands != null && snapshot != null && snapshot.known() && row != null && row.reachable()
                && !busy() && currentCount() > 0 && countOn(snapshot.playerStock(), selectedItemKey) > 0;
    }

    public UiResult check() {
        return submit("check", CMD_CHECK, Map.of());
    }

    public UiResult fetch() {
        if (!canFetch()) {
            notice("rts.ui.step1.stock.notice.fetchUnavailable");
            return null;
        }
        return transfer("fetch", CMD_FETCH);
    }

    public UiResult deposit() {
        if (!canDeposit()) {
            notice("rts.ui.step1.stock.notice.depositUnavailable");
            return null;
        }
        return transfer("deposit", CMD_DEPOSIT);
    }

    private void notice(String key) {
        feedbackKey = key;
        feedbackCode = "";
        feedbackDetail = "";
        markChanged();
    }

    private UiResult transfer(String action, String type) {
        int amount = currentCount();
        if (amount < MIN_COUNT || amount > MAX_COUNT) {
            notice("rts.ui.step1.stock.notice.badCount");
            return null;
        }
        LinkedHashMap<String, Object> args = new LinkedHashMap<>();
        args.put("storage", selectedStorageId);
        args.put("item", selectedItemKey);
        args.put("count", Integer.toString(amount));
        return submit(action, type, args);
    }

    private UiResult submit(String action, String type, Map<String, Object> args) {
        if (commands == null) {
            notice("rts.ui.step1.stock.notice.unavailable");
            return null;
        }
        if (busy()) {
            notice("rts.ui.step1.stock.notice.busy");
            return null;
        }
        String requestId = "step1.stock." + (++sequence);
        pendingAction = action;
        pendingRequestId = requestId;
        feedbackKey = "";
        feedbackCode = "";
        feedbackDetail = "";
        lastTaskId = "";
        lastTask = null;
        markChanged();
        UiResult result;
        try {
            result = commands.submit(new UiCommand(requestId, CommandOrigin.PLAYER_UI, type, args, null, false));
        } catch (RuntimeException failure) {
            result = null;
        }
        if (result == null) {
            pendingAction = "";
            pendingRequestId = "";
            notice("rts.ui.step1.stock.feedback.unknown RTS-UI-008");
            feedbackDetail = "rts.ui.step1.stock.feedback.unknown.hint";
            return null;
        }
        if (result.pending()) {
            // Asynchronous acknowledgement only; wait for a terminal result (poll) or timeout.
            markChanged();
            return result;
        }
        applyResult(result);
        return result;
    }

    /** Polls the P104 track for our own pending request; timeouts settle as unknown, not success. */
    public boolean poll(Object commandsSection) {
        if (pendingRequestId.isBlank() || !(commandsSection instanceof Collection<?> trackedList)) return false;
        for (Object item : trackedList) {
            if (!(item instanceof PendingCommand tracked) || tracked.pending() || tracked.result() == null) continue;
            if (!tracked.requestId().equals(pendingRequestId)) continue;
            pendingAction = "";
            pendingRequestId = "";
            applyResult(tracked.result());
            return true;
        }
        return false;
    }

    private void applyResult(UiResult result) {
        pendingAction = "";
        pendingRequestId = "";
        Map<String, Object> data = data(result);
        if (result.ok()) {
            String taskId = str(data.get("taskId"));
            if (taskId.isBlank()) {
                feedbackKey = "rts.ui.step1.stock.feedback.unknown RTS-UI-008";
                feedbackDetail = "rts.ui.step1.stock.feedback.unknown.hint";
                feedbackCode = "";
                lastTaskId = "";
                lastTask = null;
                markChanged();
                return;
            }
            lastTaskId = taskId;
            lastTask = null;
            try { lastTask = source.task(taskId); } catch (RuntimeException ignored) { }
            feedbackKey = "";
            feedbackCode = "";
            feedbackDetail = "";
            markChanged();
            return;
        }
        String code = result.code();
        feedbackCode = code == null ? "" : code;
        if ("RTS-UI-008".equals(code) || "RTS-UI-003".equals(code)) {
            feedbackKey = "rts.ui.step1.stock.feedback.unknown " + (code == null ? "" : code);
            feedbackDetail = "rts.ui.step1.stock.feedback.unknown.hint";
        } else {
            feedbackKey = nonBlank(result.messageKey(), "rts.ui.step1.stock.feedback.failed");
            feedbackDetail = "";
        }
        lastTaskId = "";
        lastTask = null;
        markChanged();
    }

    // ------------------------------------------------------------------ input

    public void focusCount() {
        countFocused = true;
        countReplacing = true;
        markChanged();
    }

    public void blur() {
        if (!countFocused) return;
        countFocused = false;
        countReplacing = false;
        commitCount();
        markChanged();
    }

    private void commitCount() {
        int parsed = parseCount(countText);
        if (parsed < 0) countText = lastCountText;
        else { count = parsed; lastCountText = countText; }
    }

    private void cancelCount() {
        countFocused = false;
        countReplacing = false;
        countText = lastCountText;
    }

    private int currentCount() {
        int parsed = parseCount(countText);
        return parsed < 0 ? count : parsed;
    }

    private static int parseCount(String text) {
        if (text == null || !text.matches("[0-9]{1,2}")) return -1;
        int value = Integer.parseInt(text);
        return value >= MIN_COUNT && value <= MAX_COUNT ? value : -1;
    }

    private void adjustCount(int delta) {
        int current = currentCount();
        int next = Math.max(MIN_COUNT, Math.min(MAX_COUNT, current + Integer.signum(delta)));
        count = next;
        countText = Integer.toString(next);
        lastCountText = countText;
        countFocused = false;
        countReplacing = false;
        markChanged();
    }

    /** Handles keys only while the count field owns input; consumed keys never reach world/global. */
    public boolean handleKey(UiInputEvent event) {
        if (!countFocused || event == null) return false;
        UiInputKind kind = event.kind();
        if (kind == UiInputKind.KEY_DOWN) {
            int key = event.keyCode();
            if (key == Keyboard.KEY_ESCAPE) { cancelCount(); markChanged(); return true; }
            if (key == Keyboard.KEY_RETURN) { blur(); return true; }
            if (key == Keyboard.KEY_BACK) {
                if (countReplacing) { countText = ""; countReplacing = false; }
                else if (!countText.isEmpty()) countText = countText.substring(0, countText.length() - 1);
                markChanged();
                return true;
            }
            if ((event.modifiers() & (2 | 4 | 8)) == 0) {
                appendCountDigits(event.text().isEmpty()
                        ? (event.ch() == '\0' ? "" : String.valueOf(event.ch())) : event.text());
            }
            return true;
        }
        if (kind == UiInputKind.CHAR || kind == UiInputKind.TEXT) {
            appendCountDigits(kind == UiInputKind.CHAR
                    ? (event.ch() == '\0' ? "" : String.valueOf(event.ch())) : event.text());
            return true;
        }
        return false;
    }

    private void appendCountDigits(String incoming) {
        if (incoming == null || incoming.isEmpty()) return;
        StringBuilder next = new StringBuilder(countReplacing ? "" : countText);
        for (int i = 0; i < incoming.length(); i++) {
            char c = incoming.charAt(i);
            if (c >= '0' && c <= '9' && next.length() < 2) next.append(c);
        }
        countReplacing = false;
        countText = next.toString();
        markChanged();
    }

    /** Mouse handling inside the panel rect; returns true when the panel consumed the click. */
    public boolean click(int x, int y) {
        if (countFocused) blur();
        if (hit(checkButton, x, y)) { check(); return true; }
        if (hit(countField, x, y)) { focusCount(); return true; }
        if (hit(minusButton, x, y)) { adjustCount(-1); return true; }
        if (hit(plusButton, x, y)) { adjustCount(1); return true; }
        if (hit(fetchButton, x, y)) { fetch(); return true; }
        if (hit(depositButton, x, y)) { deposit(); return true; }
        for (RowHit row : storageHits) {
            if (hit(row.rect(), x, y)) {
                selectedStorageId = row.key().equals(selectedStorageId) ? "" : row.key();
                markChanged();
                return true;
            }
        }
        for (RowHit row : itemHits) {
            if (hit(row.rect(), x, y)) {
                selectedItemKey = row.key().equals(selectedItemKey) ? "" : row.key();
                markChanged();
                return true;
            }
        }
        return hit(lastArea, x, y);
    }

    private static boolean hit(Rect r, int x, int y) {
        return r != null && x >= r.x() && x < r.x() + r.w() && y >= r.y() && y < r.y() + r.h();
    }

    // ------------------------------------------------------------------ render

    void render(Canvas2D canvas, PageFrame frame, Rect area) {
        checkButton = countField = minusButton = plusButton = fetchButton = depositButton = null;
        storageHits.clear();
        itemHits.clear();
        lastArea = area;
        if (area == null || area.w() < 260 || area.h() < 84) return;
        var p = new Paint(canvas, frame);
        p.box(area, true, false);
        double x = area.x() + 6, w = area.w() - 12;
        double top = area.y() + 4;
        double statusY = top;
        double feedbackTop = top + 15;
        double footerY = area.y() + area.h() - 22;
        double columnsBottom = footerY - 2;

        // line 1: confirmed stock status (unknown reason shown; never "0" for unknown).
        String status;
        if (snapshot == null) {
            status = "rts.ui.step1.stock.status.unavailable";
        } else if (snapshot.known()) {
            status = "rts.ui.step1.stock.status.known " + snapshot.stockRevision();
        } else {
            status = "rts.ui.step1.stock.status.unknown"
                    + (snapshot.unknownReasonKey().isBlank() ? "" : " " + snapshot.unknownReasonKey());
        }

        // line 2: action feedback / state line.
        String line2;
        String detail = "";
        boolean failed = false;
        if (!pendingRequestId.isBlank() || !pendingAction.isBlank()) {
            line2 = "rts.ui.step1.stock.state.pending";
        } else if (!lastTaskId.isBlank()) {
            TaskInfo task = lastTask;
            String state = task == null ? "" : task.state();
            if (state.isBlank()) line2 = "rts.ui.step1.stock.feedback.accepted " + lastTaskId;
            else if ("COMPLETED".equals(state)) line2 = "rts.ui.step1.stock.feedback.completed " + lastTaskId;
            else if ("CANCELLED".equals(state)) line2 = "rts.ui.step1.stock.feedback.cancelled " + lastTaskId;
            else if ("FAILED".equals(state) || "NEEDS_ATTENTION".equals(state)) {
                failed = true;
                line2 = "rts.ui.step1.stock.feedback.taskFailed " + lastTaskId + " [" + state + "]"
                        + (task.failureCode().isBlank() ? "" : " " + task.failureCode());
                detail = task.failureMessageKey();
                if (detail.isBlank()) detail = "rts.ui.step1.stock.feedback.failed";
            } else line2 = "rts.ui.step1.stock.feedback.accepted " + lastTaskId + " [" + state + "]";
            if (!feedbackKey.isBlank() && detail.isBlank()) detail = feedbackKey;
        } else if (!feedbackKey.isBlank()) {
            failed = !feedbackKey.startsWith("rts.ui.step1.stock.notice.");
            line2 = feedbackKey + (feedbackCode.isBlank() ? "" : "  " + feedbackCode);
            detail = feedbackDetail;
        } else if (snapshot == null) {
            line2 = "rts.ui.step1.stock.notice.unavailable";
        } else if (!snapshot.known()) {
            line2 = "rts.ui.step1.stock.hint.check";
        } else if (selectedItemKey.isBlank()) {
            line2 = "rts.ui.step1.stock.hint.selectItem";
        } else {
            line2 = "rts.ui.step1.stock.hint.ready";
        }
        double detailTop = feedbackTop + 14;
        double controlsY = top + (detail.isBlank() ? 32 : 46);
        double columnsTop = controlsY + 24;
        double y = controlsY;

        p.label(new Rect(x, statusY, w, 14), status, snapshot != null && snapshot.known() ? p.accent() : p.muted(), TextAlign.LEFT);
        if (snapshot != null && !snapshot.discoveryStatusCodes().isEmpty()
                && snapshot.discoveryStatusCodes().stream().anyMatch(c -> !c.isBlank())) {
            p.label(new Rect(x + w * 0.45, statusY, w * 0.55, 14),
                    "rts.ui.step1.stock.worldCodes " + String.join(",", snapshot.discoveryStatusCodes()),
                    p.muted(), TextAlign.RIGHT);
        }
        p.label(new Rect(x, feedbackTop, w, 14), line2, failed ? p.warn() : p.muted(), TextAlign.LEFT);
        if (!detail.isBlank()) p.label(new Rect(x, detailTop, w, 14), detail, failed ? p.warn() : p.muted(), TextAlign.LEFT);

        // controls: check inventory + count + fetch/deposit.
        checkButton = new Rect(x, y, 96, 20);
        p.button(checkButton, "rts.ui.step1.stock.action.check", false, canCheck());
        double cx = x + 104;
        countField = new Rect(cx, y, 40, 20);
        minusButton = new Rect(cx + 42, y, 16, 20);
        plusButton = new Rect(cx + 60, y, 16, 20);
        p.box(countField, countFocused, false);
        p.label(countField, "rts.ui.step1.stock.count " + (countFocused ? (countText + "|") : countText),
                countFocused ? p.accent() : p.text(), TextAlign.CENTER);
        p.button(minusButton, "-", false, true);
        p.button(plusButton, "+", false, true);
        fetchButton = new Rect(cx + 84, y, 78, 20);
        depositButton = new Rect(cx + 168, y, 78, 20);
        p.button(fetchButton, "rts.ui.step1.stock.action.fetch", false, canFetch());
        p.button(depositButton, "rts.ui.step1.stock.action.deposit", false, canDeposit());

        // columns: nearby storage catalog (left) + confirmed items (right).
        if (columnsBottom - columnsTop >= 15) {
            double leftW = Math.max(120, (w - 12) * 0.46), rightX = x + leftW + 12, rightW = w - leftW - 12;
            double rowH = 15;
            int rows = Math.max(1, (int) ((columnsBottom - columnsTop) / rowH));
            List<StorageRow> storages = snapshot == null ? List.of() : snapshot.storages();
            if (storages.isEmpty()) {
                p.label(new Rect(x, columnsTop, leftW, rowH),
                        snapshot == null ? "rts.ui.step1.stock.storages.unavailable" : "rts.ui.step1.stock.storages.empty",
                        p.muted(), TextAlign.LEFT);
            } else {
                int shown = 0;
                for (StorageRow row : storages) {
                    if (shown >= rows) break;
                    Rect r = new Rect(x, columnsTop + shown * rowH, leftW, rowH);
                    boolean selected = row.storageId().equals(selectedStorageId);
                    if (selected) canvas.fillRoundRect(r, p.panelAlt(), 3);
                    storageHits.add(new RowHit(r, row.storageId()));
                    String right = row.read() ? "rts.ui.step1.stock.row.checked" + (row.stock().isEmpty() ? "" : " " + stockSummary(row.stock()))
                            : !row.reachable() || !row.reasonKey().isBlank() ? "rts.ui.step1.stock.row.unreachable"
                            : "rts.ui.step1.stock.row.unchecked";
                    double rw = Math.min(leftW - 44, 62);
                    p.label(new Rect(r.x() + 2, r.y(), leftW - rw - 4, rowH),
                            "rts.ui.step1.stock.storage " + row.label(), selected ? p.accent() : p.text(), TextAlign.LEFT);
                    p.label(new Rect(r.x() + leftW - rw, r.y(), rw, rowH), right,
                            row.read() ? p.muted() : p.warn(), TextAlign.RIGHT);
                    shown++;
                }
                if (storages.size() > rows) {
                    p.label(new Rect(x, columnsTop + (rows - 1) * rowH, leftW, rowH),
                            "rts.ui.step1.stock.storages.more " + storages.size(), p.muted(), TextAlign.RIGHT);
                }
            }
            List<StockLine> items = snapshot == null ? List.of() : snapshot.confirmedStock();
            if (items.isEmpty()) {
                p.label(new Rect(rightX, columnsTop, rightW, rowH),
                        snapshot == null ? "rts.ui.step1.stock.items.unavailable"
                                : !snapshot.known() ? "rts.ui.step1.stock.items.unknown" : "rts.ui.step1.stock.items.empty",
                        p.muted(), TextAlign.LEFT);
            } else {
                int shown = 0;
                for (StockLine item : items) {
                    if (shown >= rows) break;
                    Rect r = new Rect(rightX, columnsTop + shown * rowH, rightW, rowH);
                    boolean selected = item.itemKey().equals(selectedItemKey);
                    if (selected) canvas.fillRoundRect(r, p.panelAlt(), 3);
                    itemHits.add(new RowHit(r, item.itemKey()));
                    int player = countOn(snapshot.playerStock(), item.itemKey());
                    int storage = countOn(snapshot.storageStock(), item.itemKey());
                    p.label(new Rect(r.x() + 2, r.y(), rightW - 4, rowH),
                            "rts.ui.step1.stock.item " + item.label() + " " + player + "/" + storage,
                            selected ? p.accent() : p.text(), TextAlign.LEFT);
                    shown++;
                }
                if (items.size() > rows) {
                    p.label(new Rect(rightX, columnsTop + (rows - 1) * rowH, rightW, rowH),
                            "rts.ui.step1.stock.items.more " + items.size(), p.muted(), TextAlign.RIGHT);
                }
            }
        }

        // footer: persistent task/feedback summary (taskId visible; accepted is not success).
        String footer = !lastTaskId.isBlank()
                ? "rts.ui.step1.stock.footer.task " + lastTaskId
                : "rts.ui.step1.stock.footer.hint";
        p.label(new Rect(x, footerY, w, 20), footer, p.muted(), TextAlign.LEFT);
    }

    private static String stockSummary(List<StockLine> stock) {
        StringBuilder out = new StringBuilder();
        int shown = 0;
        for (StockLine line : stock) {
            if (shown == 2) { out.append("+").append(stock.size() - 2); break; }
            if (shown > 0) out.append(",");
            out.append(line.label()).append("×").append(line.count());
            shown++;
        }
        return out.toString();
    }

    private record Paint(Canvas2D canvas, PageFrame frame) {
        int text() { return frame.theme().argb(ThemeKeys.TEXT); }
        int muted() { return frame.theme().argb(ThemeKeys.TEXT_MUTED); }
        int accent() { return frame.theme().argb(ThemeKeys.ACCENT); }
        int warn() { return frame.theme().argb(ThemeKeys.WARN); }
        int panelAlt() { return frame.theme().argb(ThemeKeys.BG_PANEL_ALT); }
        void label(Rect rect, String label, int color, TextAlign align) {
            if (label == null || label.isEmpty() || rect.w() <= 1 || rect.h() <= 1) return;
            canvas.drawText(label, rect, TextStyle.of(frame.theme().metric(ThemeKeys.FONT_SCALE), color, false, align));
        }
        void box(Rect rect, boolean panel, boolean active) {
            int radius = panel ? 8 : 5;
            canvas.fillRoundRect(rect, frame.theme().argb(panel ? ThemeKeys.BG_PANEL : ThemeKeys.BG_PANEL_ALT), radius);
            canvas.strokeRoundRect(rect, active ? accent() : frame.theme().argb(ThemeKeys.BORDER), 1, radius);
        }
        void button(Rect rect, String label, boolean active, boolean enabled) {
            if (rect == null) return;
            box(rect, false, active);
            int color = !enabled ? muted() : active ? accent() : text();
            label(new Rect(rect.x() + 3, rect.y(), rect.w() - 6, rect.h()), label, color, TextAlign.CENTER);
        }
    }

    private static Map<String, Object> data(UiResult result) {
        if (result == null || !(result.data() instanceof Map<?, ?> raw)) return Map.of();
        LinkedHashMap<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) copy.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return copy;
    }

    private static String str(Object value) { return value == null ? "" : String.valueOf(value); }

    private static String nonBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
