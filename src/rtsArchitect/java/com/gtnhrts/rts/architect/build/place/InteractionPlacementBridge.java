package com.gtnhrts.rts.architect.build.place;

import com.gtnhrts.rts.api.build.BlockIdentity;
import java.util.List;
import java.util.Map;

/**
 * Injected P041/P046/host bridge boundary. P091 deliberately ships no real side-effect adapter.
 * A host may implement submit/submitBatch over unified instructions and readback over a trusted
 * observation. Missing/unconfirmed operations must fail closed; P091 never calls Minecraft.
 */
public interface InteractionPlacementBridge {
    record Dispatch(boolean delivered, String code, Map<String,String> evidence) {
        public Dispatch { code = code == null ? "" : code; evidence = Map.copyOf(evidence == null ? Map.of() : evidence); }
    }
    record CellDispatch(int index, boolean delivered, String code, Map<String,String> evidence) {
        public CellDispatch { if (index < 0) throw new IllegalArgumentException("index"); code = code == null ? "" : code; evidence = Map.copyOf(evidence == null ? Map.of() : evidence); }
    }
    record BatchDispatch(boolean batchAvailable, List<CellDispatch> cells, String code, Map<String,String> evidence) {
        public BatchDispatch { cells = List.copyOf(cells == null ? List.of() : cells); code = code == null ? "" : code; evidence = Map.copyOf(evidence == null ? Map.of() : evidence); }
    }
    record Readback(boolean available, BlockIdentity identity, Map<String,String> config) {
        public Readback { config = Map.copyOf(config == null ? Map.of() : config); }
    }
    boolean supports(com.gtnhrts.rts.api.build.CellAction action);
    Dispatch submit(PlacementRequest request);
    default BatchDispatch submitBatch(List<PlacementRequest> requests) { return new BatchDispatch(false, List.of(), "RTS-BLD-032", Map.of("reason", "batchUnsupported")); }
    Readback readback(PlacementRequest request);
}
