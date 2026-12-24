package com.gtnhrts.rts.core.task.store;

import com.gtnhrts.rts.api.core.TaskDriver;
import com.gtnhrts.rts.api.core.TaskKind;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Registry mapping one TaskKind to one TaskDriver; registration never calls driver callbacks. */
public final class TaskKindRegistry {

    private final Map<TaskKind, TaskDriver> drivers = new LinkedHashMap<>();

    public void register(TaskKind kind, TaskDriver driver) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(driver, "driver");
        if (drivers.containsKey(kind) || containsDriver(driver)) {
            throw new IllegalArgumentException("rts.core.task.driver-duplicate");
        }
        TaskKind declared = driver.kind();
        if (!kind.equals(declared)) {
            throw new IllegalArgumentException("rts.core.task.driver-duplicate");
        }
        drivers.put(kind, driver);
    }

    public void register(TaskDriver driver) {
        Objects.requireNonNull(driver, "driver");
        register(Objects.requireNonNull(driver.kind(), "driver.kind"), driver);
    }

    public Optional<TaskDriver> find(TaskKind kind) {
        Objects.requireNonNull(kind, "kind");
        return Optional.ofNullable(drivers.get(kind));
    }

    public TaskDriver require(TaskKind kind) {
        return find(kind).orElseThrow(() -> new IllegalArgumentException("rts.core.task.driver-missing"));
    }

    public int size() {
        return drivers.size();
    }

    private boolean containsDriver(TaskDriver candidate) {
        for (TaskDriver existing : drivers.values()) {
            if (existing == candidate) {
                return true;
            }
        }
        return false;
    }
}
