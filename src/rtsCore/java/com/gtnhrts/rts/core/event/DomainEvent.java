package com.gtnhrts.rts.core.event;

import java.util.Map;

/** Immutable sequenced event as allocated by the event bus. */
public record DomainEvent(
        long seq,
        long tick,
        String topic,
        String aggregateId,
        long revision,
        Map<String, String> fields) {

    public DomainEvent {
        if (seq < 1L) {
            throw EventDraft.invalid("seq must be >= 1");
        }
        EventDraft validated = new EventDraft(tick, topic, aggregateId, revision, fields);
        fields = validated.fields();
    }
}
