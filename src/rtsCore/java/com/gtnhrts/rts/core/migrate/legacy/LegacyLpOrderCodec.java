package com.gtnhrts.rts.core.migrate.legacy;
import java.util.*;
/** Read-only legacy .order decoder; lines are reference text and are never submitted or deleted. */
public final class LegacyLpOrderCodec {
    private LegacyLpOrderCodec() { }
    public static List<Map<String,String>> parse(String text) {
        LinkedHashMap<String,String> fields = new LinkedHashMap<>();
        int index = 0;
        if (text != null) for (String raw : text.split("\\r?\\n")) {
            String line = raw.trim();
            if (!line.isEmpty() && !line.startsWith("#")) fields.put("line-" + index++, line);
        }
        return fields.isEmpty() ? List.of() : List.of(Collections.unmodifiableMap(fields));
    }
}
