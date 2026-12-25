package com.gtnhrts.rts.architect.mm.state;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads permission markers only from the observed read-only tooltip and chat text. Marker grammar
 * is stable and case-insensitive: {@code owner=ALLOW|DENY|UNKNOWN}, same for
 * {@code security, claim, ae, uplink} (ALLOWED/DENIED accepted as synonyms). A missing, conflicting
 * or unknown marker is UNKNOWN and therefore denied by the capability evaluator. It never changes
 * or bypasses permissions. This normalized marker contract is not a claim about real MM
 * localization text; the P147 probe adapter must map genuine messages or leave them UNKNOWN.
 */
public final class MmPermissionReader {

    private static final Pattern MARKER = Pattern.compile(
            "(?i)(?<![A-Za-z0-9_])(owner|security|claim|ae|uplink)\\s*=\\s*(ALLOW|ALLOWED|DENY|DENIED|UNKNOWN)(?![A-Za-z0-9_])");
    private static final String[] KEYS = {"owner", "security", "claim", "ae", "uplink"};

    private MmPermissionReader() {
    }

    public static MmPermission read(MmHeldItemProbe.Facts facts) {
        Objects.requireNonNull(facts, "facts");
        return parse(facts.tooltip(), facts.chat(), facts.source());
    }

    public static MmPermission parse(String tooltip, String chat, String source) {
        Objects.requireNonNull(tooltip, "tooltip");
        Objects.requireNonNull(chat, "chat");
        Objects.requireNonNull(source, "source");
        Map<String, Set<MmPermission.Access>> observed = new HashMap<>();
        scan(tooltip, observed);
        scan(chat, observed);
        MmPermission.Access owner = value(observed.get("owner"));
        MmPermission.Access security = value(observed.get("security"));
        MmPermission.Access claim = value(observed.get("claim"));
        MmPermission.Access ae = value(observed.get("ae"));
        MmPermission.Access uplink = value(observed.get("uplink"));
        return new MmPermission(owner, security, claim, ae, uplink, source);
    }

    private static void scan(String text, Map<String, Set<MmPermission.Access>> observed) {
        Matcher matcher = MARKER.matcher(text);
        while (matcher.find()) {
            String key = matcher.group(1).toLowerCase(java.util.Locale.ROOT);
            observed.computeIfAbsent(key, ignored -> new HashSet<>()).add(parseValue(matcher.group(2)));
        }
    }

    private static MmPermission.Access parseValue(String token) {
        String upper = token.toUpperCase(java.util.Locale.ROOT);
        return switch (upper) {
            case "ALLOW", "ALLOWED" -> MmPermission.Access.ALLOWED;
            case "DENY", "DENIED" -> MmPermission.Access.DENIED;
            default -> MmPermission.Access.UNKNOWN;
        };
    }

    private static MmPermission.Access value(Set<MmPermission.Access> seen) {
        if (seen == null || seen.size() != 1) {
            return MmPermission.Access.UNKNOWN;
        }
        return seen.iterator().next();
    }

    /** Stable list of keys read by this parser, for tests/documentation. */
    public static java.util.List<String> keys() {
        return java.util.List.of(KEYS);
    }
}
