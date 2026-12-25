package com.gtnhrts.rts.autocore.production.shared;

import com.gtnhrts.rts.api.plan.ClaimKind;
import com.gtnhrts.rts.api.plan.ClaimState;
import com.gtnhrts.rts.api.plan.PortClaim;
import com.gtnhrts.rts.api.plan.SharedGroup;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Single-process claim ledger. Claim ids are deterministic for a retried logical request;
 * state is RESERVED -> HELD -> RELEASING -> RELEASED only. RELEASING still owns its ports and
 * capacity until an explicit confirmed release. No wall-clock timeout or persistence here.
 */
public final class ClaimLedger {
    private final Map<String, PortClaim> claims = new TreeMap<>();

    public static String claimIdFor(String orderId, int stageIndex, String groupId, ClaimKind kind, Set<String> ports) {
        requireText(orderId, "orderId");
        if (stageIndex < 0) {
            throw new IllegalArgumentException("stageIndex must be >= 0");
        }
        requireText(groupId, "groupId");
        Objects.requireNonNull(kind, "kind");
        TreeSet<String> ordered = portSet(ports);
        StringBuilder text = new StringBuilder("rts-p068-claim-v1\n");
        field(text, "order", orderId);
        field(text, "stage", Integer.toString(stageIndex));
        field(text, "group", groupId);
        field(text, "kind", kind.name());
        for (String port : ordered) {
            field(text, "port", port);
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8));
            return "claim-" + HexFormat.of().formatHex(digest).substring(0, 24);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public synchronized PortClaim reserve(String orderId, int stageIndex, SharedGroup group, ClaimKind kind,
            Set<String> ports, long tick) {
        Objects.requireNonNull(group, "group");
        if (tick < 0) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
        TreeSet<String> ordered = portSet(ports);
        String claimId = claimIdFor(orderId, stageIndex, group.groupId(), kind, ordered);
        PortClaim existing = claims.get(claimId);
        if (existing != null) {
            if (existing.state() == ClaimState.RESERVED && existing.orderId().equals(orderId)
                    && existing.stageIndex() == stageIndex && existing.groupId().equals(group.groupId())
                    && existing.kind() == kind && existing.ports().equals(ordered)) {
                return existing;
            }
            throw new SharedGroupRegistry.Rejection("RTS-EXEC-030", "duplicate claim id");
        }
        PortClaim claim = new PortClaim(claimId, orderId, stageIndex, group.groupId(),
                Collections.unmodifiableSet(ordered), kind, ClaimState.RESERVED, tick);
        claims.put(claimId, claim);
        return claim;
    }

    public synchronized PortClaim hold(String claimId) {
        PortClaim claim = require(claimId);
        if (claim.state() != ClaimState.RESERVED) {
            throw illegal(claim, "hold only from RESERVED");
        }
        return replace(claim, ClaimState.HELD);
    }

    public synchronized PortClaim beginRelease(String claimId) {
        PortClaim claim = require(claimId);
        if (claim.state() != ClaimState.HELD && claim.state() != ClaimState.RESERVED) {
            throw illegal(claim, "release only from RESERVED/HELD");
        }
        return replace(claim, ClaimState.RELEASING);
    }

    public synchronized PortClaim confirmReleased(String claimId) {
        PortClaim claim = require(claimId);
        if (claim.state() != ClaimState.RELEASING) {
            throw illegal(claim, "confirm only from RELEASING");
        }
        return replace(claim, ClaimState.RELEASED);
    }

    public synchronized Optional<PortClaim> find(String claimId) {
        return Optional.ofNullable(claimId == null ? null : claims.get(claimId));
    }

    public synchronized List<PortClaim> all() {
        return List.copyOf(claims.values());
    }

    public synchronized List<PortClaim> active() {
        List<PortClaim> out = new ArrayList<>();
        for (PortClaim claim : claims.values()) {
            if (claim.state() != ClaimState.RELEASED) {
                out.add(claim);
            }
        }
        return List.copyOf(out);
    }

    public synchronized List<PortClaim> heldBy(String groupId) {
        List<PortClaim> out = new ArrayList<>();
        for (PortClaim claim : claims.values()) {
            if (groupId != null && groupId.equals(claim.groupId()) && claim.state() != ClaimState.RELEASED) {
                out.add(claim);
            }
        }
        return List.copyOf(out);
    }

    public synchronized Optional<PortClaim> findByLogicalKey(String orderId, int stageIndex, String groupId) {
        for (PortClaim claim : claims.values()) {
            if (claim.orderId().equals(orderId) && claim.stageIndex() == stageIndex
                    && claim.groupId().equals(groupId)) {
                return Optional.of(claim);
            }
        }
        return Optional.empty();
    }

    public synchronized Set<String> occupiedPorts() {
        TreeSet<String> ports = new TreeSet<>();
        for (PortClaim claim : claims.values()) {
            if (claim.state() != ClaimState.RELEASED) {
                ports.addAll(claim.ports());
            }
        }
        return Collections.unmodifiableSet(ports);
    }

    private PortClaim require(String claimId) {
        if (claimId == null || !claims.containsKey(claimId)) {
            throw new SharedGroupRegistry.Rejection("RTS-EXEC-030", "unknown claim");
        }
        return claims.get(claimId);
    }

    private PortClaim replace(PortClaim claim, ClaimState state) {
        PortClaim next = new PortClaim(claim.claimId(), claim.orderId(), claim.stageIndex(), claim.groupId(),
                claim.ports(), claim.kind(), state, claim.acquiredTick());
        claims.put(next.claimId(), next);
        return next;
    }

    private static SharedGroupRegistry.Rejection illegal(PortClaim claim, String message) {
        return new SharedGroupRegistry.Rejection("RTS-EXEC-030", message + " (state=" + claim.state() + ")");
    }

    private static TreeSet<String> portSet(Set<String> ports) {
        Objects.requireNonNull(ports, "ports");
        TreeSet<String> ordered = new TreeSet<>();
        for (String port : ports) {
            requireText(port, "port");
            ordered.add(port);
        }
        return ordered;
    }

    private static void field(StringBuilder data, String name, String value) {
        data.append(name).append('=').append(value.length()).append(':').append(value).append('\n');
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
