package com.gtnhrts.rts.automation.step1.storage;

import com.gtnhrts.rts.automation.storage.flow.StorageFlowOrchestrator;
import com.gtnhrts.rts.automation.storage.flow.StorageFlowWiring;
import com.gtnhrts.rts.core.action.InstructionHandlerRegistry;
import com.gtnhrts.rts.core.task.store.TaskKindRegistry;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Register-once hooks for W7. The task-kind registry and instruction-handler registry reject
 * duplicates, so drivers and the five storage-flow handlers are registered once at module load
 * with a supplier that resolves the CURRENT world-scoped {@link Step1StorageService}; per-world
 * state lives in that service and is rebound on every world enter.
 *
 * <pre>
 * // AutomationModule.onLoad / Step1Runtime (once):
 * Step1StorageWiring.registerDrivers(taskKindRegistry, this::currentStorageSession);
 * Step1StorageWiring.registerFlowHandlers(instructionHandlerRegistry, this::currentStorageSession);
 * Step1StorageCommands.register(commandRegistry, moduleId, this::currentStorageSession, taskService);
 * // World enter (per world):
 * currentStorage = Step1StorageService.create(...);  // install() is implicit
 * // World exit:
 * currentStorage.dispose(); currentStorage = null;
 * </pre>
 */
public final class Step1StorageWiring {
    private Step1StorageWiring() {
    }

    /** Registers both W3 task drivers once ({@code step1.inventory_check}, {@code step1.storage_transfer}). */
    public static void registerDrivers(TaskKindRegistry registry, Supplier<Step1StorageService> sessions) {
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(sessions, "sessions");
        registry.register(new InventoryCheckDriver(sessions));
        registry.register(new StorageTransferDriver(sessions));
    }

    /**
     * Registers the five P043 handlers ({@code automation.fetch/deposit/stash/return/surplus}) once.
     * Each handler resolves the current world session at {@code begin}; with no active world the
     * factory throws and the handler fails closed with {@code RTS-INT-016} / begin-unavailable
     * (never a global/static session).
     */
    public static void registerFlowHandlers(InstructionHandlerRegistry registry,
            Supplier<Step1StorageService> sessions) {
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(sessions, "sessions");
        StorageFlowWiring.register(registry, flowFactory(sessions));
    }

    /** P043 factory resolving the current world session; throws when no world session is active. */
    public static StorageFlowOrchestrator.Factory flowFactory(Supplier<Step1StorageService> sessions) {
        Objects.requireNonNull(sessions, "sessions");
        return () -> {
            Step1StorageService session = sessions.get();
            if (session == null || !session.installed()) {
                throw new IllegalStateException("no active step1 storage session");
            }
            return session.newFlowOrchestrator();
        };
    }
}
