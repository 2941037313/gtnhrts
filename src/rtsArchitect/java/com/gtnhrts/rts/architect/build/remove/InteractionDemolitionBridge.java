package com.gtnhrts.rts.architect.build.remove;

import com.gtnhrts.rts.api.build.BlockIdentity;
import java.util.Map;

/**
 * Injected P041/P046/host boundary. P092 ships no real side-effect adapter and never simulates
 * Minecraft breaking, NBT, MM internals, inventories or server packets.
 */
public interface InteractionDemolitionBridge {
    record Dispatch(boolean delivered, String code, Map<String,String> evidence) { public Dispatch { code = code == null ? "" : code; evidence = Map.copyOf(evidence == null ? Map.of() : evidence); } }
    record Readback(boolean available, BlockIdentity observed) { }
    boolean supports();
    Dispatch submit(DemolitionRequest request);
    Readback readback(DemolitionRequest request);
    default Map<String,String> safeImpactSummary(DemolitionRequest request) { return Map.of(); }
}
