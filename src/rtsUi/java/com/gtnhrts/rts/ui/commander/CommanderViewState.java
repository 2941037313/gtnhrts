package com.gtnhrts.rts.ui.commander;

import com.gtnhrts.rts.api.ui.PageId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Per-shell view model; navigation/back authority remains P104 Os navigation controller. No static fields. */
public final class CommanderViewState {
    public static final int MAX_HISTORY = 20;
    private PageId current; private int pagerIndex; private boolean commandBarOpen; private String draft = "";
    private final List<String> history = new ArrayList<>(); private String focusedTab = "";
    private Breakpoints.Mode breakpoint = Breakpoints.Mode.COMPACT; private double width = Breakpoints.MIN_WIDTH, height = Breakpoints.MIN_HEIGHT;
    public PageId current() { return current; } public void current(PageId value) { current = value; }
    public int pagerIndex() { return pagerIndex; } public void pagerIndex(int value) { pagerIndex = Math.max(0, value); }
    public boolean commandBarOpen() { return commandBarOpen; } public void commandBarOpen(boolean value) { commandBarOpen = value; }
    public String draft() { return draft; } public void draft(String value) { draft = value == null ? "" : value; }
    public String focusedTab() { return focusedTab; } public void focusedTab(String value) { focusedTab = value == null ? "" : value; }
    public Breakpoints.Mode breakpoint() { return breakpoint; } public double width() { return width; } public double height() { return height; }
    public void metrics(double w, double h, Breakpoints.Mode mode) { width = w; height = h; breakpoint = Objects.requireNonNull(mode); }
    public List<String> history() { return List.copyOf(history); }
    /** History stores only the command verb, never arguments/tokens. */
    public void addHistoryVerb(String verb) { if (verb == null || verb.isBlank()) return; String v = verb.trim(); if (!history.isEmpty() && history.get(history.size() - 1).equals(v)) return; history.add(v); while (history.size() > MAX_HISTORY) history.remove(0); }
    public void setHistory(List<String> values) { history.clear(); if (values != null) for (String v : values) if (v != null) addHistoryVerb(v); }
}
