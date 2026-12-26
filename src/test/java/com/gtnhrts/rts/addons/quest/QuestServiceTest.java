package com.gtnhrts.rts.addons.quest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Actual production behavior; rtsPureTest lacks rtsAddons on its classpath. */
final class QuestServiceTest {
    private static final QuestRequirement IRON = new QuestRequirement(QuestRequirement.ResourceKind.ITEM, "gt:iron", 10);
    private static final QuestRequirement STEAM = new QuestRequirement(QuestRequirement.ResourceKind.FLUID, "gt:steam", 200);

    @Test
    void defaultDisabledDoesNotReadOrActAndAllPublicPathsFailClosed() {
        FakeBackend backend = new FakeBackend();
        FakeActions actions = new FakeActions(backend);
        QuestService disabled = new QuestService(backend);
        assertFalse(QuestService.DEFAULT_ENABLED);
        assertFalse(disabled.enabled());
        assertEquals(QuestAvailability.UNAVAILABLE, disabled.availability());
        assertTrue(disabled.queryBook().isEmpty());
        assertEquals(QuestDetection.Status.UNAVAILABLE, disabled.detectTask("task").status());
        QuestSubmissionPlan plan = disabled.planSubmission("task", "r1");
        assertFalse(plan.canExecute());
        assertEquals(QuestAvailability.UNAVAILABLE, plan.availability());
        AtomicInteger confirm = new AtomicInteger();
        QuestConfirmation approve = request -> {
            confirm.incrementAndGet();
            return true;
        };
        assertEquals(QuestSubmissionReceipt.Outcome.NOT_EXECUTED,
                disabled.executeSubmission(plan, approve).outcome());
        assertEquals(QuestCheckboxReceipt.Outcome.UNAVAILABLE,
                disabled.setCheckbox("task", "box", true, "c1", approve).outcome());
        assertEquals(QuestRewardReceipt.Outcome.UNAVAILABLE,
                disabled.claimReward("task", "reward", "w1", approve).outcome());
        assertEquals(0, backend.reads);
        assertEquals(0, actions.submitCalls + actions.checkboxCalls + actions.rewardCalls);
        assertEquals(0, confirm.get());
    }

    @Test
    void queryDetectAndPlanAreReadOnlyAndAddressTasksOnlyByUniqueId() {
        FakeBackend backend = new FakeBackend();
        FakeActions actions = new FakeActions(backend);
        backend.add(task("taskA", QuestTaskState.NEEDS_SUBMISSION, List.of(IRON, STEAM)));
        backend.add(task("taskB", QuestTaskState.READY_TO_CLAIM, List.of()));
        backend.add(task("taskC", QuestTaskState.UNKNOWN, List.of()));
        backend.add(task("taskD", QuestTaskState.COMPLETED, List.of()));
        backend.put("taskA", IRON, 15);
        backend.put("taskA", STEAM, 500);
        backend.source("taskA", IRON, List.of("player:slot0", "storage:iron-chest"));
        backend.source("taskA", STEAM, List.of("fluid:tank-a"));
        AtomicInteger confirms = new AtomicInteger();
        QuestConfirmation never = request -> {
            confirms.incrementAndGet();
            return false;
        };
        QuestService service = new QuestService(backend, actions, true);
        assertEquals(QuestAvailability.AVAILABLE, service.availability());
        QuestBookView book = service.queryBook().orElseThrow();
        assertEquals(4, book.tasks().size());
        assertEquals(4, book.taskCandidates("Same title").size(), "title lookup is ambiguous but never used as id");
        assertEquals("taskA", book.taskCandidates("Same title").get(0).id());

        QuestDetection needs = service.detectTask("taskA");
        assertEquals(QuestDetection.Status.NEEDS_SUBMISSION, needs.status());
        assertEquals(QuestTaskState.NEEDS_SUBMISSION, needs.task().state());
        assertEquals(QuestDetection.Status.SATISFIED, service.detectTask("taskB").status());
        assertEquals(QuestDetection.Status.UNDETECTABLE, service.detectTask("taskC").status());
        assertEquals(QuestDetection.Status.SATISFIED, service.detectTask("taskD").status());
        assertEquals(QuestDetection.Status.NOT_FOUND, service.detectTask("taskA-title-not-id").status());
        assertEquals(QuestText.SATISFIED, service.detectTask("taskB").detailKey());
        assertFalse(service.detectTask("taskA").checks().isEmpty());

        QuestSubmissionPlan plan = service.planSubmission("taskA", "preview-1");
        assertTrue(plan.canExecute());
        assertTrue(plan.affordable());
        assertTrue(plan.irreversible());
        assertEquals(2, plan.consumption().size());
        assertEquals(QuestText.READY, plan.reasonKey());
        assertEquals(0, actions.submitCalls + actions.checkboxCalls + actions.rewardCalls);
        assertEquals(0, confirms.get());
        assertEquals(15, backend.quantity("taskA", IRON));
        assertEquals(500, backend.quantity("taskA", STEAM));

        assertThrows(IllegalArgumentException.class, () -> new QuestBookView(QuestAvailability.AVAILABLE, "r",
                List.of(new QuestChapter("ch", "C", List.of("taskA", "taskB"))),
                List.of(task("taskA", QuestTaskState.NEEDS_SUBMISSION, List.of()),
                        task("taskA", QuestTaskState.NEEDS_SUBMISSION, List.of()))));
    }

