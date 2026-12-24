package com.gtnhrts.rts.core.action;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.core.store.Journal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Adapter from the P009 intent stream to the instruction journal port. */
public final class JournalIntentLog implements IntentLog {

    private final Journal journal;
    private final ScopeId scope;
    private final IntentCodec codec = new IntentCodec();

    public JournalIntentLog(Journal journal, ScopeId scope) {
        this.journal = Objects.requireNonNull(journal, "journal");
        this.scope = Objects.requireNonNull(scope, "scope");
    }

    @Override
    public IntentRecord append(IntentRecord record) {
        Objects.requireNonNull(record, "record");
        long next;
        try {
            List<IntentRecord> existing = replay();
            next = existing.isEmpty() ? 1L : existing.get(existing.size() - 1).seq() + 1L;
        } catch (IntentLogException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw wrapped(ActionCodes.INTENT_LOG, "rts.core.action.log.append", "append", failure);
        }
        if (next <= 0) {
            throw wrapped(ActionCodes.INTENT_LOG, "rts.core.action.log.append", "append",
                    new IllegalStateException("sequence overflow"));
        }
        long seq = record.seq() == 0 ? next : record.seq();
        if (seq != next) {
            throw wrapped(ActionCodes.INTENT_LOG, "rts.core.action.log.append", "append",
                    new IllegalArgumentException("non-contiguous sequence"));
        }
        IntentRecord assigned = new IntentRecord(record.formatVersion(), seq, record.kind(),
                record.instructionId(), record.taskId(), record.taskRevision(), record.handlerKind(),
                record.args(), record.policy(), record.status(), record.code(), record.messageKey(),
                record.evidence(), record.observedAtTick(), record.recordedAtTick());
        String line = codec.encode(assigned);
        try {
            journal.appendIntent(scope, line);
        } catch (IntentLogException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw wrapped(ActionCodes.INTENT_LOG, "rts.core.action.log.append", "append", failure);
        }
        return assigned;
    }

    @Override
    public List<IntentRecord> replay() {
        List<String> lines;
        try {
            lines = journal.replayIntents(scope);
        } catch (IntentLogException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw wrapped(ActionCodes.INTENT_LOG, "rts.core.action.log.replay", "replay", failure);
        }
        if (lines == null) {
            throw wrapped(ActionCodes.INTENT_LOG, "rts.core.action.log.replay", "replay",
                    new IllegalStateException("null journal replay"));
        }
        List<IntentRecord> records = new ArrayList<>(lines.size());
        try {
            for (String line : lines) {
                records.add(codec.decode(line));
            }
        } catch (IntentLogException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw wrapped(ActionCodes.INTENT_LOG, "rts.core.action.log.replay", "replay", failure);
        }
        return List.copyOf(records);
    }

    private static IntentLogException wrapped(String code, String messageKey, String operation,
            RuntimeException failure) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("operation", operation);
        fields.put("cause", failure.getClass().getSimpleName());
        IntentLogException wrapped = new IntentLogException(code, messageKey, fields);
        wrapped.initCause(failure);
        return wrapped;
    }
}
