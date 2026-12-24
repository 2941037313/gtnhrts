package com.gtnhrts.rts.core.task.store;

import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.api.core.TaskProgress;
import com.gtnhrts.rts.api.core.TaskSpec;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.DecodeContext;
import com.gtnhrts.rts.api.data.EncodeContext;
import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.core.task.model.TaskDocument;
import com.gtnhrts.rts.core.task.model.TaskGroupRecord;
import com.gtnhrts.rts.core.task.model.TaskRecord;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Strict dataVersion=1 codec for the single `tasks` document using only api.data.Json. */
public final class TaskDocumentCodec implements Codec<TaskDocument> {

    private static final Set<String> DOC_FIELDS = Set.of("dataVersion", "tasks", "groups");
    private static final Set<String> TASK_FIELDS = Set.of("id", "spec", "state", "progress",
            "revision", "failure", "activeInstruction", "waitReasonKey", "waitUntilTick",
            "wakeRequested", "createdAtTick", "stateSinceTick", "lastProgressTick", "updatedAtTick");
    private static final Set<String> SPEC_FIELDS = Set.of("kind", "titleKey", "parent", "params");
    private static final Set<String> PROGRESS_FIELDS = Set.of("done", "total", "detailKey");
    private static final Set<String> FAILURE_FIELDS = Set.of("code", "messageKey", "args", "retryable");
    private static final Set<String> GROUP_FIELDS = Set.of("parent", "orderedChildren", "revision");

    @Override
    public int dataVersion() {
        return TaskDocument.DATA_VERSION;
    }

    @Override
    public Json encode(EncodeContext ctx, TaskDocument value) {
        Objects.requireNonNull(ctx, "ctx");
        if (value == null) {
            throw new DataCodecException("$", "task document must not be null");
        }
        List<Json> tasks = new ArrayList<>();
        for (TaskRecord task : value.tasks()) {
            tasks.add(encodeTask(task));
        }
        List<Json> groups = new ArrayList<>();
        for (TaskGroupRecord group : value.groups()) {
            groups.add(encodeGroup(group));
        }
        return obj("dataVersion", num(value.dataVersion()), "tasks", new Json.Arr(tasks),
                "groups", new Json.Arr(groups));
    }

    @Override
    public TaskDocument decode(DecodeContext ctx, Json json) {
        Objects.requireNonNull(ctx, "ctx");
        if (json == null) {
            throw error("$", "document must not be null");
        }
        Json.Obj root = object(json, "$");
        exact(root, "$", DOC_FIELDS);
        int version = integer(root.fields().get("dataVersion"), "$.dataVersion");
        if (version != TaskDocument.DATA_VERSION) {
            throw error("$.dataVersion", "unsupported task document version");
        }
        List<TaskRecord> tasks = new ArrayList<>();
        List<Json> taskItems = array(root.fields().get("tasks"), "$.tasks");
        for (int i = 0; i < taskItems.size(); i++) {
            tasks.add(decodeTask(taskItems.get(i), "$.tasks[" + i + "]"));
        }
        List<TaskGroupRecord> groups = new ArrayList<>();
        List<Json> groupItems = array(root.fields().get("groups"), "$.groups");
        for (int i = 0; i < groupItems.size(); i++) {
            groups.add(decodeGroup(groupItems.get(i), "$.groups[" + i + "]"));
        }
        try {
            return new TaskDocument(version, tasks, groups);
        } catch (RuntimeException invalid) {
            throw error("$", "task document invariant failed: " + invalid.getMessage());
        }
    }