    @Test
    void previewShowsExactConsumptionSourcesRemainingAndIrreversibleWithoutSideEffects() {
        FakeBackend backend = baseBackend();
        FakeActions actions = new FakeActions(backend);
        QuestService service = new QuestService(backend, actions, true);
        QuestSubmissionPlan plan = service.planSubmission("taskA", "req-preview");
        assertEquals(QuestAvailability.AVAILABLE, plan.availability());
        assertEquals(QuestTaskState.NEEDS_SUBMISSION, plan.taskState());
        assertTrue(plan.affordable() && plan.canExecute() && plan.irreversible());
        assertFalse(plan.alreadySatisfied());
        QuestSubmissionPlan.Consumption iron = plan.consumption().get(0);
        assertEquals(QuestRequirement.ResourceKind.ITEM, iron.kind());
        assertEquals("gt:iron", iron.key());
        assertEquals(10, iron.required());
        assertEquals(15, iron.available());
        assertEquals(10, iron.consume());
        assertEquals(5, iron.remainingAfter());
        assertEquals(0, iron.missing());
        assertEquals(List.of("player:slot0", "storage:iron-chest"), iron.sources());
        QuestSubmissionPlan.Consumption steam = plan.consumption().get(1);
        assertEquals(200, steam.consume());
        assertEquals(300, steam.remainingAfter());
        assertEquals(List.of("fluid:tank-a"), steam.sources());
        assertEquals(15, backend.quantity("taskA", IRON), "preview must not deduct item");
        assertEquals(500, backend.quantity("taskA", STEAM), "preview must not deduct fluid");
        assertEquals(0, actions.submitCalls);
        assertEquals(QuestTaskState.NEEDS_SUBMISSION, backend.task("taskA").state());
    }

    @Test
    void insufficientMaterialsAreAllOrNothingAndNeverInvokeActionOrConfirmation() {
        FakeBackend backend = baseBackend();
        backend.put("taskA", IRON, 5);
        FakeActions actions = new FakeActions(backend);
        QuestService service = new QuestService(backend, actions, true);
        QuestSubmissionPlan plan = service.planSubmission("taskA", "req-short");
        assertFalse(plan.canExecute());
        assertFalse(plan.affordable());
        assertFalse(plan.irreversible());
        assertEquals(QuestText.INSUFFICIENT, plan.reasonKey());
        assertEquals(0, plan.consumption().get(0).consume());
        assertEquals(5, plan.consumption().get(0).remainingAfter());
        assertEquals(5, plan.consumption().get(0).missing());
        assertEquals(0, plan.consumption().get(1).consume(), "other affordable material is not partially submitted");
        AtomicInteger confirms = new AtomicInteger();
        QuestSubmissionReceipt receipt = service.executeSubmission(plan, request -> {
            confirms.incrementAndGet();
            return true;
        });
        assertEquals(QuestSubmissionReceipt.Outcome.NOT_EXECUTED, receipt.outcome());
        assertFalse(receipt.confirmed());
        assertEquals(0, confirms.get());
        assertEquals(0, actions.submitCalls);
        assertEquals(5, backend.quantity("taskA", IRON));
        assertEquals(500, backend.quantity("taskA", STEAM));
        assertEquals(QuestTaskState.NEEDS_SUBMISSION, backend.task("taskA").state());
    }

