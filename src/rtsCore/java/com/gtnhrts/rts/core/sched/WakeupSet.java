package com.gtnhrts.rts.core.sched;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Pure wakeup evaluation for WAITING tasks at the start of a scheduler tick. */
public final class WakeupSet {
    private final Set<TaskId> timerDue;
    private final Set<TaskId> childrenDone;
    private final Set<TaskId> woken;
    private final Set<TaskId> resultReady;

    private WakeupSet(Set<TaskId> timerDue, Set<TaskId> childrenDone, Set<TaskId> woken,
            Set<TaskId> resultReady) {
        this.timerDue = Set.copyOf(timerDue);
        this.childrenDone = Set.copyOf(childrenDone);
        this.woken = Set.copyOf(woken);
        this.resultReady = Set.copyOf(resultReady);
    }

    public static WakeupSet evaluate(TaskSchedulePort port, List<TaskView> snapshots, long tick,
            Set<TaskId> resultReadyTasks) {
        Map<TaskId, TaskView> byId = new java.util.LinkedHashMap<>();
        for (TaskView view : snapshots) if (view != null) byId.put(view.id(), view);
        Set<TaskId> timers = new LinkedHashSet<>();
        Set<TaskId> children = new LinkedHashSet<>();
        Set<TaskId> woken = new LinkedHashSet<>();
        Set<TaskId> result = new LinkedHashSet<>();
        for (TaskView view : snapshots) {
            if (view == null || view.state() != TaskState.WAITING) continue;
            TaskSchedulePort.WaitInfo info = port.waitInfo(view.id()).orElse(null);
            if (info != null) {
                if (info.wakeAtTick() > 0L && tick >= info.wakeAtTick()) timers.add(view.id());
                if (info.woken()) woken.add(view.id());
            }
            if (!view.children().isEmpty()) {
                boolean allTerminal = true;
                for (TaskId child : view.children()) {
                    TaskView childView = byId.get(child);
                    if (childView == null || !childView.state().isTerminal()) {
                        allTerminal = false;
                        break;
                    }
                }
                if (allTerminal) children.add(view.id());
            }
            if (resultReadyTasks != null && resultReadyTasks.contains(view.id())) result.add(view.id());
        }
        return new WakeupSet(timers, children, woken, result);
    }

    public boolean timerDue(TaskId id) { return timerDue.contains(id); }
    public boolean childrenDone(TaskId id) { return childrenDone.contains(id); }
    public boolean woken(TaskId id) { return woken.contains(id); }
    public boolean resultReady(TaskId id) { return resultReady.contains(id); }
    public boolean runnable(TaskId id) {
        return timerDue(id) || childrenDone(id) || woken(id) || resultReady(id);
    }
    public Set<TaskId> runnableTasks() {
        Set<TaskId> all = new LinkedHashSet<>();
        all.addAll(timerDue); all.addAll(childrenDone); all.addAll(woken); all.addAll(resultReady);
        return Set.copyOf(all);
    }
}
