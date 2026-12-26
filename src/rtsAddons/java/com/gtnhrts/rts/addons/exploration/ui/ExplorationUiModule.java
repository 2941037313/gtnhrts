package com.gtnhrts.rts.addons.exploration.ui;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.ui.OverlayKind;
import com.gtnhrts.rts.api.ui.PageId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Optional module controller, default OFF. Registers neutral page/overlay/command descriptors only
 * through an injected P114 adapter port; no real P114/RtsContext is referenced because rtsAddons
 * cannot depend on rtsUi. Disabled/uninstalled starts no timers, scans or background work.
 */
public final class ExplorationUiModule {
    public static final ModuleId MODULE_ID = new ModuleId("exploration.ui");
    public static final PageId MAP_PAGE_ID = new PageId("rts.exploration.ui.map");
    public static final PageId SCAN_PAGE_ID = new PageId("rts.exploration.ui.scan");

    public enum State {
        DISABLED,
        BLOCKED,
        ACTIVE
    }

    public record PageDescriptor(ModuleId owner, PageId page, String titleKey, int order, int priority,
            Object pageObject) {
        public PageDescriptor {
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(page, "page");
            Objects.requireNonNull(titleKey, "titleKey");
            Objects.requireNonNull(pageObject, "pageObject");
        }
    }

    public record CommandDescriptor(String type, ModuleId owner, String labelKey, List<String> argKeys,
            boolean dangerous, boolean requiresConfirm) {
        public CommandDescriptor {
            if (type == null || type.isBlank()) throw new IllegalArgumentException("command type required");
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(labelKey, "labelKey");
            argKeys = List.copyOf(Objects.requireNonNull(argKeys, "argKeys"));
        }
    }

    public record OverlayDescriptor(String id, ModuleId owner, OverlayKind kind, double zOrder,
            boolean passThrough, Supplier<Map<String, Object>> data) {
        public OverlayDescriptor {
            if (id == null || id.isBlank()) throw new IllegalArgumentException("overlay id required");
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(data, "data");
            if (!Double.isFinite(zOrder)) throw new IllegalArgumentException("zOrder must be finite");
            if (passThrough && kind != OverlayKind.HUD) {
                throw new IllegalArgumentException("passThrough is only legal for HUD overlays");
            }
        }

        /** Safe copy from the neutral contribution; rejects unsafe primitives via its constructor. */
        public Map<String, Object> snapshot() {
            Map<String, Object> map = data.get();
            if (map == null) return Map.of();
            // Validate through the same data rules without registering or mutating anything.
            return new ExplorationOverlayContribution(id, owner, kind, zOrder, passThrough, map).data();
        }
    }

    public interface RegistrationPort {
        boolean registerPage(PageDescriptor descriptor);

        void unregisterPage(PageId page);

        boolean registerOverlay(OverlayDescriptor descriptor);

        void unregisterOverlay(String id);

        boolean registerCommand(CommandDescriptor descriptor);

        void unregisterCommand(String type);
    }

    private final RegistrationPort port;
    private final Supplier<List<ExplorationOverlayContribution>> overlays;
    private final ExplorationMapPage mapPage;
    private final ExplorationScanPage scanPage;
    private final DiagnosticSink diagnostics;
    private final AtomicLong diagnosticsSeq = new AtomicLong();
    private final Set<String> registeredOverlays = new LinkedHashSet<>();
    private State state = State.DISABLED;