    @Test
    void missingSourcesLockedNoRequirementsAndAlreadySatisfiedAreDistinctRefusals() {
        FakeBackend backend = baseBackend();
        FakeActions actions = new FakeActions(backend);
        QuestService service = new QuestService(backend, actions, true);
        backend.source("taskA", IRON, List.of());
        QuestSubmissionPlan noSource = service.planSubmission("taskA", "r1");
        assertFalse(noSource.canExecute());
        assertTrue(noSource.affordable());
        assertEquals(QuestText.SOURCES_UNKNOWN, noSource.reasonKey());
        assertEquals(0, noSource.consumption().get(0).consume());
        backend.source("taskA", IRON, List.of("player:slot0"));

        backend.add(task("locked", QuestTaskState.LOCKED, List.of(IRON)));
        backend.put("locked", IRON, 50);
        backend.source("locked", IRON, List.of("player:slot0"));
        assertEquals(QuestText.NOT_READY, service.planSubmission("locked", "r2").reasonKey());

        backend.add(task("empty", QuestTaskState.NEEDS_SUBMISSION, List.of()));
        QuestSubmissionPlan empty = service.planSubmission("empty", "r3");
        assertFalse(empty.canExecute());
        assertEquals(QuestText.NO_REQUIREMENTS, empty.reasonKey());
        assertTrue(empty.affordable());

        backend.add(task("done", QuestTaskState.READY_TO_CLAIM, List.of(IRON)));
        QuestSubmissionPlan done = service.planSubmission("done", "r4");
        assertFalse(done.canExecute());
        assertTrue(done.alreadySatisfied());
        assertFalse(done.irreversible());
        assertEquals(QuestText.ALREADY_SATISFIED, done.reasonKey());
        assertTrue(done.consumption().isEmpty());
        assertEquals(QuestText.NOT_FOUND, service.planSubmission("missing", "r5").reasonKey());
        assertEquals(QuestText.INVALID_REQUEST, service.planSubmission("taskA", " ").reasonKey());
        assertEquals(0, actions.submitCalls);
    }

    @Test
    void submissionNeedsExplicitConfirmationThenActionAndFreshReadback() {
        FakeBackend backend = baseBackend();
        FakeActions actions = new FakeActions(backend);
        QuestService service = new QuestService(backend, actions, true);
        QuestSubmissionPlan preview = service.planSubmission("taskA", "req-submit");
        List<QuestConfirmation.Request> seen = new ArrayList<>();
        QuestSubmissionReceipt declined = service.executeSubmission(preview, request -> {
            seen.add(request);
            return false;
        });
        assertEquals(QuestSubmissionReceipt.Outcome.NOT_CONFIRMED, declined.outcome());
        assertEquals(QuestText.NOT_CONFIRMED, declined.reasonKey());
        assertEquals(1, seen.size());
        assertEquals(QuestConfirmation.Action.SUBMIT, seen.get(0).action());
        assertEquals("req-submit", seen.get(0).requestId());
        assertEquals(preview, seen.get(0).plan());
        assertEquals(0, actions.submitCalls);
        assertEquals(15, backend.quantity("taskA", IRON));
        assertEquals(QuestTaskState.NEEDS_SUBMISSION, backend.task("taskA").state());

        QuestSubmissionReceipt approved = service.executeSubmission(preview, request -> {
            seen.add(request);
            return true;
        });
        assertTrue(approved.confirmed());
        assertEquals(QuestSubmissionReceipt.Outcome.CONFIRMED, approved.outcome());
        assertEquals(2, seen.size());
        assertEquals(1, actions.submitCalls);
        assertEquals("req-submit", actions.lastSubmitRequestId);
        assertEquals(preview.consumption(), actions.lastSubmitConsumption);
        assertEquals(5, backend.quantity("taskA", IRON));
        assertEquals(300, backend.quantity("taskA", STEAM));
        assertEquals(QuestTaskState.COMPLETED, backend.task("taskA").state());
        assertNotNull(approved.readbackTask());
        assertEquals(QuestTaskState.COMPLETED, approved.readbackTask().state());
        assertEquals(QuestActionReceipt.Outcome.CONFIRMED, approved.action().outcome());
        assertEquals("taskA", actions.lastSubmitTaskId);
        assertEquals(QuestDetection.Status.SATISFIED, service.detectTask("taskA").status());
    }

    @Test
    void changedPreviewIsStaleAndNeverConfirmedExecutedOrReplayed() {
        FakeBackend backend = baseBackend();
        FakeActions actions = new FakeActions(backend);
        QuestService service = new QuestService(backend, actions, true);
        QuestSubmissionPlan preview = service.planSubmission("taskA", "req-stale");
        backend.put("taskA", IRON, 2);
        AtomicInteger confirms = new AtomicInteger();
        QuestSubmissionReceipt stale = service.executeSubmission(preview, request -> {
            confirms.incrementAndGet();
            return true;
        });
        assertEquals(QuestSubmissionReceipt.Outcome.STALE_PREVIEW, stale.outcome());
        assertFalse(stale.confirmed());
        assertEquals(QuestText.INSUFFICIENT, stale.reasonKey());
        assertEquals(0, confirms.get());
        assertEquals(0, actions.submitCalls);
        assertEquals(2, backend.quantity("taskA", IRON));
    }

