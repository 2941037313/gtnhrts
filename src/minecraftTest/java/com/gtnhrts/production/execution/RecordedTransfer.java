package com.gtnhrts.production.execution;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Exercise real action receipts with an in-memory sink, without opening up the production scope API. */
public record RecordedTransfer(String kind, String key, int amount, String unit) {
    public static List<RecordedTransfer> capture(Runnable operation) {
        var events = new ArrayList<ProductionRecorder.Event>();
        var recorder = new ProductionRecorder("test", events::add);
        recorder.enter(null, 1);
        try {
            operation.run();
        } finally {
            recorder.leave();
        }
        return events.stream().filter(event -> event.kind().equals("FETCH") || event.kind().equals("DEPOSIT"))
                .map(event -> {
                    var data = (Map<?, ?>) event.data();
                    return new RecordedTransfer(event.kind(), (String) data.get("key"),
                            (int) data.get("amount"), (String) data.get("unit"));
                }).toList();
    }
}
