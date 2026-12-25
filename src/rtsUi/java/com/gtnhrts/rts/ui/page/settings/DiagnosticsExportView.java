package com.gtnhrts.rts.ui.page.settings;

import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.ui.UiCommand;
import com.gtnhrts.rts.core.diag.Redactor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Export preview/selection model. It never writes exports or uploads; actual redaction/export is
 * P010's service boundary. Preview values are obtained through real Redactor before leaving UI.
 */
public final class DiagnosticsExportView {
    public static final long DEFAULT_MAX_BYTES = 8L * 1024L * 1024L;
    private static final List<String> SECTIONS = List.of("events", "failures", "config", "modules", "manifest");
    private static final List<String> REDACTED = List.of("tokens", "keys", "serverAddresses", "playerData", "chat", "seeds", "coordinates");
    public record ExportPreview(List<ExportRow> rows, long selectedBytes, long maxBytes, boolean overLimit, boolean previewReady) {
        public ExportPreview { rows = List.copyOf(rows); if (selectedBytes < 0 || maxBytes <= 0) throw new IllegalArgumentException("preview size"); }
    }
    public record ExportDecision(boolean allowed, boolean confirmationRequired, String commandType, Map<String,Object> args, String code, String messageKey) {
        public ExportDecision { args = Map.copyOf(args); code = code == null ? "" : code; messageKey = messageKey == null ? "" : messageKey; }
    }
    private final Redactor redactor; private final long maxBytes;
    private final LinkedHashMap<String,Boolean> selected = new LinkedHashMap<>(); private final LinkedHashMap<String,Long> sizes = new LinkedHashMap<>();
    private boolean previewReady;
    public DiagnosticsExportView(Redactor redactor) { this(redactor, DEFAULT_MAX_BYTES); }
    public DiagnosticsExportView(Redactor redactor, long maxBytes) {
        this.redactor = Objects.requireNonNull(redactor); if (maxBytes <= 0L) throw new IllegalArgumentException("maxBytes"); this.maxBytes = maxBytes;
        for (String s : SECTIONS) { selected.put(s, true); sizes.put(s, 0L); }
    }
    public void setSelected(String kind, boolean on) { if (!selected.containsKey(kind)) throw new IllegalArgumentException("unknown export section"); selected.put(kind, on); }
    public void setSize(String kind, long bytes) { if (!sizes.containsKey(kind) || bytes < 0L) throw new IllegalArgumentException("export size"); sizes.put(kind, bytes); }
    public void markPreviewReady(boolean ready) { previewReady = ready; }
    public ExportPreview preview() {
        List<ExportRow> rows = new ArrayList<>(); long total = 0L;
        for (String kind : SECTIONS) { long size = sizes.get(kind); boolean on = selected.get(kind); if (on) total = total > Long.MAX_VALUE - size ? Long.MAX_VALUE : total + size; rows.add(new ExportRow(kind, on, size, REDACTED)); }
        return new ExportPreview(rows, total, maxBytes, total > maxBytes, previewReady);
    }
    /** All preview fields pass P010's actual redactor; invalid/sensitive keys are dropped/masked. */
    public Map<String,String> safeFieldPreview(Map<String,String> rawFields) { return redactor.redactFields(rawFields); }
    public Map<String,Object> safeConfigPreview(Map<String,Object> rawConfig) { return redactor.redactConfig(rawConfig); }
    public ExportDecision requestExport(boolean confirmed) {
        ExportPreview p = preview();
        List<String> kinds = new ArrayList<>(); for (ExportRow row : p.rows()) if (row.selected()) kinds.add(row.kind());
        if (kinds.isEmpty()) return new ExportDecision(false, false, "", Map.of(), "RTS-UI-003", "rts.ui.settings.export.none");
        if (p.overLimit()) return new ExportDecision(false, false, "", Map.of(), "RTS-UI-009", "rts.ui.settings.export.tooLarge");
        if (!p.previewReady()) return new ExportDecision(false, false, "", Map.of(), "RTS-UI-003", "rts.ui.settings.export.previewRequired");
        if (!confirmed) return new ExportDecision(false, true, "", Map.of(), "", "rts.ui.settings.export.confirm");
        LinkedHashMap<String,Object> args = new LinkedHashMap<>(); args.put("mode", "redacted"); args.put("sections", String.join(",", kinds)); args.put("preview", "true"); args.put("confirm", "true");
        return new ExportDecision(true, false, "rts.diag.export", args, "", "");
    }
    public UiCommand command(String requestId, boolean confirmed) {
        ExportDecision d = requestExport(confirmed); if (!d.allowed()) throw new IllegalStateException("export not allowed: " + d.code());
        return new UiCommand(Objects.requireNonNull(requestId), CommandOrigin.PLAYER_UI, d.commandType(), d.args(), null, false);
    }
}
