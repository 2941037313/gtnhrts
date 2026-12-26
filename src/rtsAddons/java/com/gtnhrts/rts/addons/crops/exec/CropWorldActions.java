package com.gtnhrts.rts.addons.crops.exec;

import com.gtnhrts.rts.addons.crops.model.CropSpeciesId;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.List;
import java.util.Map;

/**
 * Package-neutral injected world adapter. rtsAddons cannot see P043/P046 runtime implementations.
 * Implementations must route real effects through the owning gateways and return receipts;
 * absent/unsupported returns fail closed, in particular action status UNCONFIRMED is never success.
 */
public interface CropWorldActions {
    enum Status { CONFIRMED, PARTIAL, REJECTED, UNCONFIRMED }
    /** One observed planned cell; all suitability flags are facts, UNKNOWN is represented by loaded=false. */
    record CellObservation(WorldPos pos, CropSpeciesId species, boolean loaded, boolean planned, boolean soilOk,
            boolean waterOk, boolean lightOk, boolean keyBlockOk, boolean obstruction, boolean dangerous,
            boolean standingAvailable, boolean withinReach, boolean buildingOrDisplay, boolean occupiedByOther,
            boolean plantPresent, boolean mature, boolean alive, boolean parent, boolean displayCrop) {
        public CellObservation {
            if (pos == null) throw new IllegalArgumentException("pos");
        }
    }
    record FieldInspection(String fieldId, boolean planned, boolean loaded, List<CellObservation> cells,
            ToolDurabilityGuard.ToolState tool, int plannedParents, long worldRevision, long observedAtTick) {
        public FieldInspection {
            if (fieldId == null || fieldId.isBlank() || cells == null || tool == null || plannedParents < 0
                    || worldRevision < 0 || observedAtTick < 0) throw new IllegalArgumentException("inspection");
            cells = List.copyOf(cells);
        }
        public CellObservation cellAt(WorldPos pos) {
            for (CellObservation cell : cells) if (cell.pos().equals(pos)) return cell;
            return null;
        }
        public int aliveParents() {
            return (int) cells.stream().filter(c -> c.alive() && c.parent() && !c.displayCrop()
                    && !c.buildingOrDisplay()).count();
        }
    }
    record ActionReceipt(Status status, int confirmedAmount, int lostAmount, int dropsSeen, int storedAmount,
            Map<ItemKey, Integer> storedByKey, List<String> receiptIds, int toolRemainingAfter, String detail) {
        public ActionReceipt {
            if (status == null || confirmedAmount < 0 || lostAmount < 0 || dropsSeen < 0 || storedAmount < 0
                    || toolRemainingAfter < -1 || detail == null) throw new IllegalArgumentException("receipt");
            storedByKey = Map.copyOf(storedByKey == null ? Map.of() : storedByKey);
            receiptIds = List.copyOf(receiptIds == null ? List.of() : receiptIds);
        }
        public static ActionReceipt rejected(String code) { return new ActionReceipt(Status.REJECTED, 0, 0, 0, 0,
                Map.of(), List.of(), -1, code); }
        public static ActionReceipt unconfirmed(String detail, List<String> ids) {
            return new ActionReceipt(Status.UNCONFIRMED, 0, 0, 0, 0, Map.of(), ids, -1, detail);
        }
    }
    FieldInspection inspect(String instructionId, CropExecArgs args, long tick);
    ActionReceipt apply(String instructionId, String operationId, CropExecArgs args, long tick);
    /** Cancel/release any pending, never a replay; implementations may make this a no-op. */
    default void abortPending(String instructionId, String reason) { }
}