    @Test
    void partialFailedUnconfirmedOrUnchangedReadbackNeverCountsAsSubmittedAndIsNeverRetried() {
        for (String mode : List.of("PARTIAL", "FAILED", "REJECTED", "UNCONFIRMED", "NO_CHANGE", "THROWS")) {
            FakeBackend backend = baseBackend();
            FakeActions actions = new FakeActions(backend);
            if (mode.equals("PARTIAL")) actions.submitOutcome = QuestActionReceipt.Outcome.PARTIAL;
            if (mode.equals("FAILED")) actions.submitOutcome = QuestActionReceipt.Outcome.FAILED;
            if (mode.equals("REJECTED")) actions.submitOutcome = QuestActionReceipt.Outcome.REJECTED;
            if (mode.equals("UNCONFIRMED")) actions.submitOutcome = QuestActionReceipt.Outcome.UNCONFIRMED;
            if (mode.equals("NO_CHANGE")) actions.submitUpdates = false;
            if (mode.equals("THROWS")) actions.throwSubmit = true;
            QuestService service = new QuestService(backend, actions, true);
            QuestSubmissionReceipt first = service.executeSubmission("taskA", "req-" + mode, request -> true);
            assertFalse(first.confirmed(), mode);
            String expected = switch (mode) {
                case "PARTIAL" -> "PARTIAL";
                case "FAILED", "REJECTED" -> "FAILED";
                default -> "UNCONFIRMED";
            };
            assertEquals(expected, first.outcome().name(), mode);
            assertEquals(1, actions.submitCalls, mode + " called once");
            QuestSubmissionReceipt duplicate = service.executeSubmission("taskA", "req-" + mode, request -> true);
            assertEquals(QuestSubmissionReceipt.Outcome.DUPLICATE_REQUEST, duplicate.outcome(), mode);
            assertEquals(1, actions.submitCalls, mode + " duplicate never replayed");
            if (mode.equals("NO_CHANGE")) {
                assertEquals(QuestText.READBACK_UNCONFIRMED, first.reasonKey());
                assertEquals(QuestTaskState.NEEDS_SUBMISSION, backend.task("taskA").state());
                assertEquals(15, backend.quantity("taskA", IRON), "fake action did not deduct; no claimed success");
            }
        }
    }

    @Test
    void submittingWithUnavailableActionsOrFailedBackendReadbackIsUnconfirmed() {
        FakeBackend backend = baseBackend();
        FakeActions actions = new FakeActions(backend);
        QuestService readOnly = new QuestService(backend, null, true);
        QuestSubmissionReceipt noActions = readOnly.executeSubmission("taskA", "req-no-action", request -> true);
        assertEquals(QuestSubmissionReceipt.Outcome.NOT_EXECUTED, noActions.outcome());
        assertEquals(0, actions.submitCalls);

        QuestService service = new QuestService(backend, actions, true);
        actions.submitUpdates = false;
        actions.hideAfterSubmit = true;
        QuestSubmissionReceipt hidden = service.executeSubmission("taskA", "req-hidden-readback", request -> true);
        assertEquals(QuestSubmissionReceipt.Outcome.UNCONFIRMED, hidden.outcome());
        assertEquals(QuestAvailability.UNAVAILABLE, hidden.readbackAvailability());
        assertEquals(QuestText.READBACK_UNCONFIRMED, hidden.reasonKey());
        assertEquals(1, actions.submitCalls);
        assertEquals(QuestTaskState.NEEDS_SUBMISSION, backend.task("taskA").state());
    }

