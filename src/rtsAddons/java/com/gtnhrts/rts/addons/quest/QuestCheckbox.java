package com.gtnhrts.rts.addons.quest;

public record QuestCheckbox(String checkboxId, String labelKey, boolean checked, boolean editable) {
    public QuestCheckbox {
        if (checkboxId == null || checkboxId.isBlank()) throw new IllegalArgumentException("checkboxId required");
        if (labelKey == null || labelKey.isBlank()) throw new IllegalArgumentException("labelKey required");
    }
}
