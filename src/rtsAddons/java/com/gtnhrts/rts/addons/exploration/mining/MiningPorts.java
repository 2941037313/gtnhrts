package com.gtnhrts.rts.addons.exploration.mining;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.exploration.ScanScope;
import com.gtnhrts.rts.api.exploration.SurveySnapshot;
import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Neutral main-thread ports. rtsAddons cannot see host automation implementations, so hosts
 * bind these read-only queries/instruction factories explicitly; absence fails closed.
 */
public final class MiningPorts {
    public enum ActionType { BREAK, RETURN }

    public record InventoryView(int freeSlots, int totalSlots, List<ToolGuard.Tool> tools) {
        public InventoryView {
            if (freeSlots < 0 || totalSlots < 0 || freeSlots > totalSlots) {
                throw new IllegalArgumentException("inventory slot counts invalid");
            }
            tools = List.copyOf(Objects.requireNonNull(tools, "tools"));
            for (ToolGuard.Tool tool : tools) Objects.requireNonNull(tool, "tool");
        }
    }

    public record ActionReceipt(ActionType action, ReceiptStatus status, int observed, String key,
            long observedAtTick, String detail) {
        public ActionReceipt {
            Objects.requireNonNull(action, "action");
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(detail, "detail");
            if (observed < 0 || observedAtTick < 0) throw new IllegalArgumentException("receipt counters invalid");
        }

        public boolean counted() {
            return status == ReceiptStatus.CONFIRMED || status == ReceiptStatus.PARTIAL;
        }
    }

    public interface WorldPort {
        WorldSnapshot freshSnapshot();

        /** Ordered safe retreat goals (returnStorage stand first, then confirmed safe positions). */
        List<BlockPos> safePositions(StorageId returnStorage, BlockPos from, WorldSnapshot snapshot);

        /** Additional danger facts not represented in snapshot block tags (entities, void, etc.). */
        boolean externalHazard(BlockPos standPos, WorldSnapshot snapshot);
    }

    public interface InventoryPort {
        InventoryView read();
    }

    public interface ControlPort {
        boolean canAutoRun();

        Optional<ControlLease> activeLease(TaskId taskId);
    }

    public interface ActionPort {
        String breakKind();

        boolean registered(String instructionKind);

        /** Required tool class for this measured ore face; blank/unknown means TOOL_MISSING. */
        String requiredToolClass(OreFaceSelector.OreFace face);

        Instruction breakInstruction(TaskId taskId, InstructionId instructionId,
                OreFaceSelector.OreFace face, ToolGuard.Choice tool, MiningPolicy policy);

        ActionReceipt receipt(InstructionResult result);
    }

    public interface ReturnPort {
        boolean available();

        String returnKind();

        boolean registered();

        boolean storageReady(StorageId storage, TaskId taskId);

        Instruction returnInstruction(TaskId taskId, InstructionId instructionId, StorageId storage,
                Map<String, Integer> confirmedOreKeys, MiningPolicy policy);

        ActionReceipt receipt(InstructionResult result);
    }

    public interface SurveyPort {
        SurveySnapshot snapshot(int dimension);

        /** Only called after a confirmed break receipt; false means evidence write failed/unknown. */
        boolean recordBroken(String depositId, OreFaceSelector.OreFace face, long tick, int confirmedBroken);

        /** Only called after a fresh confirmed depletion recheck. */
        boolean markDepleted(String depositId, String reason, long tick, OreFaceSelector.OreFace lastFace);
    }

    private final WorldPort world;
    private final InventoryPort inventory;
    private final ActionPort action;
    private final ReturnPort returns;
    private final SurveyPort survey;
    private final ControlPort control;

    public MiningPorts(WorldPort world, InventoryPort inventory, ActionPort action, ReturnPort returns,
            SurveyPort survey, ControlPort control) {
        this.world = Objects.requireNonNull(world, "world");
        this.inventory = Objects.requireNonNull(inventory, "inventory");
        this.action = Objects.requireNonNull(action, "action");
        this.returns = Objects.requireNonNull(returns, "returns");
        this.survey = Objects.requireNonNull(survey, "survey");
        this.control = Objects.requireNonNull(control, "control");
    }

    public WorldPort world() { return world; }
    public InventoryPort inventory() { return inventory; }
    public ActionPort action() { return action; }
    public ReturnPort returns() { return returns; }
    public SurveyPort survey() { return survey; }
    public ControlPort control() { return control; }

    public static final String BREAK_KIND = "automation.break";
    public static final String RETURN_KIND = "automation.deposit";
}
