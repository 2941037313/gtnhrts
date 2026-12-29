package com.rtsforeman.legacy.task;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 任务阻塞原因（§1.2 / §1.10）：code 是词表，text 给人看，shortages 可选。 */
public final class BlockedReason {
    public final String code;
    public final String text;
    public final List<String> shortages;

    public BlockedReason(String code, String text) {
        this(code, text, null);
    }

    public BlockedReason(String code, String text, List<String> shortages) {
        this.code = code == null ? "" : code;
        this.text = text == null ? "" : text;
        this.shortages = shortages == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(shortages));
    }

    public boolean isEmpty() {
        return code.isEmpty() && text.isEmpty();
    }
}
