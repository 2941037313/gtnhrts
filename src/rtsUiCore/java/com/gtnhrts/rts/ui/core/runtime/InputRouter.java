package com.gtnhrts.rts.ui.core.runtime;

import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.api.ui.UiInputReply;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Single-owner UI input router. Priority: IME > text focus > layers > NEI > page > world; AUTOMATION_GUARD never enters. */
public final class InputRouter {
    public record Context(ImeState ime, LayerStack layers, FocusManager focus, boolean pageOpen) {}
    private final LayerStack layers; private final FocusManager focus; private final ImeState ime;
    private final DiagnosticSink diagnostics; private final BooleanSupplier pageOpen;
    private final Map<InputOwner, InputConsumer> consumers = new EnumMap<>(InputOwner.class);
    private boolean pressed, dragging, hover, captured, releasePending;

    public InputRouter(LayerStack layers, FocusManager focus, ImeState ime, DiagnosticSink diagnostics, BooleanSupplier pageOpen) {
        this.layers = Objects.requireNonNull(layers); this.focus = Objects.requireNonNull(focus); this.ime = Objects.requireNonNull(ime);
        this.diagnostics = Objects.requireNonNull(diagnostics); this.pageOpen = Objects.requireNonNull(pageOpen);
    }
    public boolean registerConsumer(InputOwner owner, InputConsumer consumer) {
        Objects.requireNonNull(owner); Objects.requireNonNull(consumer);
        if (owner == InputOwner.AUTOMATION_GUARD || owner == InputOwner.WORLD) return false;
        consumers.put(owner, consumer); return true;
    }
    public boolean unregisterConsumer(InputOwner owner) { return owner != null && consumers.remove(owner) != null; }
    public boolean hasConsumer(InputOwner owner) { return consumers.containsKey(owner); }
    public boolean pressed() { return pressed; } public boolean dragging() { return dragging; } public boolean hover() { return hover; }
    public boolean pointerCaptured() { return captured; } public boolean releasePointerPending() { return releasePending; }

    public void clearPointerAndComposition() {
        pressed = false; dragging = false; hover = false; captured = false; releasePending = true; ime.clear();
    }
    public void onFocusLost() { clearPointerAndComposition(); }
    public void onPageChanged() { clearPointerAndComposition(); }
    public void onScreenClosed() { clearPointerAndComposition(); }
    public void onModalOpened() { clearPointerAndComposition(); }
    public void onEmergencyStop() { clearPointerAndComposition(); }

    public UiInputReply onInput(UiInputEvent event) {
        Objects.requireNonNull(event, "event");
        if (event.kind() == UiInputKind.FOCUS_LOST) clearPointerAndComposition(); else ime.observe(event);
        InputOwner owner;
        if (ime.isComposing()) owner = InputOwner.IME_COMPOSING;
        else if (focus.isTextInputFocused()) owner = InputOwner.TEXT_FIELD;
        else { var layer = layers.topInputOwner(); if (layer.isPresent()) owner = layer.get();
            else if (consumers.containsKey(InputOwner.NEI)) owner = InputOwner.NEI;
            else if (pageOpen.getAsBoolean()) owner = InputOwner.PAGE; else owner = InputOwner.WORLD; }
        InputConsumer consumer = consumers.get(owner);
        UiInputReply raw = null;
        if (consumer != null) { try { raw = consumer.handle(owner, event, new Context(ime, layers, focus, pageOpen.getAsBoolean())); } catch (RuntimeException failure) { raw = null; } }
        if (raw == null) {
            if (owner == InputOwner.WORLD) {
                UiInputReply reply = new UiInputReply(false, InputOwner.WORLD, false, false, false, releasePending, false);
                releasePending = false; return reply;
            }
            RuntimeDiag.emit(diagnostics, "RTS-UI-003", "rts.ui.runtime.requestPending", RuntimeDiag.fields("owner", owner.name()));
            UiInputReply reply = new UiInputReply(false, owner, true, true, false, releasePending, false);
            releasePending = false;
            if (ime.isComposing() && event.kind() == UiInputKind.KEY_DOWN && (event.keyCode() == ImeState.KEY_ENTER || event.keyCode() == ImeState.KEY_ESCAPE)) ime.clear();
            return reply;
        }
        boolean handled = raw.handled();
        if (handled) {
            switch (event.kind()) {
                case MOUSE_DOWN -> { pressed = true; dragging = true; hover = true; }
                case MOUSE_UP -> { pressed = false; dragging = false; }
                case MOUSE_MOVE -> { hover = true; if (pressed) dragging = true; }
                default -> { }
            }
        }
        if (raw.releasePointer()) { pressed = false; dragging = false; captured = false; releasePending = true; }
        if (raw.capturePointer()) captured = true;
        if (!handled && owner != InputOwner.WORLD && raw.blockWorld()) {
            RuntimeDiag.emit(diagnostics, "RTS-UI-003", "rts.ui.runtime.requestPending", RuntimeDiag.fields("owner", owner.name()));
        }
        if (ime.isComposing() && owner == InputOwner.IME_COMPOSING && event.kind() == UiInputKind.KEY_DOWN
                && (event.keyCode() == ImeState.KEY_ENTER || event.keyCode() == ImeState.KEY_ESCAPE)) ime.clear();
        boolean release = releasePending || raw.releasePointer(); releasePending = false;
        return new UiInputReply(raw.handled(), owner, raw.stopPropagation(), raw.blockWorld(), raw.capturePointer(), release, raw.requestTextFocus());
    }
}
