package com.gtnhrts.rts.autocore.interact;

import com.gtnhrts.rts.api.nav.StandingSpot;
import com.gtnhrts.rts.api.world.BlockFace;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Complete deterministic verdict; empty code means success and selected is the best standing spot. */
public record ReachabilityVerdict(String code, Map<String, String> evidence, List<BlockFace> triedFaces,
        StandingSpot selected, List<StandingSpot> candidates) {
    public ReachabilityVerdict {
        if (code == null || evidence == null || triedFaces == null || candidates == null) {
            throw new IllegalArgumentException("verdict fields");
        }
        LinkedHashMap<String, String> map = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : evidence.entrySet()) {
            map.put(Objects.requireNonNull(entry.getKey(), "evidence key"),
                    Objects.requireNonNull(entry.getValue(), "evidence value"));
        }
        evidence = Collections.unmodifiableMap(map);
        List<BlockFace> faces = new ArrayList<>();
        for (BlockFace face : triedFaces) faces.add(Objects.requireNonNull(face, "face"));
        triedFaces = List.copyOf(faces);
        List<StandingSpot> spots = new ArrayList<>();
        for (StandingSpot spot : candidates) spots.add(Objects.requireNonNull(spot, "candidate"));
        candidates = List.copyOf(spots);
        if (code.isEmpty() && selected == null) throw new IllegalArgumentException("success needs selected");
        if (selected != null && !candidates.contains(selected)) {
            throw new IllegalArgumentException("selected must be one of candidates");
        }
    }

    public boolean success() {
        return code.isEmpty();
    }

    public static ReachabilityVerdict failure(String code, Map<String, String> evidence,
            List<BlockFace> triedFaces) {
        return new ReachabilityVerdict(code, evidence, triedFaces, null, List.of());
    }
}
