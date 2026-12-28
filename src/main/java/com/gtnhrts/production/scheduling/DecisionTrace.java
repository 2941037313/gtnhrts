package com.gtnhrts.production.scheduling;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 纯调度器产出的不可变决策轨迹。
 *
 * <p>完整记录本次决策考察过的候选工序、被淘汰或入选的原因、以及最终选中的派工规则名称，
 * 由外层执行协调器直接转交给 {@code ProductionRecorder} 落盘写入 {@code decisions.jsonl}，
 * 调度器自身不持有任何日志或录制器副作用。
 */
public record DecisionTrace(
        int selectedStageIndex,
        String selectedRule,
        String fallbackReason,
        List<ChoiceNote> choices
) {
    public record ChoiceNote(int stageIndex, String reason, String detail) {
        public ChoiceNote {
            reason = Objects.requireNonNull(reason, "reason");
            detail = detail == null ? "" : detail;
        }
    }

    public DecisionTrace {
        selectedRule = selectedRule == null ? "" : selectedRule;
        fallbackReason = fallbackReason == null ? "" : fallbackReason;
        choices = choices == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(choices));
    }

    public static Builder builder() {
        return new Builder();
    }

    public static DecisionTrace simple(int stageIndex, String rule) {
        return builder().select(stageIndex, rule).build("");
    }

    public static final class Builder {
        private final List<ChoiceNote> notes = new ArrayList<>();
        private int selectedStageIndex = -1;
        private String selectedRule = "";

        public Builder choice(int stageIndex, String reason, String detail) {
            notes.add(new ChoiceNote(stageIndex, reason, detail));
            return this;
        }

        public Builder choice(int stageIndex, String reason) {
            return choice(stageIndex, reason, "");
        }

        public Builder select(int stageIndex, String rule) {
            this.selectedStageIndex = stageIndex;
            this.selectedRule = rule == null ? "" : rule;
            notes.add(new ChoiceNote(stageIndex, "SELECTED", this.selectedRule));
            return this;
        }

        public DecisionTrace build(String fallbackReason) {
            return new DecisionTrace(selectedStageIndex, selectedRule, fallbackReason, notes);
        }
    }
}
