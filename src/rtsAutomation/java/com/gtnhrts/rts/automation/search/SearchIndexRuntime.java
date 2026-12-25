package com.gtnhrts.rts.automation.search;

import com.gtnhrts.rts.api.ui.SearchItem;
import com.gtnhrts.rts.autocore.search.PinyinInitialProvider;
import com.gtnhrts.rts.autocore.search.SearchDiagnostic;
import com.gtnhrts.rts.autocore.search.SearchIndex;
import com.gtnhrts.rts.autocore.search.SearchIndexBuilder;
import com.gtnhrts.rts.autocore.search.SearchIndexSource;
import com.gtnhrts.rts.autocore.search.SearchIndexStatus;
import com.gtnhrts.rts.autocore.search.SearchQuery;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Non-blocking, revisioned index owner. request methods only schedule work on the injected
 * executor; stale completions never overwrite a newer request. During a build queries return an
 * empty list with status BUILDING (never a false "no objects"). Failure keeps lastGood and exposes
 * a FAILED snapshot + diagnostic; closing prevents further publication.
 */
public final class SearchIndexRuntime implements AutoCloseable {
    private final Executor executor;
    private final Supplier<SearchIndexSource> sourceSupplier;
    private final PinyinInitialProvider pinyin;
    private final Consumer<SearchDiagnostic> diagnostics;
    private final Object lock = new Object();
    private SearchIndex visible = SearchIndex.building(0);
    private SearchIndex lastGood;
    private long latestRequested = -1L;
    private boolean closed;

    public SearchIndexRuntime(Executor executor, Supplier<SearchIndexSource> sourceSupplier) {
        this(executor, sourceSupplier, PinyinInitialProvider.EMPTY, diagnostic -> { });
    }

    public SearchIndexRuntime(Executor executor, Supplier<SearchIndexSource> sourceSupplier,
            PinyinInitialProvider pinyin, Consumer<SearchDiagnostic> diagnostics) {
        this.executor = Objects.requireNonNull(executor, "executor");
        this.sourceSupplier = Objects.requireNonNull(sourceSupplier, "sourceSupplier");
        this.pinyin = Objects.requireNonNull(pinyin, "pinyin");
        this.diagnostics = diagnostics == null ? diagnostic -> { } : diagnostics;
    }

    public boolean requestRebuild(long revision) {
        return request(revision, null);
    }

    public boolean requestIncremental(long revision, Set<String> changedKinds) {
        if (changedKinds == null || changedKinds.isEmpty()) {
            throw new IllegalArgumentException("changedKinds must be non-empty");
        }
        return request(revision, Set.copyOf(changedKinds));
    }

    private boolean request(long revision, Set<String> changedKinds) {
        synchronized (lock) {
            if (closed || revision <= latestRequested) {
                return false;
            }
            latestRequested = revision;
            visible = SearchIndex.building(revision);
            try {
                executor.execute(() -> build(revision, changedKinds));
                return true;
            } catch (RuntimeException rejected) {
                visible = SearchIndex.failed(revision, List.of(new SearchDiagnostic(
                        SearchDiagnostic.CODE_BUILD_FAILED, SearchDiagnostic.KEY_BUILD_FAILED, "executor-rejected")));
                emit(visible.diagnostics());
                return false;
            }
        }
    }

    private void build(long revision, Set<String> changedKinds) {
        SearchIndex base;
        synchronized (lock) {
            if (closed || revision != latestRequested) {
                return;
            }
            base = lastGood;
        }
        try {
            SearchIndexSource source = sourceSupplier.get();
            if (source == null) {
                throw new IllegalStateException("null search source");
            }
            SearchIndex built = changedKinds == null || base == null
                    ? SearchIndexBuilder.build(revision, source, pinyin)
                    : SearchIndexBuilder.incremental(base, revision, source, changedKinds, pinyin);
            synchronized (lock) {
                if (closed || revision != latestRequested) {
                    return;
                }
                visible = built;
                lastGood = built;
            }
            emit(built.diagnostics());
        } catch (RuntimeException failed) {
            SearchIndex broken = SearchIndex.failed(revision, List.of(new SearchDiagnostic(
                    SearchDiagnostic.CODE_BUILD_FAILED, SearchDiagnostic.KEY_BUILD_FAILED, "build-failed")));
            synchronized (lock) {
                if (closed || revision != latestRequested) {
                    return;
                }
                visible = broken;
            }
            emit(broken.diagnostics());
        }
    }

    private void emit(List<SearchDiagnostic> list) {
        for (SearchDiagnostic diagnostic : list) {
            try {
                diagnostics.accept(diagnostic);
            } catch (RuntimeException ignored) {
                // Diagnostics are best effort and never own index state.
            }
        }
    }

    public SearchIndex snapshot() {
        synchronized (lock) {
            return visible;
        }
    }

    /** Query convenience: returns empty unless the current snapshot is READY. */
    public List<SearchItem> search(SearchQuery query) {
        return snapshot().search(query);
    }

    public Optional<SearchIndex> lastGood() {
        synchronized (lock) {
            return Optional.ofNullable(lastGood);
        }
    }

    public boolean isBuilding() {
        return snapshot().status() == SearchIndexStatus.BUILDING;
    }

    @Override
    public void close() {
        synchronized (lock) {
            closed = true;
        }
    }
}
