package com.rtsforeman.legacy.task;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工单 / 任务中心（第一阶段：只读聚合）。
 *
 * <p>它把各 {@link WorkOrderSource} 的快照收集成统一列表。第一阶段的 source 都是 RTS 域的
 * 适配器（显式类，无反射）；真正的工单存储、提交、调度是后续阶段的事。</p>
 */
public final class TaskHub {
    private final List<WorkOrderSource> sources;

    public TaskHub(List<WorkOrderSource> sources) {
        this.sources = sources == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(sources));
    }

    public static TaskHub of(WorkOrderSource... sources) {
        List<WorkOrderSource> list = new ArrayList<>();
        if (sources != null) for (WorkOrderSource s : sources) if (s != null) list.add(s);
        return new TaskHub(list);
    }

    public List<WorkOrderSource> sources() {
        return sources;
    }

    /** 采一份统一快照；单个 source 失败不影响其他 source。 */
    public Snapshot snapshot() {
        long now = System.currentTimeMillis();
        List<WorkOrder> orders = new ArrayList<>();
        Map<String, String> errors = new LinkedHashMap<>();
        for (WorkOrderSource src : sources) {
            try {
                List<WorkOrder> part = src.snapshot();
                if (part != null) orders.addAll(part);
            } catch (Throwable t) {
                errors.put(src.id(), t.getClass().getSimpleName() + ": " + t.getMessage());
            }
        }
        return new Snapshot(now, orders, errors);
    }

    /** 一份只读快照：orders 已合并，sourceErrors 记录失败的 source。 */
    public static final class Snapshot {
        public final long sampledAt;
        public final List<WorkOrder> orders;
        public final Map<String, String> sourceErrors;

        public Snapshot(long sampledAt, List<WorkOrder> orders, Map<String, String> sourceErrors) {
            this.sampledAt = sampledAt;
            this.orders = orders == null ? Collections.emptyList() : orders;
            this.sourceErrors = sourceErrors == null ? Collections.emptyMap() : sourceErrors;
        }
    }
}
