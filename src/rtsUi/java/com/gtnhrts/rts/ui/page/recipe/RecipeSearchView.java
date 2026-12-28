package com.gtnhrts.rts.ui.page.recipe;

import com.gtnhrts.rts.api.ui.SearchItem;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

/**
 * Read-only P076 result projection. Order/score/names come from the port unchanged; this class only
 * drops duplicate keys (first wins), tracks request sequence/revision, and distinguishes absence
 * of proof (FAILED/BUILDING/UNAVAILABLE) from a successful empty result.
 */
public final class RecipeSearchView {
    public static final String CODE_UNAVAILABLE = "RTS-UI-010";

    public enum Status {
        IDLE,
        READY,
        EMPTY,
        BUILDING,
        FAILED,
        UNAVAILABLE
    }

    public enum SourceStatus {
        READY,
        BUILDING,
        FAILED,
        UNAVAILABLE
    }

    public record SearchResult(SourceStatus status, List<SearchItem> items, boolean truncated, String revision,
            long querySeq, String detailCode) {
        public SearchResult {
            Objects.requireNonNull(status, "status");
            items = List.copyOf(Objects.requireNonNull(items, "items"));
            revision = revision == null ? "" : revision;
            detailCode = detailCode == null ? "" : detailCode;
        }
    }

    @FunctionalInterface
    public interface SearchPort {
        SearchResult search(String query, long querySeq, String revision);
    }

    private final RecipeSearchInput input;
    private final SearchPort port;
    private Status status = Status.IDLE;
    private SourceStatus sourceStatus = SourceStatus.UNAVAILABLE;
    private List<SearchItem> items = List.of();
    private boolean truncated;
    private boolean previousResultsShown;
    private String errorCode = "";
    private String lastQuery = "";
    private long lastAppliedSeq;
    private String appliedRevision = "";
    private String expectedRevision = "";
    private String detailCode = "";

    public RecipeSearchView(SearchPort port) {
        this(new RecipeSearchInput(), port);
    }

    public RecipeSearchView(RecipeSearchInput input, SearchPort port) {
        this.input = Objects.requireNonNull(input, "input");
        this.port = Objects.requireNonNull(port, "port");
    }

    public RecipeSearchInput input() {
        return input;
    }

    public Status status() {
        return status;
    }

    public SourceStatus sourceStatus() {
        return sourceStatus;
    }

    /** Items are always in P076-returned order; empty list is meaningful only when status==EMPTY. */
    public List<SearchItem> items() {
        return items;
    }

    public boolean truncated() {
        return truncated;
    }

    public boolean showingPreviousResults() {
        return previousResultsShown;
    }

    public String errorCode() {
        return errorCode;
    }

    public String detailCode() {
        return detailCode;
    }

    public String lastQuery() {
        return lastQuery;
    }

    public long lastAppliedSeq() {
        return lastAppliedSeq;
    }

    public long pendingSequence() {
        return input.issuedSequence();
    }

    public void focus(long tick) {
        input.focus(tick);
    }

    public void blur() {
        input.blur();
    }

    public void observeRevision(String revision) {
        if (revision != null) expectedRevision = revision;
    }

    /** Called on text/preedit changes; only non-composing text schedules the 4-tick debounce. */
    public boolean onTextInput(String text, long tick, RecipeViewState state) {
        boolean changed = input.insertText(text, tick);
        if (state != null && changed) state.setQueryDraft(input.text(), tick);
        return changed;
    }

    public boolean onPreedit(String text, long tick) {
        return input.preedit(text, tick);
    }

    public boolean commitComposition() {
        return input.commitComposition();
    }

    public boolean cancelComposition() {
        return input.cancelComposition();
    }

    public boolean applyDraft(String draft, long tick, RecipeViewState state) {
        boolean changed = input.setText(draft, tick);
        if (state != null) state.setQueryDraft(input.text(), tick);
        return changed;
    }

    /** Advances only the injected tick; no wall clock/sleep/background search. */
    public boolean onTick(long tick, RecipeViewState state) {
        if (state != null) observeRevision(state.revision());
        java.util.Optional<RecipeSearchInput.Query> due = input.takeDue(tick);
        if (due.isEmpty()) return false;
        issue(due.get());
        return true;
    }

