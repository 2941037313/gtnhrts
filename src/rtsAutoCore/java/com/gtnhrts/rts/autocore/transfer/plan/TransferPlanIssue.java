package com.gtnhrts.rts.autocore.transfer.plan;

import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.regex.Pattern;

/** Stable diagnostic marker; detail is a short token, never free text or coordinates. */
public record TransferPlanIssue(String code, String messageKey, ResourceKey key, String detail) {
    private static final Pattern CODE = Pattern.compile("RTS-RES-(001|002|003|004|005|008|015|016)");
    private static final Pattern DETAIL = Pattern.compile("[A-Za-z][A-Za-z0-9_.-]{0,63}");

    public TransferPlanIssue {
        if (code == null || !CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("code");
        }
        if (messageKey == null || !messageKey.equals("rts.automation.transferplan.issue." + code.substring(8))) {
            throw new IllegalArgumentException("messageKey");
        }
        if (detail == null || !DETAIL.matcher(detail).matches()) {
            throw new IllegalArgumentException("detail");
        }
    }
}
