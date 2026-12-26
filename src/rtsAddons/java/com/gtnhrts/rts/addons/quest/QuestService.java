package com.gtnhrts.rts.addons.quest;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Neutral quest facade: reads/detects/plans without mutation; submit/checkbox/reward execute only
 * after explicit confirmation and always require fresh readback. No BetterQuesting write API,
 * file access, background work or automatic reward selection lives here. Enabled defaults false.
 */
public final class QuestService {
    public static final boolean DEFAULT_ENABLED = false;
    private static final int MAX_USED_REQUESTS = 1024;

    private final QuestBackend backend;
    private final QuestActionPort actions;
    private final boolean enabled;
    private final Set<String> usedRequestIds = new LinkedHashSet<>();
    private final ArrayDeque<String> usedOrder = new ArrayDeque<>();

    public QuestService(QuestBackend backend) {
        this(backend, null, DEFAULT_ENABLED);
    }

    public QuestService(QuestBackend backend, QuestActionPort actions) {
        this(backend, actions, DEFAULT_ENABLED);
    }

    public QuestService(QuestBackend backend, QuestActionPort actions, boolean enabled) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.actions = actions;
        this.enabled = enabled;
    }

    public boolean enabled() {
        return enabled;
    }

    public synchronized QuestAvailability availability() {
        if (!enabled) return QuestAvailability.UNAVAILABLE;
        try {
            QuestAvailability value = backend.availability();
            return value == null ? QuestAvailability.UNAVAILABLE : value;
        } catch (RuntimeException failure) {
            return QuestAvailability.UNAVAILABLE;
        }
    }

    private record BookRead(QuestAvailability availability, QuestBookView book, String revision) {
    }

    private BookRead freshBook() {
        QuestAvailability availability = availability();
        if (availability != QuestAvailability.AVAILABLE) {
            return new BookRead(availability, null, "");
        }
        try {
            Optional<QuestBookView> read = backend.readBook();
            if (read == null || read.isEmpty()) {
                return new BookRead(QuestAvailability.UNAVAILABLE, null, "");
            }
            QuestBookView book = read.get();
            if (book.availability() != QuestAvailability.AVAILABLE) {
                return new BookRead(book.availability(), null, book.revision());
            }
            return new BookRead(QuestAvailability.AVAILABLE, book, book.revision());
        } catch (RuntimeException failure) {
            return new BookRead(QuestAvailability.UNAVAILABLE, null, "");
        }
    }

    /** Read-only book query. IDs are unique; multiple same-title tasks are never guessed by title. */
    public synchronized Optional<QuestBookView> queryBook() {
        BookRead read = freshBook();
        return read.availability() == QuestAvailability.AVAILABLE ? Optional.of(read.book()) : Optional.empty();
    }

    /** Detection only; never submits/deducts/rewards. SATISFIED is not a submission receipt. */
    public synchronized QuestDetection detectTask(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            return new QuestDetection("", QuestDetection.Status.NOT_FOUND, availability(), "", null, List.of(),
                    QuestText.NOT_FOUND);
        }
        BookRead read = freshBook();
        if (read.availability() != QuestAvailability.AVAILABLE) {
            QuestDetection.Status status = read.availability() == QuestAvailability.UNSUPPORTED
                    ? QuestDetection.Status.UNSUPPORTED : QuestDetection.Status.UNAVAILABLE;
            return new QuestDetection(taskId, status, read.availability(), read.revision(), null, List.of(),
                    read.availability() == QuestAvailability.UNSUPPORTED ? QuestText.UNSUPPORTED : QuestText.UNAVAILABLE);
        }
        QuestTaskView task = read.book().byId().get(taskId);
        if (task == null) {
            return new QuestDetection(taskId, QuestDetection.Status.NOT_FOUND, QuestAvailability.AVAILABLE,
                    read.revision(), null, List.of(), QuestText.NOT_FOUND);
        }
        if (task.detectSatisfied()) {
            return new QuestDetection(taskId, QuestDetection.Status.SATISFIED, QuestAvailability.AVAILABLE,
                    read.revision(), task, task.checks(), QuestText.SATISFIED);
        }
        if (task.state() == QuestTaskState.UNKNOWN) {
            return new QuestDetection(taskId, QuestDetection.Status.UNDETECTABLE, QuestAvailability.AVAILABLE,
                    read.revision(), task, task.checks(), QuestText.UNDETECTABLE);
        }
        return new QuestDetection(taskId, QuestDetection.Status.NEEDS_SUBMISSION, QuestAvailability.AVAILABLE,
                read.revision(), task, task.checks(), QuestText.UNSATISFIED);
    }

    /** Pure preview from fresh read-only facts. Never calls the action port or confirms anything. */
    public synchronized QuestSubmissionPlan planSubmission(String taskId, String requestId) {
        String rid = requestId == null ? "" : requestId;
        String tid = taskId == null ? "" : taskId;
        if (!enabled) {
            return QuestSubmissionPlan.unavailable(rid, tid, QuestAvailability.UNAVAILABLE, QuestText.UNAVAILABLE);
        }
        BookRead read = freshBook();
        if (read.availability() != QuestAvailability.AVAILABLE) {
            String reason = read.availability() == QuestAvailability.UNSUPPORTED ? QuestText.UNSUPPORTED
                    : QuestText.UNAVAILABLE;
            return QuestSubmissionPlan.unavailable(rid, tid, read.availability(), reason);
        }
        if (rid.isBlank()) {
            return QuestSubmissionPlan.unavailable(rid, tid, QuestAvailability.AVAILABLE, QuestText.INVALID_REQUEST);
        }
        QuestTaskView task = read.book().byId().get(tid);
        if (task == null) {
            return new QuestSubmissionPlan(rid, tid, QuestAvailability.AVAILABLE, QuestTaskState.UNKNOWN,
                    read.revision(), List.of(), false, false, false, false, QuestText.NOT_FOUND);
        }
        if (task.detectSatisfied()) {
            return new QuestSubmissionPlan(rid, tid, QuestAvailability.AVAILABLE, task.state(), read.revision(),
                    List.of(), true, true, false, false, QuestText.ALREADY_SATISFIED);
        }
        List<QuestRequirement> positive = new ArrayList<>();
        for (QuestRequirement req : task.requirements()) if (req.required() > 0L) positive.add(req);
        if (positive.isEmpty()) {
            return new QuestSubmissionPlan(rid, tid, QuestAvailability.AVAILABLE, task.state(), read.revision(),
                    List.of(), true, false, false, false, QuestText.NO_REQUIREMENTS);
        }
        boolean stateAllowed = task.state() == QuestTaskState.NEEDS_SUBMISSION
                || task.state() == QuestTaskState.IN_PROGRESS;
        boolean affordable = true;
        boolean sourcesComplete = true;
        List<QuestSubmissionPlan.Consumption> lines = new ArrayList<>();
        for (QuestRequirement req : positive) {
            long available;
            List<String> sources;
            try {
                available = backend.available(tid, req.key(), req.kind());
                List<String> rawSources = backend.sources(tid, req.key(), req.kind());
                sources = new ArrayList<>();
                if (rawSources != null) {
                    for (String source : rawSources) {
                        if (source != null && !source.isBlank()) sources.add(source);
                    }
                }
            } catch (RuntimeException failure) {
                available = 0L;
                sources = List.of();
            }
            if (available < 0L) available = 0L;
            long missing = Math.max(0L, req.required() - available);
            if (missing > 0L) affordable = false;
            if (sources.isEmpty()) sourcesComplete = false;
            lines.add(new QuestSubmissionPlan.Consumption(req.kind(), req.key(), req.required(), available,
                    0L, available, missing, sources));
        }
        boolean canExecute = stateAllowed && affordable && sourcesComplete;
        if (!canExecute) {
            // A refused plan is explicitly all-or-nothing: no "will consume" line is shown.
            List<QuestSubmissionPlan.Consumption> refused = new ArrayList<>();
            for (QuestSubmissionPlan.Consumption line : lines) {
                refused.add(new QuestSubmissionPlan.Consumption(line.kind(), line.key(), line.required(),
                        line.available(), 0L, line.available(), line.missing(), line.sources()));
            }
            String reason = !stateAllowed ? QuestText.NOT_READY : !affordable ? QuestText.INSUFFICIENT
                    : QuestText.SOURCES_UNKNOWN;
            return new QuestSubmissionPlan(rid, tid, QuestAvailability.AVAILABLE, task.state(), read.revision(),
                    refused, affordable, false, false, false, reason);
        }
        boolean irreversible = false;
        for (int i = 0; i < lines.size(); i++) {
            QuestSubmissionPlan.Consumption line = lines.get(i);
            if (line.required() > 0L) irreversible = true;
            lines.set(i, new QuestSubmissionPlan.Consumption(line.kind(), line.key(), line.required(),
                    line.available(), line.required(), line.available() - line.required(), 0L, line.sources()));
        }
        return new QuestSubmissionPlan(rid, tid, QuestAvailability.AVAILABLE, task.state(), read.revision(),
                lines, true, false, true, irreversible, QuestText.READY);
    }

    /** Fresh plan + confirmation on that exact plan. */
    public synchronized QuestSubmissionReceipt executeSubmission(String taskId, String requestId,
            QuestConfirmation confirmation) {
        Objects.requireNonNull(confirmation, "confirmation");
        return executePlanned(planSubmission(taskId, requestId), confirmation);
    }

    /** Execute only if the user-confirmed preview still equals a fresh plan. */
    public synchronized QuestSubmissionReceipt executeSubmission(QuestSubmissionPlan preview,
            QuestConfirmation confirmation) {
        Objects.requireNonNull(preview, "preview");
        Objects.requireNonNull(confirmation, "confirmation");
        QuestSubmissionPlan fresh = planSubmission(preview.taskId(), preview.requestId());
        if (!fresh.equals(preview)) {
            return submissionReceipt(QuestSubmissionReceipt.Outcome.STALE_PREVIEW, fresh, null,
                    readback(fresh.taskId()).task(), List.of("plan=changed-after-preview"));
        }
        return executePlanned(fresh, confirmation);
    }

    private QuestSubmissionReceipt executePlanned(QuestSubmissionPlan plan, QuestConfirmation confirmation) {
        if (!plan.canExecute()) {
            return receipt(QuestSubmissionReceipt.Outcome.NOT_EXECUTED, plan, null, null,
                    List.of("plan=refused", "reason=" + plan.reasonKey()));
        }
        if (actions == null) {
            return receipt(QuestSubmissionReceipt.Outcome.NOT_EXECUTED, plan, null, null,
                    List.of("plan=no-action-adapter"));
        }
        if (usedRequestIds.contains(plan.requestId())) {
            return receipt(QuestSubmissionReceipt.Outcome.DUPLICATE_REQUEST, plan, null, null,
                    List.of("request=duplicate"));
        }
        boolean approved;
        try {
            approved = confirmation.confirm(QuestConfirmation.submit(plan));
        } catch (RuntimeException failure) {
            approved = false;
        }
        if (!approved) {
            return receipt(QuestSubmissionReceipt.Outcome.NOT_CONFIRMED, plan, null, null,
                    List.of("confirm=not-approved"));
        }
        remember(plan.requestId());
        QuestActionReceipt action;
        try {
            action = actions.submit(plan.requestId(), plan.taskId(), plan.consumption());
        } catch (RuntimeException failure) {
            action = null;
        }
        BookRead read = freshBook();
        QuestTaskView task = read.book() == null ? null : read.book().byId().get(plan.taskId());
        if (action == null) {
            return new QuestSubmissionReceipt(plan.requestId(), plan.taskId(),
                    QuestSubmissionReceipt.Outcome.UNCONFIRMED, plan, null, read.availability(), task,
                    QuestText.ACTION_UNCONFIRMED, List.of("action=missing-or-exception"));
        }
        if (action.outcome() != QuestActionReceipt.Outcome.CONFIRMED) {
            QuestSubmissionReceipt.Outcome outcome = switch (action.outcome()) {
                case PARTIAL -> QuestSubmissionReceipt.Outcome.PARTIAL;
                case FAILED, REJECTED -> QuestSubmissionReceipt.Outcome.FAILED;
                default -> QuestSubmissionReceipt.Outcome.UNCONFIRMED;
            };
            String reason = outcome == QuestSubmissionReceipt.Outcome.PARTIAL ? QuestText.ACTION_PARTIAL
                    : outcome == QuestSubmissionReceipt.Outcome.FAILED ? QuestText.ACTION_FAILED
                    : QuestText.ACTION_UNCONFIRMED;
            return new QuestSubmissionReceipt(plan.requestId(), plan.taskId(), outcome, plan, action,
                    read.availability(), task, reason,
                    List.of("action=" + action.outcome(), "readback=" + (task == null ? "missing" : task.state())));
        }
        boolean verified = read.availability() == QuestAvailability.AVAILABLE && task != null
                && task.detectSatisfied();
        return new QuestSubmissionReceipt(plan.requestId(), plan.taskId(),
                verified ? QuestSubmissionReceipt.Outcome.CONFIRMED : QuestSubmissionReceipt.Outcome.UNCONFIRMED,
                plan, action, read.availability(), task,
                verified ? QuestText.SATISFIED : QuestText.READBACK_UNCONFIRMED,
                List.of("action=CONFIRMED", "readback=" + (task == null ? "missing" : task.state())));
    }

    private record Readback(QuestAvailability availability, QuestTaskView task) {
    }

    private Readback readback(String taskId) {
        BookRead read = freshBook();
        QuestTaskView task = read.book() == null ? null : read.book().byId().get(taskId);
        return new Readback(read.availability(), task);
    }

    private QuestSubmissionReceipt receipt(QuestSubmissionReceipt.Outcome outcome, QuestSubmissionPlan plan,
            QuestActionReceipt action, QuestTaskView task, List<String> evidence) {
        String reason = switch (outcome) {
            case NOT_CONFIRMED -> QuestText.NOT_CONFIRMED;
            case DUPLICATE_REQUEST -> QuestText.DUPLICATE;
            default -> plan.reasonKey();
        };
        return new QuestSubmissionReceipt(plan.requestId(), plan.taskId(), outcome, plan, action,
                plan.availability(), task, reason, evidence);
    }

    private QuestSubmissionReceipt submissionReceipt(QuestSubmissionReceipt.Outcome outcome,
            QuestSubmissionPlan plan, QuestActionReceipt action, QuestTaskView task, List<String> evidence) {
        Readback read = readback(plan.taskId());
        return new QuestSubmissionReceipt(plan.requestId(), plan.taskId(), outcome, plan, action,
                read.availability(), read.task(), plan.reasonKey(), evidence);
    }

    /** Checkbox changes require explicit confirmation and readback equal to desired state. */
    public synchronized QuestCheckboxReceipt setCheckbox(String taskId, String checkboxId, boolean desired,
            String requestId, QuestConfirmation confirmation) {
        Objects.requireNonNull(confirmation, "confirmation");
        String rid = requestId == null ? "" : requestId;
        String tid = taskId == null ? "" : taskId;
        String cid = checkboxId == null ? "" : checkboxId;
        Readback before = readback(tid);
        QuestCheckbox current = before.task() == null ? null : before.task().checkboxes().stream()
                .filter(box -> box.checkboxId().equals(cid)).findFirst().orElse(null);
        if (before.availability() != QuestAvailability.AVAILABLE) {
            return checkboxReceipt(QuestCheckboxReceipt.Outcome.UNAVAILABLE, rid, tid, cid, desired, null,
                    before.availability(), current, before.task(), QuestText.UNAVAILABLE, List.of("source=unavailable"));
        }
        if (rid.isBlank()) {
            return checkboxReceipt(QuestCheckboxReceipt.Outcome.NOT_EXECUTED, rid, tid, cid, desired, null,
                    before.availability(), current, before.task(), QuestText.INVALID_REQUEST, List.of("request=invalid"));
        }
        if (before.task() == null || current == null) {
            return checkboxReceipt(QuestCheckboxReceipt.Outcome.NOT_EXECUTED, rid, tid, cid, desired, null,
                    before.availability(), current, before.task(), QuestText.NOT_FOUND, List.of("checkbox=not-found"));
        }
        if (!current.editable()) {
            return checkboxReceipt(QuestCheckboxReceipt.Outcome.NOT_EDITABLE, rid, tid, cid, desired, null,
                    before.availability(), current, before.task(), QuestText.NOT_EDITABLE, List.of("checkbox=readonly"));
        }
        if (current.checked() == desired) {
            return checkboxReceipt(QuestCheckboxReceipt.Outcome.ALREADY_IN_STATE, rid, tid, cid, desired, null,
                    before.availability(), current, before.task(), QuestText.ALREADY_STATE, List.of("checkbox=already"));
        }
        if (actions == null) {
            return checkboxReceipt(QuestCheckboxReceipt.Outcome.NOT_EXECUTED, rid, tid, cid, desired, null,
                    before.availability(), current, before.task(), QuestText.UNAVAILABLE, List.of("actions=none"));
        }
        if (usedRequestIds.contains(rid)) {
            return checkboxReceipt(QuestCheckboxReceipt.Outcome.DUPLICATE_REQUEST, rid, tid, cid, desired, null,
                    before.availability(), current, before.task(), QuestText.DUPLICATE, List.of("request=duplicate"));
        }
        boolean approved;
        try {
            approved = confirmation.confirm(QuestConfirmation.checkbox(rid, tid, cid, desired));
        } catch (RuntimeException failure) {
            approved = false;
        }
        if (!approved) {
            return checkboxReceipt(QuestCheckboxReceipt.Outcome.NOT_CONFIRMED, rid, tid, cid, desired, null,
                    before.availability(), current, before.task(), QuestText.NOT_CONFIRMED, List.of("confirm=not-approved"));
        }
        remember(rid);
        QuestActionReceipt action;
        try {
            action = actions.setCheckbox(rid, tid, cid, desired);
        } catch (RuntimeException failure) {
            action = null;
        }
        Readback after = readback(tid);
        QuestCheckbox observed = after.task() == null ? null : after.task().checkboxes().stream()
                .filter(box -> box.checkboxId().equals(cid)).findFirst().orElse(null);
        if (action == null) {
            return checkboxReceipt(QuestCheckboxReceipt.Outcome.UNCONFIRMED, rid, tid, cid, desired, null,
                    after.availability(), observed, after.task(), QuestText.ACTION_UNCONFIRMED,
                    List.of("action=missing-or-exception"));
        }
        if (action.outcome() == QuestActionReceipt.Outcome.CONFIRMED) {
            boolean verified = after.availability() == QuestAvailability.AVAILABLE && observed != null
                    && observed.checked() == desired;
            return checkboxReceipt(verified ? QuestCheckboxReceipt.Outcome.CONFIRMED
                            : QuestCheckboxReceipt.Outcome.UNCHANGED_AFTER_ACTION, rid, tid, cid, desired, action,
                    after.availability(), observed, after.task(),
                    verified ? QuestText.SATISFIED : QuestText.CHECKBOX_UNCHANGED,
                    List.of("action=CONFIRMED", "readback=" + (observed == null ? "missing" : observed.checked())));
        }
        QuestCheckboxReceipt.Outcome outcome = switch (action.outcome()) {
            case PARTIAL -> QuestCheckboxReceipt.Outcome.ACTION_PARTIAL;
            case FAILED, REJECTED -> QuestCheckboxReceipt.Outcome.FAILED;
            default -> QuestCheckboxReceipt.Outcome.UNCONFIRMED;
        };
        return checkboxReceipt(outcome, rid, tid, cid, desired, action, after.availability(), observed, after.task(),
                outcome == QuestCheckboxReceipt.Outcome.ACTION_PARTIAL ? QuestText.ACTION_PARTIAL
                        : outcome == QuestCheckboxReceipt.Outcome.FAILED ? QuestText.ACTION_FAILED
                        : QuestText.ACTION_UNCONFIRMED,
                List.of("action=" + action.outcome(), "readback=" + (observed == null ? "missing" : observed.checked())));
    }

    private QuestCheckboxReceipt checkboxReceipt(QuestCheckboxReceipt.Outcome outcome, String requestId, String taskId,
            String checkboxId, boolean desired, QuestActionReceipt action, QuestAvailability availability,
            QuestCheckbox checkbox, QuestTaskView task, String reasonKey, List<String> evidence) {
        return new QuestCheckboxReceipt(requestId, taskId, checkboxId, desired, outcome, action, checkbox, task,
                reasonKey, evidence);
    }

    /** Reward claim is explicit-only and doubles as readback verification; never auto-selects. */
    public synchronized QuestRewardReceipt claimReward(String taskId, String rewardId, String requestId,
            QuestConfirmation confirmation) {
        Objects.requireNonNull(confirmation, "confirmation");
        String rid = requestId == null ? "" : requestId;
        String tid = taskId == null ? "" : taskId;
        String rwid = rewardId == null ? "" : rewardId;
        Readback before = readback(tid);
        QuestReward reward = before.task() == null ? null : before.task().rewards().stream()
                .filter(r -> r.rewardId().equals(rwid)).findFirst().orElse(null);
        if (before.availability() != QuestAvailability.AVAILABLE) {
            return rewardReceipt(QuestRewardReceipt.Outcome.UNAVAILABLE, rid, tid, rwid, null, null,
                    before.task(), QuestText.UNAVAILABLE, List.of("source=unavailable"));
        }
        if (rid.isBlank()) {
            return rewardReceipt(QuestRewardReceipt.Outcome.NOT_EXECUTED, rid, tid, rwid, null, reward,
                    before.task(), QuestText.INVALID_REQUEST, List.of("request=invalid"));
        }
        if (before.task() == null || reward == null) {
            return rewardReceipt(QuestRewardReceipt.Outcome.NOT_FOUND, rid, tid, rwid, null, null,
                    before.task(), QuestText.NOT_FOUND, List.of("reward=not-found"));
        }
        if (reward.claimed()) {
            return rewardReceipt(QuestRewardReceipt.Outcome.ALREADY_CLAIMED, rid, tid, rwid, null, reward,
                    before.task(), QuestText.ALREADY_STATE, List.of("reward=already-claimed"));
        }
        if (!reward.available()) {
            return rewardReceipt(QuestRewardReceipt.Outcome.NOT_AVAILABLE, rid, tid, rwid, null, reward,
                    before.task(), QuestText.REWARD_UNAVAILABLE, List.of("reward=not-available"));
        }
        if (actions == null) {
            return rewardReceipt(QuestRewardReceipt.Outcome.NOT_EXECUTED, rid, tid, rwid, null, reward,
                    before.task(), QuestText.UNAVAILABLE, List.of("actions=none"));
        }
        if (usedRequestIds.contains(rid)) {
            return rewardReceipt(QuestRewardReceipt.Outcome.DUPLICATE_REQUEST, rid, tid, rwid, null, reward,
                    before.task(), QuestText.DUPLICATE, List.of("request=duplicate"));
        }
        boolean approved;
        try {
            approved = confirmation.confirm(QuestConfirmation.reward(rid, tid, rwid));
        } catch (RuntimeException failure) {
            approved = false;
        }
        if (!approved) {
            return rewardReceipt(QuestRewardReceipt.Outcome.NOT_CONFIRMED, rid, tid, rwid, null, reward,
                    before.task(), QuestText.NOT_CONFIRMED, List.of("confirm=not-approved"));
        }
        remember(rid);
        QuestActionReceipt action;
        try {
            action = actions.claimReward(rid, tid, rwid);
        } catch (RuntimeException failure) {
            action = null;
        }
        Readback after = readback(tid);
        QuestReward observed = after.task() == null ? null : after.task().rewards().stream()
                .filter(r -> r.rewardId().equals(rwid)).findFirst().orElse(null);
        if (action == null || action.outcome() == QuestActionReceipt.Outcome.UNCONFIRMED) {
            return rewardReceipt(QuestRewardReceipt.Outcome.UNCONFIRMED, rid, tid, rwid, action, observed,
                    after.task(), QuestText.ACTION_UNCONFIRMED, List.of("action=missing-or-unconfirmed"));
        }
        if (action.outcome() == QuestActionReceipt.Outcome.CONFIRMED) {
            boolean verified = after.availability() == QuestAvailability.AVAILABLE && observed != null
                    && observed.claimed();
            return rewardReceipt(verified ? QuestRewardReceipt.Outcome.CONFIRMED
                            : QuestRewardReceipt.Outcome.UNCONFIRMED, rid, tid, rwid, action, observed, after.task(),
                    verified ? QuestText.SATISFIED : QuestText.READBACK_UNCONFIRMED,
                    List.of("action=CONFIRMED", "readback=" + (observed == null ? "missing" : observed.claimed())));
        }
        return rewardReceipt(QuestRewardReceipt.Outcome.FAILED, rid, tid, rwid, action, observed, after.task(),
                QuestText.ACTION_FAILED, List.of("action=" + action.outcome()));
    }

    private QuestRewardReceipt rewardReceipt(QuestRewardReceipt.Outcome outcome, String requestId, String taskId,
            String rewardId, QuestActionReceipt action, QuestReward reward, QuestTaskView task, String reasonKey,
            List<String> evidence) {
        return new QuestRewardReceipt(requestId, taskId, rewardId, outcome, action, reward, task, reasonKey, evidence);
    }

    private void remember(String requestId) {
        usedRequestIds.add(requestId);
        usedOrder.addLast(requestId);
        while (usedOrder.size() > MAX_USED_REQUESTS) usedRequestIds.remove(usedOrder.removeFirst());
    }
}
