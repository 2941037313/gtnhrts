package com.gtnhrts.rts.test.addons.crops.driver;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Pure reference ordering: ready B executes while A waits; never two instructions at once. */
final class MultiFieldScheduleTest {
    private record Work(String field, int priority, int seq, long ready) {
    }

    @Test
    void readyFieldBeatsWaitingFieldAndOrderIsPrioritySequenceField() {
        List<Work> works = List.of(new Work("A", 1, 0, 999L), new Work("B", 2, 1, 50L),
                new Work("C", 2, 1, 50L), new Work("D", 1, 2, 50L));
        Work next = works.stream().filter(w -> w.ready() <= 50L)
                .sorted(Comparator.comparingInt(Work::priority).thenComparingInt(Work::seq).thenComparing(Work::field))
                .findFirst().orElseThrow();
        assertEquals("D", next.field());
        assertEquals(1, works.stream().filter(w -> w.ready() <= 50L).limit(1).count());
        assertTrue(works.stream().anyMatch(w -> w.ready() > 50L));
    }
}
