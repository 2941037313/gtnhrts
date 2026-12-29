package com.gtnhrts.rts.automation.step1.storage;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionPolicy;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.autocore.storage.flow.FlowArgs;
import com.gtnhrts.rts.autocore.storage.flow.FlowConstraints;
import com.gtnhrts.rts.autocore.storage.flow.FlowRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared W3 request encoding for {@code step1.storage_transfer}: strict task params, the P043
 * {@link FlowRequest} (FETCH from one chest / DEPOSIT into one chest) and the resulting
 * {@code automation.fetch}/{@code automation.deposit} instruction. No direct inventory write exists.
 */
public final class Step1StorageRequests {
    public static final int MIN_COUNT = 1;
    /** Upper bound for one W3 transfer task (one stack); larger moves must be split by the caller. */
    public static final int MAX_COUNT = 64;
    /** Bounded instruction budget; the underlying flow/transfer clicks are bounded separately. */
    public static final int INSTRUCTION_TIMEOUT_TICKS = 800;
    public static final int MAX_BATCHES = 8;
    public static final int MAX_CLICKS_PER_STEP = 10;

    public static final String PARAM_STORAGE = "storage";
    public static final String PARAM_PROVIDER = "provider";
    public static final String PARAM_ITEM = "item";
    public static final String PARAM_COUNT = "count";
    public static final String PARAM_DIRECTION = "direction";

    private Step1StorageRequests() {
    }

    public record TransferArgs(StorageRef storage, ItemKey item, int count, Step1TransferDirection direction) {
        public TransferArgs {
            if (storage == null || item == null || direction == null) throw new IllegalArgumentException("args");
            if (count < MIN_COUNT || count > MAX_COUNT) throw new IllegalArgumentException("count out of range");
        }
    }

    /** Strict param map for the {@code step1.storage_transfer} task; exactly five keys, bounded values. */
    public static Map<String, String> encodeParams(TransferArgs args) {
        if (args == null) throw new IllegalArgumentException("args required");
        LinkedHashMap<String, String> params = new LinkedHashMap<>();
        params.put(PARAM_STORAGE, args.storage().id().value());
        params.put(PARAM_PROVIDER, args.storage().providerId());
        params.put(PARAM_ITEM, args.item().canonical());
        params.put(PARAM_COUNT, Integer.toString(args.count()));
        params.put(PARAM_DIRECTION, args.direction().token());
        return java.util.Collections.unmodifiableMap(params);
    }

    /** Strict decode; any missing, extra, empty, oversized or out-of-range field is rejected. */
    public static TransferArgs decodeParams(Map<String, String> params) {
        if (params == null || params.size() != 5) throw new IllegalArgumentException("exact transfer params required");
        for (String required : List.of(PARAM_STORAGE, PARAM_PROVIDER, PARAM_ITEM, PARAM_COUNT, PARAM_DIRECTION)) {
            if (!params.containsKey(required)) throw new IllegalArgumentException("missing " + required);
        }
        String storageId = params.get(PARAM_STORAGE);
        if (storageId == null || storageId.isBlank() || storageId.length() > 128) {
            throw new IllegalArgumentException("bad storage id");
        }
        String provider = params.get(PARAM_PROVIDER);
        if (provider == null || provider.isBlank() || provider.length() > 64) {
            throw new IllegalArgumentException("bad provider id");
        }
        Step1TransferDirection direction = Step1TransferDirection.parse(params.get(PARAM_DIRECTION));
        int count = parseCount(params.get(PARAM_COUNT));
        ItemKey item = Step1StorageKeys.parseItem(params.get(PARAM_ITEM));
        return new TransferArgs(new StorageRef(new StorageId(storageId), provider), item, count, direction);
    }

    /** Strict count parser: ASCII digits only, no sign/whitespace/leading zero, 1..64. */
    public static int parseCount(String raw) {
        if (raw == null || !raw.matches("[1-9][0-9]?")) throw new IllegalArgumentException("bad count");
        int value;
        try {
            value = Integer.parseInt(raw);
        } catch (NumberFormatException overflow) {
            throw new IllegalArgumentException("bad count");
        }
        if (value < MIN_COUNT || value > MAX_COUNT) throw new IllegalArgumentException("count out of range");
        return value;
    }

    /** Flow id is stable per task+direction so a replay can never be re-labelled as a new flow. */
    public static String flowId(TaskId taskId, Step1TransferDirection direction) {
        if (taskId == null || direction == null) throw new IllegalArgumentException("task/direction");
        String id = taskId.canonical() + ":" + direction.token();
        if (id.length() > 128) throw new IllegalArgumentException("flow id too long");
        return id;
    }

    /**
     * Builds the exact P043 flow request: FETCH = chest source -> player; DEPOSIT = player -> chest
     * target. Partial movement is disabled on both directions so an under-supplied request fails
     * before any click instead of silently moving less than requested.
     */
    public static FlowRequest flowRequest(String flowId, TransferArgs args) {
        if (args == null) throw new IllegalArgumentException("args required");
        FlowConstraints constraints = new FlowConstraints(false, false, false, true, false,
                MAX_BATCHES, MAX_CLICKS_PER_STEP);
        List<ResourceAmount> items = List.of(new ResourceAmount(args.item(), args.count(), args.item().unit()));
        if (args.direction() == Step1TransferDirection.FETCH) {
            return new FlowRequest(flowId, args.direction().flowKind(), items, List.of(),
                    List.of(args.storage().id()), null, List.of(), List.of(), constraints);
        }
        return new FlowRequest(flowId, args.direction().flowKind(), items, List.of(), List.of(),
                args.storage().id(), List.of(), List.of(), constraints);
    }

    /** The encoded instruction is the only path that moves items; it is issued once and never replayed. */
    public static Instruction instruction(InstructionId instructionId, TaskId taskId, String flowId,
            TransferArgs args) {
        FlowRequest request = flowRequest(flowId, args);
        return new Instruction(instructionId, taskId, args.direction().instructionKind(),
                FlowArgs.encode(request), InstructionPolicy.world(INSTRUCTION_TIMEOUT_TICKS, true));
    }

    /**
     * Stable evidence token identical to P043's {@code StorageFlowOrchestrator.evidenceToken}; used
     * only to read back the terminal evidence keys (item.&lt;token&gt;.confirmed/requested/residual).
     */
    public static String evidenceToken(ResourceKey key) {
        if (key instanceof ItemKey item) {
            return item.itemId().replace(':', '.') + "@" + item.meta()
                    + (item.normalizedNbt().isEmpty() ? "" : "."
                    + Integer.toUnsignedString(item.normalizedNbt().hashCode(), 16));
        }
        if (key instanceof FluidKey fluid) {
            return fluid.fluidName().replace(':', '.')
                    + (fluid.normalizedNbt().isEmpty() ? "" : "."
                    + Integer.toUnsignedString(fluid.normalizedNbt().hashCode(), 16));
        }
        return "resource." + Integer.toUnsignedString(key.canonical().hashCode(), 16);
    }

    public static String evidenceKey(String suffix, ResourceKey key) {
        return "item." + evidenceToken(key) + "." + suffix;
    }
}
