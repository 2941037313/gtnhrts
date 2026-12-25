package com.gtnhrts.rts.autocore.search;

import com.gtnhrts.rts.api.ui.SearchItem;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Immutable search snapshot. search() is read-only and lock-free; any status other than READY
 * returns an empty list and callers must inspect status/diagnostics instead of treating it as
 * "no such object". Scores are deterministic and never depend on inventory or history.
 */
public final class SearchIndex {
    private final long revision;
    private final SearchIndexStatus status;
    final List<Entry> entries;
    private final List<SearchDiagnostic> diagnostics;

    SearchIndex(long revision, SearchIndexStatus status, List<Entry> entries, List<SearchDiagnostic> diagnostics) {
        if (revision < 0) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
        this.revision = revision;
        this.status = Objects.requireNonNull(status, "status");
        this.entries = List.copyOf(Objects.requireNonNull(entries, "entries"));
        this.diagnostics = List.copyOf(Objects.requireNonNull(diagnostics, "diagnostics"));
    }

    public static SearchIndex building(long revision) {
        return new SearchIndex(revision, SearchIndexStatus.BUILDING, List.of(),
                List.of(new SearchDiagnostic(SearchDiagnostic.CODE_BUILDING, SearchDiagnostic.KEY_BUILDING,
                        "index-building")));
    }

    public static SearchIndex failed(long revision, List<SearchDiagnostic> diagnostics) {
        List<SearchDiagnostic> issues = diagnostics == null || diagnostics.isEmpty()
                ? List.of(new SearchDiagnostic(SearchDiagnostic.CODE_BUILD_FAILED,
                        SearchDiagnostic.KEY_BUILD_FAILED, "build-failed")) : List.copyOf(diagnostics);
        return new SearchIndex(revision, SearchIndexStatus.FAILED, List.of(), issues);
    }

    public long revision() {
        return revision;
    }

    public SearchIndexStatus status() {
        return status;
    }

    public int size() {
        return entries.size();
    }

    public List<SearchDiagnostic> diagnostics() {
        return diagnostics;
    }

    public List<SearchItem> search(String text) {
        return search(SearchQuery.of(text));
    }

    /**
     * Exact-key match scores 1000 and pins the candidate. Otherwise every query token must match
     * some normalized name/form; exact=120, token/name prefix=90, substring=60, subsequence=25,
     * plus phrase bonus. Final order: score desc, key asc, kind asc; duplicates never exist.
     */
    public List<SearchItem> search(SearchQuery query) {
        if (query == null || status != SearchIndexStatus.READY) {
            return List.of();
        }
        List<String> tokens = SearchTokenizer.tokens(query.text());
        if (query.exactKey() == null && tokens.isEmpty()) {
            return List.of();
        }
        String phrase = SearchTokenizer.normalize(query.text());
        List<Scored> matches = new ArrayList<>();
        for (Entry entry : entries) {
            if (!query.kinds().isEmpty() && !query.kinds().contains(entry.kind)) {
                continue;
            }
            if (query.modFilter() != null && !query.modFilter().equals(entry.modId)) {
                continue;
            }
            double score;
            if (query.exactKey() != null) {
                if (!query.exactKey().equals(entry.key)) {
                    continue;
                }
                score = 1000.0d;
            } else {
                score = 0.0d;
                boolean all = true;
                for (String token : tokens) {
                    double best = best(token, entry.forms);
                    if (best <= 0.0d) {
                        all = false;
                        break;
                    }
                    score += best;
                }
                if (!all) {
                    continue;
                }
                if (entry.forms.contains(phrase) && !phrase.isEmpty()) {
                    score += 80.0d;
                } else if (!phrase.isEmpty() && entry.forms.stream().anyMatch(form -> form.startsWith(phrase))) {
                    score += 30.0d;
                }
            }
            matches.add(new Scored(entry, score));
        }
        matches.sort(Comparator.comparingDouble((Scored s) -> s.score).reversed()
                .thenComparing(s -> s.entry.key).thenComparing(s -> s.entry.kind));
        int count = Math.min(query.limit(), matches.size());
        List<SearchItem> result = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            Scored scored = matches.get(index);
            Entry e = scored.entry;
            result.add(new SearchItem(e.key, e.kind, e.publicNames, e.modId, e.iconKey, e.badgeKey,
                    scored.score));
        }
        return Collections.unmodifiableList(result);
    }

    private static double best(String token, List<String> forms) {
        double best = 0.0d;
        for (String form : forms) {
            if (form.equals(token)) {
                return 120.0d;
            }
            if (form.startsWith(token)) {
                best = Math.max(best, 90.0d);
            } else if (form.contains(token)) {
                best = Math.max(best, 60.0d);
            } else if (token.length() >= 5 && subsequence(token, form)) {
                best = Math.max(best, 25.0d);
            }
        }
        return best;
    }

    private static boolean subsequence(String needle, String haystack) {
        if (needle.isEmpty() || needle.length() > haystack.length()) {
            return false;
        }
        int at = 0;
        for (int i = 0; i < haystack.length() && at < needle.length(); i++) {
            if (haystack.charAt(i) == needle.charAt(at)) {
                at++;
            }
        }
        return at == needle.length();
    }

    private static final class Scored {
        final Entry entry;
        final double score;

        Scored(Entry entry, double score) {
            this.entry = entry;
            this.score = score;
        }
    }

    static final class Entry {
        final String kind;
        final String key;
        final String modId;
        final String iconKey;
        final String badgeKey;
        final List<String> displayNames;
        final List<String> forms;
        final List<String> publicNames;

        Entry(String kind, String key, String modId, String iconKey, String badgeKey, List<String> names,
                PinyinInitialProvider pinyin, boolean[] pinyinFailed) {
            this.kind = kind;
            this.key = key;
            this.modId = modId;
            this.iconKey = iconKey;
            this.badgeKey = badgeKey;
            this.displayNames = List.copyOf(names);
            LinkedHashSet<String> formsSet = new LinkedHashSet<>();
            for (String name : displayNames) {
                formsSet.addAll(SearchTokenizer.forms(name));
            }
            formsSet.addAll(SearchTokenizer.forms(key));
            formsSet.addAll(SearchTokenizer.forms(modId));
            String pinyinInitials = "";
            if (pinyin != null) {
                try {
                    pinyinInitials = pinyin.initials(String.join(" ", displayNames)).toLowerCase(Locale.ROOT);
                } catch (RuntimeException unavailable) {
                    pinyinFailed[0] = true;
                    pinyinInitials = "";
                }
            }
            if (!pinyinInitials.isBlank()) {
                formsSet.add(pinyinInitials);
            }
            this.forms = List.copyOf(formsSet);
            LinkedHashSet<String> shown = new LinkedHashSet<>(displayNames);
            if (!pinyinInitials.isBlank()) {
                shown.add(pinyinInitials);
            }
            shown.add(key);
            shown.add(modId);
            this.publicNames = List.copyOf(shown);
        }
    }
}
