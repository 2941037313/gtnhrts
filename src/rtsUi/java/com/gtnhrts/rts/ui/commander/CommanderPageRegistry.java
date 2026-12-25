package com.gtnhrts.rts.ui.commander;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.ui.core.runtime.PageRegistry;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Page contributions with stable builtin ordering; duplicate/illegal contributions are RTS-MOD-010. */
public final class CommanderPageRegistry {
    private static final List<String> BUILTINS = List.of("home", "tasks", "recipe", "storage", "build", "settings");
    private final Map<PageId,CommanderPage> pages = new LinkedHashMap<>(); private final Set<PageId> hidden = new LinkedHashSet<>();
    private DiagnosticSink diagnostics = event -> { };
    public CommanderPageRegistry() { register(new HomePage()); }
    public synchronized void attachDiagnostics(DiagnosticSink sink) { diagnostics = Objects.requireNonNull(sink); }
    public synchronized boolean register(CommanderPage page) {
        if (page == null || page.page() == null) { diag(page == null ? "null" : "nullPageId"); return false; }
        String id = page.page().value();
        if (!PageRegistry.isValidPageId(id) || pages.containsKey(page.page())) { diag(id); return false; }
        // Fixed builtin pages other than home may be contributed by their owning packages; home is always P108's.
        if (BUILTINS.contains(id) && !id.equals("home")) { /* allowed official contribution */ }
        pages.put(page.page(), page); return true;
    }
    public synchronized boolean registerContributed(CommanderPage page, boolean authorized) { if (!authorized) { diag(page == null ? "unauthorized" : page.page().value()); return false; } return register(page); }
    public synchronized boolean unregister(PageId page) { if (page == null || "home".equals(page.value())) return false; CommanderPage removed = pages.remove(page); hidden.remove(page); if (removed != null) { try { removed.dispose(); } catch (RuntimeException ignored) { } return true; } return false; }
    public synchronized Optional<CommanderPage> find(PageId page) { return Optional.ofNullable(pages.get(page)); }
    public synchronized boolean contains(PageId page) { return page != null && pages.containsKey(page) && !hidden.contains(page); }
    public synchronized boolean setEnabled(PageId page, boolean enabled) { if (page == null || !pages.containsKey(page) || "home".equals(page.value())) return false; if (enabled) hidden.remove(page); else hidden.add(page); return true; }
    public synchronized List<CommanderPage> visiblePages() {
        List<CommanderPage> list = new ArrayList<>(); for (Map.Entry<PageId,CommanderPage> e : pages.entrySet()) if (!hidden.contains(e.getKey())) list.add(e.getValue());
        list.sort(Comparator.comparingInt((CommanderPage p) -> rank(p.page())).thenComparingInt(CommanderPage::order).thenComparing(p -> p.page().value())); return List.copyOf(list);
    }
    public static int rank(PageId page) { int i = BUILTINS.indexOf(page.value()); return i < 0 ? BUILTINS.size() : i; }
    private void diag(String page) {
        try { diagnostics.emit(new DiagnosticEvent(0L, 0L, "ui.commander", "RTS-MOD-010", Severity.WARN, "rts.ui.commander.command.rejected", "ui-commander", Map.of("page", page == null ? "" : page), null, null)); } catch (RuntimeException ignored) { }
    }
}
