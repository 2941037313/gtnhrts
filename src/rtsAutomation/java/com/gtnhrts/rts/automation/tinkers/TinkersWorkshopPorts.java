package com.gtnhrts.rts.automation.tinkers;

import com.gtnhrts.rts.api.interact.InteractionPort;
import com.gtnhrts.rts.api.plan.Receipt;
import com.gtnhrts.rts.api.plan.ToolJobState;
import com.gtnhrts.rts.api.plan.ToolOperation;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Neutral host seams for P075. Default tests use in-memory fakes. A production host binds the
 * observation source (P029/reflection/P053), the real C03 InteractionPort, a P009-backed journal
 * and a C02 ReservationLedger adapter. P075 itself never writes a DataStore or world.
 */
public interface TinkersWorkshopPorts {
    TinkersObservation observe();

    InteractionPort interaction();

    Journal journal();

    Reservations reservations();

    /** Immutable, tick-scoped read model supplied by the host. */
    record TinkersObservation(
            TinkersStatus status,
            List<TinkersToolState> tools,
            List<TinkersStation> stations,
            TinkersStock stock,
            List<TinkersRecipe> recipes,
            long tick,
            long revision) {
        public TinkersObservation {
            Objects.requireNonNull(status, "status");
            tools = List.copyOf(Objects.requireNonNull(tools, "tools"));
            stations = List.copyOf(Objects.requireNonNull(stations, "stations"));
            stock = Objects.requireNonNull(stock, "stock");
            recipes = List.copyOf(Objects.requireNonNull(recipes, "recipes"));
            if (tick < 0 || revision < 0) throw new IllegalArgumentException("tick/revision must be >= 0");
        }
    }

    /**
     * Durable-intent seam. Implementations must persist only the small record below (no plan,
     * no item stacks, no window handles). P075 ships memory fake only; real P009 binding is a
     * shared follow-up (C09 has no tinkers kind).
     */
    interface Journal {
        Optional<TinkersJobRecord> load(String jobId);

        void save(TinkersJobRecord record);
    }

    /**
     * C02-facing seam. reserveStep reserves consumables plus reusable tools/molds; confirmStep is
     * called only after VERIFY_OUTPUT evidence (TOOL/reusable entries must not be consumed), and
     * releaseStep releases still-held reservations. Unknown/partial results never auto-release.
     */
    interface Reservations {
        boolean reserveStep(String jobId, int stepIndex, TinkersStep step);

        void confirmStep(String jobId, int stepIndex, TinkersStep step);

        void releaseStep(String jobId, int stepIndex, String reasonKey);
    }

    /** Persistent intent/progress only; no plan, station snapshot, ItemStack, NBT or token. */
    record TinkersJobRecord(
            String jobId,
            String toolId,
            String toolClass,
            ToolOperation operation,
            String targetSlot,
            String targetMaterial,
            String upgradeId,
            boolean newBuildConfirmed,
            ToolJobState state,
            int stepIndex,
            String pendingOpId,
            String failureCode,
            String failureKey,
            List<Receipt> receipts,
            long updatedAtTick) {
        public TinkersJobRecord {
            Objects.requireNonNull(jobId, "jobId");
            Objects.requireNonNull(toolId, "toolId");
            Objects.requireNonNull(toolClass, "toolClass");
            Objects.requireNonNull(operation, "operation");
            Objects.requireNonNull(targetSlot, "targetSlot");
            Objects.requireNonNull(targetMaterial, "targetMaterial");
            Objects.requireNonNull(upgradeId, "upgradeId");
            Objects.requireNonNull(state, "state");
            Objects.requireNonNull(pendingOpId, "pendingOpId");
            Objects.requireNonNull(failureCode, "failureCode");
            Objects.requireNonNull(failureKey, "failureKey");
            receipts = List.copyOf(Objects.requireNonNull(receipts, "receipts"));
            if (jobId.isBlank()) throw new IllegalArgumentException("jobId required");
            if (stepIndex < 0 || updatedAtTick < 0) throw new IllegalArgumentException("stepIndex/tick must be >= 0");
        }

        public boolean active() {
            return state != ToolJobState.DONE && state != ToolJobState.FAILED;
        }
    }
}