    public ExplorationUiModule(RegistrationPort port, Supplier<List<ExplorationOverlayContribution>> overlays,
            ExplorationMapPage mapPage, ExplorationScanPage scanPage, DiagnosticSink diagnostics) {
        this.port = Objects.requireNonNull(port, "port");
        this.overlays = Objects.requireNonNull(overlays, "overlays");
        this.mapPage = Objects.requireNonNull(mapPage, "mapPage");
        this.scanPage = Objects.requireNonNull(scanPage, "scanPage");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    public synchronized State state() {
        return state;
    }

    public boolean enabled() {
        return state == State.ACTIVE;
    }

    public synchronized boolean setEnabled(boolean enable) {
        if (!enable) {
            uninstall();
            return true;
        }
        if (state == State.ACTIVE) return true;
        return install();
    }

    private boolean install() {
        List<PageDescriptor> pages = List.of(
                new PageDescriptor(MODULE_ID, MAP_PAGE_ID, ExplorationUiKeys.TITLE_MAP, 10, 10,
                        mapPage),
                new PageDescriptor(MODULE_ID, SCAN_PAGE_ID, ExplorationUiKeys.TITLE_SCAN, 20, 10,
                        scanPage));
        List<CommandDescriptor> commands = List.of(new CommandDescriptor(ExplorationActions.COMMAND_SCAN_REQUEST,
                MODULE_ID, ExplorationUiKeys.SCAN_REQUEST_ACTION,
                List.of("scope", "dimension", "minX", "minY", "minZ", "maxX", "maxY", "maxZ", "maxBlocks"), false,
                true));
        List<PageDescriptor> acceptedPages = new ArrayList<>();
        List<CommandDescriptor> acceptedCommands = new ArrayList<>();
        try {
            for (PageDescriptor page : pages) {
                if (port.registerPage(page)) acceptedPages.add(page);
                else {
                    rollback(acceptedPages, acceptedCommands);
                    state = State.BLOCKED;
                    emit("contribution-rejected", "page");
                    return false;
                }
            }
            for (CommandDescriptor command : commands) {
                if (port.registerCommand(command)) acceptedCommands.add(command);
                else {
                    rollback(acceptedPages, acceptedCommands);
                    state = State.BLOCKED;
                    emit("handler-unavailable", "command");
                    return false;
                }
            }
        } catch (RuntimeException failure) {
            rollback(acceptedPages, acceptedCommands);
            state = State.BLOCKED;
            emit("contribution-error", "exception");
            return false;
        }
        state = State.ACTIVE;
        return true;
    }

    private void rollback(List<PageDescriptor> pages, List<CommandDescriptor> commands) {
        for (int i = commands.size() - 1; i >= 0; i--) {
            try {
                port.unregisterCommand(commands.get(i).type());
            } catch (RuntimeException ignored) {
            }
        }
        for (int i = pages.size() - 1; i >= 0; i--) {
            try {
                port.unregisterPage(pages.get(i).page());
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void uninstall() {
        for (String id : new ArrayList<>(registeredOverlays)) {
            try {
                port.unregisterOverlay(id);
            } catch (RuntimeException ignored) {
            }
        }
        registeredOverlays.clear();
        if (state == State.ACTIVE) {
            try {
                port.unregisterCommand(ExplorationActions.COMMAND_SCAN_REQUEST);
            } catch (RuntimeException ignored) {
            }
            try {
                port.unregisterPage(MAP_PAGE_ID);
            } catch (RuntimeException ignored) {
            }
            try {
                port.unregisterPage(SCAN_PAGE_ID);
            } catch (RuntimeException ignored) {
            }
        }
        state = State.DISABLED;
    }

    /** Pulls only already-computed neutral overlay descriptors; never reads world or survey. */
    public synchronized void refreshOverlays() {
        if (state != State.ACTIVE) return;
        List<ExplorationOverlayContribution> next;
        try {
            List<ExplorationOverlayContribution> value = overlays.get();
            next = value == null ? List.of() : List.copyOf(value);
        } catch (RuntimeException failure) {
            emit("overlay-provider-error", "exception");
            next = List.of();
        }
        LinkedHashMap<String, ExplorationOverlayContribution> desired = new LinkedHashMap<>();
        for (ExplorationOverlayContribution contribution : next) {
            if (contribution == null || !contribution.owner().equals(MODULE_ID)) {
                emit("overlay-contribution-rejected", "owner");
                continue;
            }
            if (desired.putIfAbsent(contribution.id(), contribution) != null) {
                emit("overlay-contribution-rejected", "duplicate");
            }
        }
        for (String oldId : new ArrayList<>(registeredOverlays)) {
            if (desired.containsKey(oldId)) continue;
            try {
                port.unregisterOverlay(oldId);
            } catch (RuntimeException ignored) {
            }
            registeredOverlays.remove(oldId);
        }
        for (ExplorationOverlayContribution contribution : desired.values()) {
            if (registeredOverlays.contains(contribution.id())) continue;
            OverlayDescriptor descriptor = new OverlayDescriptor(contribution.id(), contribution.owner(),
                    contribution.kind(), contribution.zOrder(), contribution.passThrough(), () -> {
                        List<ExplorationOverlayContribution> current = overlays.get();
                        if (current == null) return Map.of();
                        for (ExplorationOverlayContribution c : current) {
                            if (c != null && c.id().equals(contribution.id())) return c.data();
                        }
                        return Map.of();
                    });
            try {
                if (port.registerOverlay(descriptor)) registeredOverlays.add(contribution.id());
                else emit("overlay-register-rejected", contribution.kind().name());
            } catch (RuntimeException failure) {
                emit("overlay-register-error", contribution.kind().name());
            }
        }
    }

    private void emit(String token, String reason) {
        diagnostics.emit(new DiagnosticEvent(diagnosticsSeq.incrementAndGet(), 0L, "exploration.ui",
                ExplanationKeys.diag(token), token.contains("error") || token.contains("rejected")
                        || token.contains("unavailable") ? Severity.WARN : Severity.INFO,
                "exploration.ui.register", "exploration-ui", Map.of("reason", reason), null, null));
    }

    private static final class ExplanationKeys {
        static String diag(String token) {
            return ExplorationUiKeys.PREFIX + "diag." + token;
        }
    }
}