    @Test
    void checkboxReadsToggleByRuleRequiresConfirmAndReadsBackBeforeSuccess() {
        FakeBackend backend = baseBackend();
        FakeActions actions = new FakeActions(backend);
        QuestService service = new QuestService(backend, actions, true);
        assertEquals(false, backend.task("taskA").checkboxes().get(0).checked());
        List<QuestConfirmation.Request> requests = new ArrayList<>();
        QuestCheckboxReceipt declined = service.setCheckbox("taskA", "box1", true, "cb-decline", request -> {
            requests.add(request);
            return false;
        });
        assertEquals(QuestCheckboxReceipt.Outcome.NOT_CONFIRMED, declined.outcome());
        assertEquals(QuestConfirmation.Action.SET_CHECKBOX, requests.get(0).action());
        assertEquals(Boolean.TRUE, requests.get(0).desiredCheckbox());
        assertEquals(0, actions.checkboxCalls);
        assertFalse(backend.task("taskA").checkboxes().get(0).checked());

        QuestCheckboxReceipt confirmed = service.setCheckbox("taskA", "box1", true, "cb-ok", request -> {
            requests.add(request);
            return true;
        });
        assertTrue(confirmed.confirmed());
        assertEquals(QuestCheckboxReceipt.Outcome.CONFIRMED, confirmed.outcome());
        assertTrue(confirmed.readbackCheckbox().checked());
        assertEquals(1, actions.checkboxCalls);
        assertEquals(true, backend.task("taskA").checkboxes().get(0).checked());
        QuestCheckboxReceipt already = service.setCheckbox("taskA", "box1", true, "cb-again", request -> true);
        assertEquals(QuestCheckboxReceipt.Outcome.ALREADY_IN_STATE, already.outcome());
        assertEquals(1, actions.checkboxCalls);
        assertEquals(2, requests.size(), "already-in-state does not ask for confirmation");

        QuestCheckboxReceipt readonly = service.setCheckbox("taskA", "box2", false, "cb-ro", request -> true);
        assertEquals(QuestCheckboxReceipt.Outcome.NOT_EDITABLE, readonly.outcome());
        assertEquals(1, actions.checkboxCalls);
        QuestCheckboxReceipt missing = service.setCheckbox("taskA", "none", true, "cb-missing", request -> true);
        assertEquals(QuestCheckboxReceipt.Outcome.NOT_EXECUTED, missing.outcome());
        assertEquals(QuestText.NOT_FOUND, missing.reasonKey());
        assertEquals(1, actions.checkboxCalls);
    }

    @Test
    void checkboxConfirmedClickWithoutReadbackChangeIsNotSuccessAndFailureIsReported() {
        FakeBackend backend = baseBackend();
        FakeActions actions = new FakeActions(backend);
        actions.checkboxUpdates = false;
        QuestService service = new QuestService(backend, actions, true);
        QuestCheckboxReceipt unchanged = service.setCheckbox("taskA", "box1", true, "cb-no-change", request -> true);
        assertEquals(QuestCheckboxReceipt.Outcome.UNCHANGED_AFTER_ACTION, unchanged.outcome());
        assertFalse(unchanged.confirmed());
        assertEquals(QuestText.CHECKBOX_UNCHANGED, unchanged.reasonKey());
        assertFalse(unchanged.readbackCheckbox().checked());
        assertEquals(1, actions.checkboxCalls);
        QuestCheckboxReceipt duplicate = service.setCheckbox("taskA", "box1", true, "cb-no-change", request -> true);
        assertEquals(QuestCheckboxReceipt.Outcome.DUPLICATE_REQUEST, duplicate.outcome());
        assertEquals(1, actions.checkboxCalls);

        actions.checkboxUpdates = true;
        actions.checkboxOutcome = QuestActionReceipt.Outcome.FAILED;
        QuestCheckboxReceipt failed = service.setCheckbox("taskA", "box1", true, "cb-fail", request -> true);
        assertEquals(QuestCheckboxReceipt.Outcome.FAILED, failed.outcome());
        assertFalse(failed.confirmed());
        assertEquals(2, actions.checkboxCalls);
        assertFalse(backend.task("taskA").checkboxes().get(0).checked());
    }

