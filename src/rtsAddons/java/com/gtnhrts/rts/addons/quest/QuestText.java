package com.gtnhrts.rts.addons.quest;

/** Stable message/reason keys owned by rts.quest.lang (all present in both locales). */
public final class QuestText {
    public static final String PREFIX = "rts.quest.";
    public static final String READY = PREFIX + "reason.ready";
    public static final String UNAVAILABLE = PREFIX + "reason.unavailable";
    public static final String UNSUPPORTED = PREFIX + "reason.unsupported";
    public static final String NOT_FOUND = PREFIX + "reason.notFound";
    public static final String ALREADY_SATISFIED = PREFIX + "reason.alreadySatisfied";
    public static final String NO_REQUIREMENTS = PREFIX + "reason.noRequirements";
    public static final String INSUFFICIENT = PREFIX + "reason.insufficientMaterials";
    public static final String SOURCES_UNKNOWN = PREFIX + "reason.sourcesUnknown";
    public static final String NOT_CONFIRMED = PREFIX + "reason.notConfirmed";
    public static final String DUPLICATE = PREFIX + "reason.duplicateRequest";
    public static final String ALREADY_STATE = PREFIX + "reason.alreadyInState";
    public static final String NOT_EDITABLE = PREFIX + "reason.notEditable";
    public static final String REWARD_UNAVAILABLE = PREFIX + "reason.rewardUnavailable";
    public static final String NOT_READY = PREFIX + "reason.notReady";
    public static final String INVALID_REQUEST = PREFIX + "reason.invalidRequest";
    public static final String READBACK_UNCONFIRMED = PREFIX + "reason.readbackUnconfirmed";
    public static final String ACTION_UNCONFIRMED = PREFIX + "reason.actionUnconfirmed";
    public static final String ACTION_FAILED = PREFIX + "reason.actionFailed";
    public static final String ACTION_PARTIAL = PREFIX + "reason.actionPartial";
    public static final String CHECKBOX_UNCHANGED = PREFIX + "reason.checkboxUnchanged";
    public static final String SUBMIT_CONFIRM = PREFIX + "confirm.submit";
    public static final String CHECKBOX_CONFIRM = PREFIX + "confirm.checkbox";
    public static final String REWARD_CONFIRM = PREFIX + "confirm.reward";
    public static final String IRREVERSIBLE = PREFIX + "warning.irreversible";
    public static final String UNSATISFIED = PREFIX + "detect.needsSubmission";
    public static final String SATISFIED = PREFIX + "detect.satisfied";
    public static final String UNDETECTABLE = PREFIX + "detect.undetectable";

    private QuestText() {
    }
}