    /** Non-composing Enter/retry explicit call; requests exactly one new sequence. */
    public boolean submitNow(long tick, RecipeViewState state) {
        if (state != null) observeRevision(state.revision());
        java.util.Optional<RecipeSearchInput.Query> now = input.submitNow(tick);
        if (now.isEmpty()) return false;
        issue(now.get());
        return true;
    }

    public void requestRetry(long tick) {
        input.retryDue(tick);
    }

    private void issue(RecipeSearchInput.Query query) {
        lastQuery = query.text();
        SearchResult result;
        try {
            result = port.search(query.text(), query.seq(), expectedRevision);
        } catch (RuntimeException failure) {
            result = null;
        }
        if (result == null) {
            failWith(SourceStatus.UNAVAILABLE, detailCode);
            return;
        }
        // Late results for a superseded sequence or older revision are discarded without touching
        // the newer query's items/status.
        if (result.querySeq() != query.seq() || result.querySeq() < lastAppliedSeq) return;
        if (!expectedRevision.isEmpty() && !expectedRevision.equals(result.revision())) {
            if (result.revision().compareTo(expectedRevision) < 0) return;
        }
        if (!appliedRevision.isEmpty() && result.revision().compareTo(appliedRevision) < 0) return;
        sourceStatus = result.status();
        detailCode = result.detailCode();
        switch (result.status()) {
            case READY -> {
                LinkedHashMap<String, SearchItem> unique = new LinkedHashMap<>();
                for (SearchItem item : result.items()) {
                    if (item != null && unique.putIfAbsent(item.key(), item) == null) {
                        // Preserve the port's original list and score exactly; no sort or rounding.
                    }
                }
                items = List.copyOf(unique.values());
                truncated = result.truncated();
                lastAppliedSeq = query.seq();
                appliedRevision = result.revision();
                previousResultsShown = false;
                errorCode = "";
                // An empty list is proof of "no match" only when the source did not truncate
                // its result.  A truncated READY result is still READY, not EMPTY.
                status = items.isEmpty() && !truncated ? Status.EMPTY : Status.READY;
            }
            case BUILDING -> {
                lastAppliedSeq = query.seq();
                errorCode = RecipeSearchView.CODE_UNAVAILABLE;
                truncated = false;
                previousResultsShown = !items.isEmpty();
                status = Status.BUILDING;
            }
            case FAILED, UNAVAILABLE -> {
                lastAppliedSeq = query.seq();
                errorCode = result.detailCode().isEmpty() ? RecipeSearchView.CODE_UNAVAILABLE : result.detailCode();
                truncated = false;
                previousResultsShown = !items.isEmpty();
                status = result.status() == SourceStatus.FAILED ? Status.FAILED : Status.UNAVAILABLE;
            }
        }
    }

    private void failWith(SourceStatus source, String detail) {
        sourceStatus = source;
        errorCode = CODE_UNAVAILABLE;
        truncated = false;
        previousResultsShown = !items.isEmpty();
        status = source == SourceStatus.FAILED ? Status.FAILED : Status.UNAVAILABLE;
        detailCode = detail == null ? "" : detail;
        lastAppliedSeq = input.issuedSequence();
    }

    /** Called when leaving the page: no pending sequence, no held NEI/private key, no stale result. */
    public void resetForLeave() {
        input.blur();
        input.setText("", input.lastTick());
        items = List.of();
        status = Status.IDLE;
        sourceStatus = SourceStatus.UNAVAILABLE;
        truncated = false;
        previousResultsShown = false;
        errorCode = "";
        detailCode = "";
        lastQuery = "";
        appliedRevision = "";
        expectedRevision = "";
        lastAppliedSeq = input.issuedSequence();
    }

    public boolean isEmptyOnlyAfterSuccessfulEmptyResult() {
        return status == Status.EMPTY && sourceStatus == SourceStatus.READY && items.isEmpty() && !truncated;
    }

    /** Copies a test-facing result without sorting; convenience for adapters, no implementation import. */
    public static SearchResult result(SourceStatus status, List<SearchItem> items, boolean truncated,
            String revision, long seq) {
        return new SearchResult(status, items, truncated, revision, seq, "");
    }
}