    @Test
    void rewardsAreListedOnlyAndExplicitClaimNeedsReceiptAndReadback() {
        FakeBackend backend = baseBackend();
        FakeActions actions = new FakeActions(backend);
        QuestService service = new QuestService(backend, actions, true);
        QuestReward listed = service.queryBook().orElseThrow().byId().get("taskA").rewards().get(0);
        assertEquals("rewardA", listed.rewardId());
        assertTrue(listed.available());
        assertFalse(listed.claimed());
        service.detectTask("taskA");
        service.planSubmission("taskA", "p1");
        assertEquals(0, actions.rewardCalls, "query/detect/plan never claim or select rewards");
        assertEquals(false, backend.reward("taskA", "rewardA").claimed());

        List<QuestConfirmation.Request> seen = new ArrayList<>();
        QuestRewardReceipt declined = service.claimReward("taskA", "rewardA", "rw-decline", request -> {
            seen.add(request);
            return false;
        });
        assertEquals(QuestRewardReceipt.Outcome.NOT_CONFIRMED, declined.outcome());
        assertEquals(QuestConfirmation.Action.CLAIM_REWARD, seen.get(0).action());
        assertEquals(0, actions.rewardCalls);
        assertFalse(backend.reward("taskA", "rewardA").claimed());

        QuestRewardReceipt approved = service.claimReward("taskA", "rewardA", "rw-ok", request -> {
            seen.add(request);
            return true;
        });
        assertTrue(approved.confirmed());
        assertEquals(QuestRewardReceipt.Outcome.CONFIRMED, approved.outcome());
        assertTrue(approved.readbackReward().claimed());
        assertEquals(1, actions.rewardCalls);
        assertEquals(2, seen.size());
        QuestRewardReceipt again = service.claimReward("taskA", "rewardA", "rw-again", request -> true);
        assertEquals(QuestRewardReceipt.Outcome.ALREADY_CLAIMED, again.outcome());
        assertEquals(1, actions.rewardCalls);

        QuestRewardReceipt missing = service.claimReward("taskA", "unknown", "rw-missing", request -> true);
        assertEquals(QuestRewardReceipt.Outcome.NOT_FOUND, missing.outcome());
        assertEquals(1, actions.rewardCalls);
    }

    @Test
    void rewardFailureOrConfirmedActionWithoutClaimReadbackNeverCountsReward() {
        FakeBackend backend = baseBackend();
        FakeActions actions = new FakeActions(backend);
        actions.rewardUpdates = false;
        QuestService service = new QuestService(backend, actions, true);
        QuestRewardReceipt unconfirmed = service.claimReward("taskA", "rewardA", "rw-no-update", request -> true);
        assertEquals(QuestRewardReceipt.Outcome.UNCONFIRMED, unconfirmed.outcome());
        assertFalse(unconfirmed.confirmed());
        assertFalse(unconfirmed.readbackReward().claimed());
        assertFalse(backend.reward("taskA", "rewardA").claimed());
        assertEquals(1, actions.rewardCalls);
        actions.rewardUpdates = true;
        actions.rewardOutcome = QuestActionReceipt.Outcome.FAILED;
        QuestRewardReceipt failed = service.claimReward("taskA", "rewardA", "rw-fail", request -> true);
        assertEquals(QuestRewardReceipt.Outcome.FAILED, failed.outcome());
        assertFalse(failed.confirmed());
        assertFalse(backend.reward("taskA", "rewardA").claimed());
        assertEquals(2, actions.rewardCalls);
    }

    @Test
    void unavailableUnsupportedOrThrowingBackendFailsClosedAndPreservesData() {
        FakeBackend backend = baseBackend();
        FakeActions actions = new FakeActions(backend);
        QuestService service = new QuestService(backend, actions, true);
        backend.availability = QuestAvailability.UNAVAILABLE;
        assertTrue(service.queryBook().isEmpty());
        assertEquals(QuestDetection.Status.UNAVAILABLE, service.detectTask("taskA").status());
        assertEquals(QuestAvailability.UNAVAILABLE, service.planSubmission("taskA", "r1").availability());
        assertEquals(QuestCheckboxReceipt.Outcome.UNAVAILABLE,
                service.setCheckbox("taskA", "box1", true, "c1", request -> true).outcome());
        assertEquals(QuestRewardReceipt.Outcome.UNAVAILABLE,
                service.claimReward("taskA", "rewardA", "w1", request -> true).outcome());
        assertEquals(0, actions.submitCalls + actions.checkboxCalls + actions.rewardCalls);
        assertEquals(15, backend.quantity("taskA", IRON));
        assertEquals(QuestTaskState.NEEDS_SUBMISSION, backend.task("taskA").state());
        backend.availability = QuestAvailability.AVAILABLE;
        assertEquals(1, service.queryBook().orElseThrow().tasks().size(), "data retained across unavailable period");

        backend.availability = QuestAvailability.UNSUPPORTED;
        assertEquals(QuestDetection.Status.UNSUPPORTED, service.detectTask("taskA").status());
        assertEquals(QuestText.UNSUPPORTED, service.planSubmission("taskA", "r2").reasonKey());
        backend.availability = QuestAvailability.AVAILABLE;
        backend.throwRead = true;
        assertTrue(service.queryBook().isEmpty());
        assertEquals(QuestDetection.Status.UNAVAILABLE, service.detectTask("taskA").status());
        assertEquals(QuestAvailability.UNAVAILABLE, service.planSubmission("taskA", "r3").availability());
        backend.throwRead = false;
        backend.throwAvailability = true;
        assertEquals(QuestAvailability.UNAVAILABLE, service.availability());
        assertTrue(service.queryBook().isEmpty());
        backend.throwAvailability = false;
        backend.throwQuantities = true;
        QuestSubmissionPlan degraded = service.planSubmission("taskA", "r4");
        assertFalse(degraded.canExecute());
        assertFalse(degraded.affordable());
        assertEquals(QuestText.INSUFFICIENT, degraded.reasonKey());
        assertEquals(0, actions.submitCalls);
    }

