package com.gtnhrts.rts.ui.host;

import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.ui.UiState;
import com.gtnhrts.rts.ui.core.runtime.UiRuntime;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.Objects;

/** Whitelisted capabilities for P108; never exposes CommandBus, screens, task/world/storage ports or MC types. */
public final class HostServices {
    private final UiRuntime runtime; private final HostCommandBridge commands; private ThemeStyle theme;
    private final TextMeasurer text; private final DiagnosticSink diagnostics;
    private final java.util.function.UnaryOperator<String> labels;
    public HostServices(UiRuntime runtime, HostCommandBridge commands, ThemeStyle theme, TextMeasurer text, DiagnosticSink diagnostics) {
        this(runtime, commands, theme, text, diagnostics, java.util.function.UnaryOperator.identity());
    }
    public HostServices(UiRuntime runtime, HostCommandBridge commands, ThemeStyle theme, TextMeasurer text,
            DiagnosticSink diagnostics, java.util.function.UnaryOperator<String> labels) {
        this.labels = Objects.requireNonNull(labels);
        this.runtime = Objects.requireNonNull(runtime); this.commands = Objects.requireNonNull(commands);
        this.theme = Objects.requireNonNull(theme); this.text = Objects.requireNonNull(text); this.diagnostics = Objects.requireNonNull(diagnostics);
    }
    public UiRuntime runtime() { return runtime; }
    public HostCommandBridge commands() { return commands; }
    public ThemeStyle theme() { return theme; }
    public void setTheme(ThemeStyle theme) { this.theme = Objects.requireNonNull(theme); }
    public TextMeasurer text() { return text; }
    public DiagnosticSink diagnostics() { return diagnostics; }
    public UiState state() { return runtime.state(); }
    public String label(String text) { return labels.apply(text); }
}
