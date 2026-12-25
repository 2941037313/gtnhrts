package com.gtnhrts.rts.ui.core.runtime;

import com.gtnhrts.rts.api.ui.PageId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Per-field page drafts. Closing/reopening keeps drafts; submitting drafts cannot be duplicated. */
public final class DraftStore {
    public record DraftRecord(PageId page, String fieldId, String content, DraftState state, String requestId,
            String failureCode, String failureMessageKey, long updatedAtTick) {
        public DraftRecord {
            Objects.requireNonNull(page); Objects.requireNonNull(fieldId); Objects.requireNonNull(content);
            Objects.requireNonNull(state); if (fieldId.isEmpty() || updatedAtTick < 0L) throw new IllegalArgumentException("draft");
            if (state == DraftState.SUBMITTING && (requestId == null || requestId.isEmpty())) throw new IllegalArgumentException("requestId");
        }
    }
    private final Map<String, DraftRecord> records = new LinkedHashMap<>();
    private static String key(PageId p, String f) { return p.value() + "\u0000" + f; }
    public DraftRecord edit(PageId page, String fieldId, String content, long tick) {
        Objects.requireNonNull(page); Objects.requireNonNull(fieldId); Objects.requireNonNull(content);
        if (fieldId.isEmpty() || tick < 0L) throw new IllegalArgumentException("draft input");
        DraftRecord old = records.get(key(page, fieldId));
        if (old != null && old.state() == DraftState.SUBMITTING) return old;
        DraftRecord next = new DraftRecord(page, fieldId, content, DraftState.DIRTY, null, null, null, tick);
        records.put(key(page, fieldId), next); return next;
    }
    public Optional<DraftRecord> beginSubmit(PageId page, String fieldId, String requestId, long tick) {
        Objects.requireNonNull(requestId); if (requestId.isEmpty()) throw new IllegalArgumentException("requestId");
        DraftRecord old = records.get(key(page, fieldId));
        if (old == null || old.state() == DraftState.SUBMITTING) return Optional.empty();
        for (DraftRecord r : records.values()) if (requestId.equals(r.requestId()) && r.state() == DraftState.SUBMITTING) return Optional.empty();
        DraftRecord next = new DraftRecord(page, fieldId, old.content(), DraftState.SUBMITTING, requestId, null, null, tick);
        records.put(key(page, fieldId), next); return Optional.of(next);
    }
    public Optional<DraftRecord> markSaved(PageId page, String fieldId, String requestId, long tick) {
        DraftRecord old = records.get(key(page, fieldId));
        if (old == null || old.state() != DraftState.SUBMITTING || !Objects.equals(old.requestId(), requestId)) return Optional.empty();
        DraftRecord next = new DraftRecord(page, fieldId, "", DraftState.SAVED, null, null, null, tick);
        records.put(key(page, fieldId), next); return Optional.of(next);
    }
    public Optional<DraftRecord> markFailed(PageId page, String fieldId, String requestId, String code, String messageKey, long tick) {
        DraftRecord old = records.get(key(page, fieldId));
        if (old == null || old.state() != DraftState.SUBMITTING || !Objects.equals(old.requestId(), requestId)) return Optional.empty();
        if (code == null || code.isEmpty() || messageKey == null || messageKey.isEmpty()) throw new IllegalArgumentException("failure");
        DraftRecord next = new DraftRecord(page, fieldId, old.content(), DraftState.FAILED, null, code, messageKey, tick);
        records.put(key(page, fieldId), next); return Optional.of(next);
    }
    public Optional<DraftRecord> find(PageId page, String fieldId) { return Optional.ofNullable(records.get(key(page, fieldId))); }
    public void restore(DraftRecord record) { records.put(key(record.page(), record.fieldId()), record); }
    public boolean remove(PageId page, String fieldId) { return records.remove(key(page, fieldId)) != null; }
    public List<DraftRecord> all() {
        List<DraftRecord> list = new ArrayList<>(records.values());
        list.sort(Comparator.comparing((DraftRecord r) -> r.page().value()).thenComparing(DraftRecord::fieldId));
        return List.copyOf(list);
    }
}
