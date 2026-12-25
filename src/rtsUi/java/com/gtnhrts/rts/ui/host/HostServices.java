package com.gtnhrts.rts.ui.host;

import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.ui.UiState;
import com.gtnhrts.rts.ui.core.runtime.UiRuntime;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.Objects;

/** Whitelisted capabilities for P108; never exposes CommandBus, screens, task/world/storage ports or MC types. */
public final class HostServices {
    private final UiRuntime runtime; private final HostCommandBridge commands; private final ThemeStyle theme;
    private final TextMeasurer text; private final DiagnosticSink diagnostics;
    public HostServices(UiRuntime runtime, HostCommandBridge commands, ThemeStyle theme, TextMeasurer text, DiagnosticSink diagnostics) {
        this.runtime = Objects.requireNonNull(runtime); this.commands = Objects.requireNonNull(commands);
        this.theme = Objects.requireNonNull(theme); this.text = Objects.requireNonNull(text); this.diagnostics = Objects.requireNonNull(diagnostics);
    }
    public UiRuntime runtime() { return runtime; }
    public HostCommandBridge commands() { return commands; }
    public ThemeStyle theme() { return theme; }
    public TextMeasurer text() { return text; }
    public DiagnosticSink diagnostics() { return diagnostics; }
    public UiState state() { return runtime.state(); }
}