    private static Json encodeTask(TaskRecord task) {
        TaskSpec spec = task.spec();
        Map<String, Json> params = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : spec.params().entrySet()) {
            params.put(entry.getKey(), new Json.Str(entry.getValue()));
        }
        Json specJson = obj("kind", new Json.Str(spec.kind().id()), "titleKey", new Json.Str(spec.titleKey()),
                "parent", spec.parent() == null ? new Json.Nil() : new Json.Str(spec.parent().canonical()),
                "params", new Json.Obj(params));
        TaskProgress p = task.progress();
        Json progressJson = obj("done", num(p.done()), "total", num(p.total()),
                "detailKey", new Json.Str(p.detailKey()));
        Json failureJson = task.failure() == null ? new Json.Nil() : encodeFailure(task.failure());
        return obj("id", new Json.Str(task.id().canonical()), "spec", specJson,
                "state", new Json.Str(task.state().name()), "progress", progressJson,
                "revision", num(task.revision()), "failure", failureJson,
                "activeInstruction", task.activeInstruction() == null ? new Json.Nil()
                        : new Json.Str(task.activeInstruction().canonical()),
                "waitReasonKey", task.waitReasonKey() == null ? new Json.Nil()
                        : new Json.Str(task.waitReasonKey()),
                "waitUntilTick", num(task.waitUntilTick()),
                "wakeRequested", new Json.Bool(task.wakeRequested()),
                "createdAtTick", num(task.createdAtTick()), "stateSinceTick", num(task.stateSinceTick()),
                "lastProgressTick", num(task.lastProgressTick()),
                "updatedAtTick", num(task.updatedAtTick()));
    }

    private static Json encodeFailure(TaskFailure failure) {
        Map<String, Json> args = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : failure.args().entrySet()) {
            args.put(entry.getKey(), new Json.Str(entry.getValue()));
        }
        return obj("code", new Json.Str(failure.code()), "messageKey", new Json.Str(failure.messageKey()),
                "args", new Json.Obj(args), "retryable", new Json.Bool(failure.retryable()));
    }

    private static Json encodeGroup(TaskGroupRecord group) {
        List<Json> children = new ArrayList<>();
        for (TaskId child : group.orderedChildren()) {
            children.add(new Json.Str(child.canonical()));
        }
        return obj("parent", group.parent() == null ? new Json.Nil() : new Json.Str(group.parent().canonical()),
                "orderedChildren", new Json.Arr(children), "revision", num(group.revision()));
    }

    private static TaskRecord decodeTask(Json json, String path) {
        Json.Obj o = object(json, path);
        exact(o, path, TASK_FIELDS);
        try {
            TaskId id = TaskId.parse(string(o.fields().get("id"), path + ".id"));
            TaskSpec spec = decodeSpec(o.fields().get("spec"), path + ".spec");
            TaskState state = TaskState.valueOf(string(o.fields().get("state"), path + ".state"));
            Json.Obj progressObj = object(o.fields().get("progress"), path + ".progress");
            exact(progressObj, path + ".progress", PROGRESS_FIELDS);
            TaskProgress progress = new TaskProgress(
                    integer(progressObj.fields().get("done"), path + ".progress.done"),
                    integer(progressObj.fields().get("total"), path + ".progress.total"),
                    string(progressObj.fields().get("detailKey"), path + ".progress.detailKey"));
            long revision = positiveLong(o.fields().get("revision"), path + ".revision");
            TaskFailure failure = null;
            if (!(o.fields().get("failure") instanceof Json.Nil)) {
                failure = decodeFailure(o.fields().get("failure"), path + ".failure");
            }
            InstructionId active = null;
            if (!(o.fields().get("activeInstruction") instanceof Json.Nil)) {
                active = InstructionId.parse(string(o.fields().get("activeInstruction"),
                        path + ".activeInstruction"));
            }
            String waitReason = null;
            if (!(o.fields().get("waitReasonKey") instanceof Json.Nil)) {
                waitReason = string(o.fields().get("waitReasonKey"), path + ".waitReasonKey");
            }
            long waitUntil = nonNegativeLong(o.fields().get("waitUntilTick"), path + ".waitUntilTick");
            boolean wake = bool(o.fields().get("wakeRequested"), path + ".wakeRequested");
            long created = nonNegativeLong(o.fields().get("createdAtTick"), path + ".createdAtTick");
            long since = nonNegativeLong(o.fields().get("stateSinceTick"), path + ".stateSinceTick");
            long progressTick = nonNegativeLong(o.fields().get("lastProgressTick"),
                    path + ".lastProgressTick");
            long updated = nonNegativeLong(o.fields().get("updatedAtTick"), path + ".updatedAtTick");
            return new TaskRecord(id, spec, state, progress, revision, failure, active, waitReason,
                    waitUntil, wake, created, since, progressTick, updated);
        } catch (DataCodecException failure) {
            throw failure;
        } catch (RuntimeException invalid) {
            throw error(path, "invalid task record: " + invalid.getMessage());
        }
    }

    private static TaskSpec decodeSpec(Json json, String path) {
        Json.Obj o = object(json, path);
        exact(o, path, SPEC_FIELDS);
        TaskKind kind;
        try {
            kind = TaskKind.of(string(o.fields().get("kind"), path + ".kind"));
        } catch (RuntimeException invalid) {
            throw error(path + ".kind", "invalid task kind");
        }
        String title = string(o.fields().get("titleKey"), path + ".titleKey");
        TaskId parent = null;
        if (!(o.fields().get("parent") instanceof Json.Nil)) {
            try {
                parent = TaskId.parse(string(o.fields().get("parent"), path + ".parent"));
            } catch (RuntimeException invalid) {
                throw error(path + ".parent", "invalid parent task id");
            }
        }
        Map<String, String> params = stringMap(o.fields().get("params"), path + ".params");
        try {
            return new TaskSpec(kind, title, parent, params);
        } catch (RuntimeException invalid) {
            throw error(path, "invalid task spec");
        }
    }

    private static TaskFailure decodeFailure(Json json, String path) {
        Json.Obj o = object(json, path);
        exact(o, path, FAILURE_FIELDS);
        try {
            return new TaskFailure(string(o.fields().get("code"), path + ".code"),
                    string(o.fields().get("messageKey"), path + ".messageKey"),
                    stringMap(o.fields().get("args"), path + ".args"),
                    bool(o.fields().get("retryable"), path + ".retryable"));
        } catch (DataCodecException failure) {
            throw failure;
        } catch (RuntimeException invalid) {
            throw error(path, "invalid task failure");
        }
    }

    private static TaskGroupRecord decodeGroup(Json json, String path) {
        Json.Obj o = object(json, path);
        exact(o, path, GROUP_FIELDS);
        TaskId parent = null;
        if (!(o.fields().get("parent") instanceof Json.Nil)) {
            try {
                parent = TaskId.parse(string(o.fields().get("parent"), path + ".parent"));
            } catch (RuntimeException invalid) {
                throw error(path + ".parent", "invalid group parent id");
            }
        }
        List<Json> items = array(o.fields().get("orderedChildren"), path + ".orderedChildren");
        List<TaskId> children = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            try {
                children.add(TaskId.parse(string(items.get(i),
                        path + ".orderedChildren[" + i + "]")));
            } catch (RuntimeException invalid) {
                throw error(path + ".orderedChildren[" + i + "]", "invalid child task id");
            }
        }
        long revision = nonNegativeLong(o.fields().get("revision"), path + ".revision");
        try {
            return new TaskGroupRecord(parent, children, revision);
        } catch (RuntimeException invalid) {
            throw error(path, "invalid task group");
        }
    }

    private static Map<String, String> stringMap(Json json, String path) {
        Json.Obj o = object(json, path);
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, Json> entry : o.fields().entrySet()) {
            if (!(entry.getValue() instanceof Json.Str s)) {
                throw error(path + "." + entry.getKey(), "expected string value");
            }
            result.put(entry.getKey(), s.value());
        }
        return result;
    }

    private static Json.Obj object(Json json, String path) {
        if (!(json instanceof Json.Obj o)) {
            throw error(path, "expected object");
        }
        return o;
    }

    private static List<Json> array(Json json, String path) {
        if (!(json instanceof Json.Arr a)) {
            throw error(path, "expected array");
        }
        return a.items();
    }

    private static String string(Json json, String path) {
        if (!(json instanceof Json.Str s)) {
            throw error(path, "expected string");
        }
        return s.value();
    }

    private static boolean bool(Json json, String path) {
        if (!(json instanceof Json.Bool b)) {
            throw error(path, "expected boolean");
        }
        return b.value();
    }

    private static int integer(Json json, String path) {
        if (!(json instanceof Json.Num n)) {
            throw error(path, "expected integer");
        }
        try {
            return n.value().intValueExact();
        } catch (ArithmeticException invalid) {
            throw error(path, "integer out of range");
        }
    }

    private static long nonNegativeLong(Json json, String path) {
        long value = longValue(json, path);
        if (value < 0L) {
            throw error(path, "expected non-negative integer");
        }
        return value;
    }

    private static long positiveLong(Json json, String path) {
        long value = longValue(json, path);
        if (value < 1L) {
            throw error(path, "expected positive integer");
        }
        return value;
    }

    private static long longValue(Json json, String path) {
        if (!(json instanceof Json.Num n)) {
            throw error(path, "expected integer");
        }
        try {
            return n.value().longValueExact();
        } catch (ArithmeticException invalid) {
            throw error(path, "long out of range");
        }
    }

    private static void exact(Json.Obj o, String path, Set<String> expected) {
        if (!o.fields().keySet().equals(expected)) {
            Set<String> unknown = new LinkedHashSet<>(o.fields().keySet());
            unknown.removeAll(expected);
            if (!unknown.isEmpty()) {
                throw error(path + "." + unknown.iterator().next(), "unknown field");
            }
            Set<String> missing = new LinkedHashSet<>(expected);
            missing.removeAll(o.fields().keySet());
            throw error(path + "." + missing.iterator().next(), "missing field");
        }
    }

    private static DataCodecException error(String path, String reason) {
        return new DataCodecException(path, reason);
    }

    private static Json.Num num(int value) {
        return new Json.Num(BigDecimal.valueOf(value));
    }

    private static Json.Num num(long value) {
        return new Json.Num(BigDecimal.valueOf(value));
    }

    private static Json.Obj obj(Object... pairs) {
        Map<String, Json> fields = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            fields.put((String) pairs[i], (Json) pairs[i + 1]);
        }
        return new Json.Obj(fields);
    }
}