    private static FakeBackend baseBackend() {
        FakeBackend backend = new FakeBackend();
        backend.add(task("taskA", QuestTaskState.NEEDS_SUBMISSION, List.of(IRON, STEAM)));
        backend.put("taskA", IRON, 15);
        backend.put("taskA", STEAM, 500);
        backend.source("taskA", IRON, List.of("player:slot0", "storage:iron-chest"));
        backend.source("taskA", STEAM, List.of("fluid:tank-a"));
        return backend;
    }

    private static QuestTaskView task(String id, QuestTaskState state, List<QuestRequirement> reqs) {
        return new QuestTaskView(id, "ch1", "Same title", state,
                List.of(new QuestCheck("check", state != QuestTaskState.NEEDS_SUBMISSION, "fake-check")),
                reqs,
                List.of(new QuestReward("rewardA", "quest.reward.a", QuestRequirement.ResourceKind.ITEM,
                        "gt:reward", 1, true, false)),
                List.of(new QuestCheckbox("box1", "quest.box.one", false, true),
                        new QuestCheckbox("box2", "quest.box.two", true, false)));
    }

    private static final class FakeBackend implements QuestBackend {
        QuestAvailability availability = QuestAvailability.AVAILABLE;
        boolean throwAvailability;
        boolean throwRead;
        boolean throwQuantities;
        int reads;
        int availableReads;
        String revision = "rev-1";
        final LinkedHashMap<String, QuestTaskView> tasks = new LinkedHashMap<>();
        final Map<String, Long> quantities = new LinkedHashMap<>();
        final Map<String, List<String>> sources = new LinkedHashMap<>();

        void add(QuestTaskView task) {
            tasks.put(task.id(), task);
        }

        QuestTaskView task(String id) {
            return tasks.get(id);
        }

        static String key(String taskId, QuestRequirement req) {
            return taskId + "|" + req.kind().name() + "|" + req.key();
        }

        void put(String taskId, QuestRequirement req, long amount) {
            quantities.put(key(taskId, req), amount);
        }

        long quantity(String taskId, QuestRequirement req) {
            return quantities.getOrDefault(key(taskId, req), 0L);
        }

        void source(String taskId, QuestRequirement req, List<String> value) {
            sources.put(key(taskId, req), List.copyOf(value));
        }

        void setState(String id, QuestTaskState state) {
            QuestTaskView t = tasks.get(id);
            tasks.put(id, new QuestTaskView(t.id(), t.chapterId(), t.title(), state, t.checks(),
                    t.requirements(), t.rewards(), t.checkboxes()));
        }

        QuestReward reward(String taskId, String rewardId) {
            return tasks.get(taskId).rewards().stream().filter(r -> r.rewardId().equals(rewardId)).findFirst().orElseThrow();
        }

        @Override
        public QuestAvailability availability() {
            if (throwAvailability) throw new IllegalStateException("backend unavailable");
            return availability;
        }

        @Override
        public Optional<QuestBookView> readBook() {
            reads++;
            if (throwRead) throw new IllegalStateException("read failed");
            if (tasks.isEmpty()) return Optional.empty();
            LinkedHashMap<String, List<String>> chapters = new LinkedHashMap<>();
            for (QuestTaskView task : tasks.values()) chapters.computeIfAbsent(task.chapterId(), k -> new ArrayList<>()).add(task.id());
            List<QuestChapter> chapterViews = new ArrayList<>();
            for (Map.Entry<String, List<String>> e : chapters.entrySet()) chapterViews.add(new QuestChapter(e.getKey(), "Chapter", e.getValue()));
            return Optional.of(new QuestBookView(QuestAvailability.AVAILABLE, revision, chapterViews, new ArrayList<>(tasks.values())));
        }

        @Override
        public long available(String taskId, String resourceKey, QuestRequirement.ResourceKind kind) {
            availableReads++;
            if (throwQuantities) throw new IllegalStateException("inventory failed");
            String key = taskId + "|" + kind.name() + "|" + resourceKey;
            return quantities.getOrDefault(key, 0L);
        }

