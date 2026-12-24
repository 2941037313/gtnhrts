package com.gtnhrts.rts.test.core.command.testkit;

import com.gtnhrts.rts.core.command.StatusSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Live-row supplier for status tests, with optional injected failure. */
public final class FakeStatusSource implements StatusSource {

    private List<StatusRow> rows;
    private boolean failing;
    private int reads;

    public FakeStatusSource(StatusRow... rows) {
        this(List.of(rows));
    }

    public FakeStatusSource(List<StatusRow> rows) {
        this.rows = List.copyOf(Objects.requireNonNull(rows, "rows"));
    }

    public void setRows(List<StatusRow> replacement) {
        this.rows = List.copyOf(Objects.requireNonNull(replacement, "replacement"));
    }

    public void setFailing(boolean value) {
        this.failing = value;
    }

    public int reads() {
        return reads;
    }

    @Override
    public List<StatusRow> rows() {
        reads++;
        if (failing) {
            throw new IllegalStateException("injected status source failure");
        }
        return new ArrayList<>(rows);
    }
}
