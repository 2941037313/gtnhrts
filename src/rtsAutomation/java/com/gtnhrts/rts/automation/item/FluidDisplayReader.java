package com.gtnhrts.rts.automation.item;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.autocore.item.FluidDisplay;
import com.gtnhrts.rts.autocore.item.ItemDisplay;
import com.gtnhrts.rts.autocore.item.ItemDisplayKeys;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidStack;

/** Main-thread read-only fluid display fallback with bounded per-instance deduplication. */
public final class FluidDisplayReader {

    private static final int MAX_REMEMBERED = 256;
    private final DiagnosticSink diagnostics;
    private final LinkedHashSet<String> emitted = new LinkedHashSet<>();

    public FluidDisplayReader(DiagnosticSink diagnostics) {
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    public FluidDisplayReader() {
        this(event -> { });
    }

    public FluidDisplay read(FluidStack stack) {
        if (stack == null) {
            return unknown();
        }
        Fluid fluid = stack.getFluid();
        String name;
        try {
            name = fluid == null ? null : fluid.getName();
        } catch (RuntimeException failure) {
            name = null;
        }
        if (name == null || name.isEmpty()) {
            emitOnce("RTS-RES-003", "unknown-fluid", "unknown", ItemDisplayKeys.UNKNOWN_FLUID);
            return unknown();
        }
        String display;
        try {
            display = stack.getLocalizedName();
        } catch (Throwable failure) {
            if (failure instanceof ThreadDeath) {
                throw (ThreadDeath) failure;
            }
            emitOnce("RTS-MOD-011", "displayReadFailed", name, ItemDisplayKeys.FALLBACK);
            return fallback(name);
        }
        if (display == null || display.trim().isEmpty() || ItemDisplay.plain(display).trim().isEmpty()) {
            emitOnce("RTS-MOD-011", "emptyDisplayName", name, ItemDisplayKeys.FALLBACK);
            return fallback(name);
        }
        return new FluidDisplay(name, display, ItemDisplay.plain(display), name, true, "");
    }

    private static FluidDisplay unknown() {
        return new FluidDisplay("unknown", "unknown", "unknown", "unknown", false, ItemDisplayKeys.UNKNOWN_FLUID);
    }

    private static FluidDisplay fallback(String name) {
        return new FluidDisplay(name, name, name, name, false, ItemDisplayKeys.FALLBACK);
    }

    private void emitOnce(String code, String reason, String fluidName, String messageKey) {
        String dedup = code + "|" + fluidName + "|" + reason;
        if (!emitted.add(dedup)) {
            return;
        }
        if (emitted.size() > MAX_REMEMBERED) {
            Iterator<String> iterator = emitted.iterator();
            iterator.next();
            iterator.remove();
        }
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("fluid_name", fluidName);
        fields.put("reason", reason);
        fields.put("message_key", messageKey);
        try {
            diagnostics.emit(new DiagnosticEvent(0L, 0L, "automation.item", code, Severity.WARN, null,
                    "rts", fields, null, null));
        } catch (RuntimeException ignored) {
        }
    }
}