        @Override
        public List<String> sources(String taskId, String resourceKey, QuestRequirement.ResourceKind kind) {
            return sources.getOrDefault(taskId + "|" + kind.name() + "|" + resourceKey, List.of());
        }
    }

    private static final class FakeActions implements QuestActionPort {
        final FakeBackend backend;
        int submitCalls;
        int checkboxCalls;
        int rewardCalls;
        String lastSubmitRequestId;
        String lastSubmitTaskId;
        List<QuestSubmissionPlan.Consumption> lastSubmitConsumption;
        QuestActionReceipt.Outcome submitOutcome = QuestActionReceipt.Outcome.CONFIRMED;
        QuestActionReceipt.Outcome checkboxOutcome = QuestActionReceipt.Outcome.CONFIRMED;
        QuestActionReceipt.Outcome rewardOutcome = QuestActionReceipt.Outcome.CONFIRMED;
        boolean submitUpdates = true;
        boolean checkboxUpdates = true;
        boolean rewardUpdates = true;
        boolean throwSubmit;
        boolean hideAfterSubmit;

        FakeActions(FakeBackend backend) {
            this.backend = backend;
        }

        @Override
        public QuestActionReceipt submit(String requestId, String taskId,
                List<QuestSubmissionPlan.Consumption> consumption) {
            submitCalls++;
            if (throwSubmit) throw new IllegalStateException("submit failed");
            lastSubmitRequestId = requestId;
            lastSubmitTaskId = taskId;
            lastSubmitConsumption = List.copyOf(consumption);
            if (submitOutcome == QuestActionReceipt.Outcome.CONFIRMED && submitUpdates) {
                for (QuestSubmissionPlan.Consumption line : consumption) {
                    String key = taskId + "|" + line.kind().name() + "|" + line.key();
                    backend.quantities.merge(key, -line.consume(), Long::sum);
                }
                backend.setState(taskId, QuestTaskState.COMPLETED);
            }
            if (hideAfterSubmit) backend.availability = QuestAvailability.UNAVAILABLE;
            return new QuestActionReceipt(requestId, submitOutcome,
                    List.of(new QuestActionReceipt.Step("submit", "fake-submit", submitOutcome == QuestActionReceipt.Outcome.CONFIRMED, true)),
                    "fake");
        }

        @Override
        public QuestActionReceipt setCheckbox(String requestId, String taskId, String checkboxId, boolean desired) {
            checkboxCalls++;
            if (checkboxOutcome == QuestActionReceipt.Outcome.CONFIRMED && checkboxUpdates) {
                QuestTaskView t = backend.tasks.get(taskId);
                List<QuestCheckbox> boxes = new ArrayList<>();
                for (QuestCheckbox b : t.checkboxes()) {
                    boxes.add(b.checkboxId().equals(checkboxId)
                            ? new QuestCheckbox(b.checkboxId(), b.labelKey(), desired, b.editable()) : b);
                }
                backend.tasks.put(taskId, new QuestTaskView(t.id(), t.chapterId(), t.title(), t.state(), t.checks(),
                        t.requirements(), t.rewards(), boxes));
            }
            return new QuestActionReceipt(requestId, checkboxOutcome,
                    List.of(new QuestActionReceipt.Step("checkbox", "fake-checkbox", checkboxOutcome == QuestActionReceipt.Outcome.CONFIRMED, false)),
                    "fake");
        }

        @Override
        public QuestActionReceipt claimReward(String requestId, String taskId, String rewardId) {
            rewardCalls++;
            if (rewardOutcome == QuestActionReceipt.Outcome.CONFIRMED && rewardUpdates) {
                QuestTaskView t = backend.tasks.get(taskId);
                List<QuestReward> rewards = new ArrayList<>();
                for (QuestReward r : t.rewards()) {
                    rewards.add(r.rewardId().equals(rewardId)
                            ? new QuestReward(r.rewardId(), r.titleKey(), r.kind(), r.key(), r.amount(), r.available(), true) : r);
                }
                backend.tasks.put(taskId, new QuestTaskView(t.id(), t.chapterId(), t.title(), t.state(), t.checks(),
                        t.requirements(), rewards, t.checkboxes()));
            }
            return new QuestActionReceipt(requestId, rewardOutcome,
                    List.of(new QuestActionReceipt.Step("reward", "fake-reward", rewardOutcome == QuestActionReceipt.Outcome.CONFIRMED, false)),
                    "fake");
        }
    }
}
