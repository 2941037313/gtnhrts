package com.gtnhrts.rts.addons.exploration.ui;

import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.exploration.ScanRequest;
import com.gtnhrts.rts.api.exploration.ScanScope;
import com.gtnhrts.rts.api.ui.UiCommand;
import com.gtnhrts.rts.api.ui.UiResult;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Command-only action wrapper. It constructs UiCommand values for a future P107/P114 transport;
 * it never scans, writes SurveyStore, or treats UiResult.ok as completion.
 */
public final class ExplorationActions {
    public static final String COMMAND_SCAN_REQUEST = "rts.exploration.scan.request";
    public static final String COMMAND_SCAN_CANCEL = "rts.exploration.scan.cancel";

    @FunctionalInterface
    public interface Transport {
        Optional<UiResult> submit(UiCommand command);
    }

    private final Transport transport;

    public ExplorationActions(Transport transport) {
        this.transport = Objects.requireNonNull(transport, "transport");
    }

    public Optional<UiResult> requestScan(String requestId, ScopeId scope, int dimension, ScanScope box,
            int maxBlocks) {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(box, "box");
        ScanRequest validated;
        try {
            validated = ScanRequest.of(scope, dimension, box, maxBlocks);
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("scope", ScopeKey.of(validated.scope()).value());
        args.put("dimension", validated.dimension());
        args.put("minX", box.minX());
        args.put("minY", box.minY());
        args.put("minZ", box.minZ());
        args.put("maxX", box.maxX());
        args.put("maxY", box.maxY());
        args.put("maxZ", box.maxZ());
        args.put("maxBlocks", validated.maxBlocks());
        args.put("includeLoadedOnly", validated.includeLoadedOnly());
        UiCommand command = new UiCommand(requestId, CommandOrigin.PLAYER_UI, COMMAND_SCAN_REQUEST, args, null, false);
        return transport.submit(command);
    }

    /** Only present when the read-only source explicitly supports cancellation; never faked. */
    public Optional<UiResult> cancelScan(String requestId, String scanRequestId) {
        if (transport == null || requestId == null || requestId.isBlank() || scanRequestId == null
                || scanRequestId.isBlank()) return Optional.empty();
        UiCommand command = new UiCommand(requestId, CommandOrigin.PLAYER_UI, COMMAND_SCAN_CANCEL,
                Map.of("scanRequestId", scanRequestId), null, false);
        return transport.submit(command);
    }
}
