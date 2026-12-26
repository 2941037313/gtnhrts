package com.gtnhrts.rts.addons.quest;

/** A read-only detection detail from the quest source; never proof of submission. */
public record QuestCheck(String type, boolean done, String detail) {
    public QuestCheck {
        if (type == null || type.isBlank()) throw new IllegalArgumentException("check type required");
        if (detail == null) detail = "";
    }
}
