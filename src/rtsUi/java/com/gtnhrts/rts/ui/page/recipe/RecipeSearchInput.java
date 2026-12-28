package com.gtnhrts.rts.ui.page.recipe;

import com.gtnhrts.rts.ui.kit.widget.TextInputModel;
import java.util.Optional;

/** P106 TEXT_FIELD model with an injected-tick debounce. Never reads a wall clock or global keys. */
public final class RecipeSearchInput {
    public static final int DEBOUNCE_TICKS = 4;
    public static final int MAX_QUERY_LENGTH = 128;
    public static final String PLACEHOLDER_KEY = "rts.ui.recipe.search.placeholder";

    public record Query(long seq, String text) {
    }

    private final TextInputModel model = new TextInputModel(MAX_QUERY_LENGTH, false, PLACEHOLDER_KEY);
    private boolean focused;
    private long dueTick = -1L;
    private long lastTick;
    private long nextSeq;

    public TextInputModel model() {
        return model;
    }

    public String text() {
        return model.text();
    }

    public boolean focused() {
        return focused;
    }

    public boolean composing() {
        return model.composing() || !model.preedit().isEmpty();
    }

    public boolean focus(long tick) {
        lastTick = Math.max(0L, tick);
        if (focused) return false;
        focused = true;
        return true;
    }

    public boolean blur() {
        if (!focused && !composing()) return false;
        focused = false;
        dueTick = -1L;
        model.cancelPreedit();
        return true;
    }

    /**
     * Sets text from a UI draft (tab switch/rehydration). Any non-composing change schedules the
     * debounce; no query is sent here.
     */
    public boolean setText(String text, long tick) {
        lastTick = Math.max(0L, tick);
        String old = model.text();
        model.setText(text == null ? "" : text);
        if (old.equals(model.text())) return false;
        dueTick = model.text().isEmpty() || composing() ? -1L : lastTick + DEBOUNCE_TICKS;
        return true;
    }

    /** Inserts a committed character/text once. Composing text is not inserted here. */
    public boolean insertText(String text, long tick) {
        lastTick = Math.max(0L, tick);
        if (text == null || text.isEmpty() || composing()) return false;
        boolean changed = model.insert(text);
        if (changed) dueTick = model.text().isEmpty() ? -1L : lastTick + DEBOUNCE_TICKS;
        return changed;
    }

    public boolean preedit(String text, long tick) {
        lastTick = Math.max(0L, tick);
        String value = text == null ? "" : text;
        model.setPreedit(value);
        model.setComposing(!value.isEmpty());
        dueTick = -1L;
        return !value.isEmpty();
    }

    /** Composing Enter only commits the preedit into the field; it neither sends nor schedules a query. */
    public boolean commitComposition() {
        if (!composing()) return false;
        String committed = model.commitPreedit();
        model.insert(committed);
        dueTick = -1L;
        return true;
    }

    /** Esc during composition cancels preedit only. */
    public boolean cancelComposition() {
        if (!composing() && model.preedit().isEmpty()) return false;
        model.cancelPreedit();
        dueTick = -1L;
        return true;
    }

    /** Debounce: only when due and non-composing; increments request sequence exactly once. */
    public Optional<Query> takeDue(long tick) {
        lastTick = Math.max(lastTick, tick);
        if (!focused || composing() || dueTick < 0L || tick < dueTick) return Optional.empty();
        dueTick = -1L;
        return Optional.of(new Query(++nextSeq, model.text()));
    }

    /** Plain non-composing Enter triggers the current query once, bypassing remaining debounce. */
    public Optional<Query> submitNow(long tick) {
        lastTick = Math.max(lastTick, tick);
        if (composing()) return Optional.empty();
        dueTick = -1L;
        return Optional.of(new Query(++nextSeq, model.text()));
    }

    public void retryDue(long tick) {
        lastTick = Math.max(0L, tick);
        if (focused && !composing()) dueTick = lastTick;
    }

    public boolean due() {
        return dueTick >= 0L;
    }

    public long dueTick() {
        return dueTick;
    }

    public long lastTick() {
        return lastTick;
    }

    public long issuedSequence() {
        return nextSeq;
    }
}
