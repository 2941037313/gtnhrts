package com.gtnhrts.rts.autocore.machine.topology;

import java.util.regex.Pattern;

/** Stable diagnostic marker; ids only, never machine contents, coordinates or exception text. */
public record TopologyIssue(String code, String portId, String groupId, String detail) {
    private static final Pattern CODE = Pattern.compile("RTS-(?:RES|INT|MOD)-[0-9]{3}");
    private static final Pattern DETAIL = Pattern.compile("[A-Za-z][A-Za-z0-9_.-]{0,63}");

    public TopologyIssue {
        if (code == null || !CODE.matcher(code).matches() || detail == null || !DETAIL.matcher(detail).matches()) {
            throw new IllegalArgumentException("topology issue token");
        }
        if (portId != null && portId.isBlank()) throw new IllegalArgumentException("portId");
        if (groupId != null && groupId.isBlank()) throw new IllegalArgumentException("groupId");
    }

    public String messageKey() {
        return TopologyCodes.messageKey(detail);
    }
}
