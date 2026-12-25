package com.gtnhrts.rts.architect.blueprint.capture;

import com.gtnhrts.rts.archcore.blueprint.model.BlueprintCaptureSpec;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintKeys;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintPrivacy;
import com.gtnhrts.rts.archcore.blueprint.model.PrivacyResult;
import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * P093 privacy/allow-list boundary over P079's frozen rules. Forbidden roots (inventory, fluid,
 * energy, network/AE, player/chat/coordinates, etc.) are dropped before sanitizing and are only
 * counted, never named or valued in issues/evidence. Unknown/unsupported fields are dropped with
 * RTS-BLD-014 and only their field name. Only P079-whitelisted geometry/config/BE fields survive.
 */
public final class CapturePrivacyFilter {

    public static final String CODE_UNREADABLE = CaptureIssueCollector.CODE_UNREADABLE;

    public record FilterResult(Map<String, String> props, Map<String, String> config,
            Map<String, String> beFields, int privacyFieldsDropped) {

        public FilterResult {
            props = sorted(props);
            config = sorted(config);
            beFields = sorted(beFields);
            if (privacyFieldsDropped < 0) {
                throw new IllegalArgumentException("privacyFieldsDropped must be >= 0");
            }
        }

        public int knownFieldCount() {
            return props.size() + config.size() + beFields.size();
        }
    }

    private CapturePrivacyFilter() {
    }

    public static FilterResult filter(String blockId, Map<String, String> rawFields, BlueprintCaptureSpec spec,
            GridPos local, CaptureIssueCollector collector) {
        Objects.requireNonNull(blockId, "blockId");
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(collector, "collector");
        if (rawFields == null || rawFields.isEmpty()) {
            return new FilterResult(Map.of(), Map.of(), Map.of(), 0);
        }
        int privacyDropped = 0;
        Map<String, String> allowedRaw = new TreeMap<>();
        List<String> unknownFields = new ArrayList<>();
        for (Map.Entry<String, String> entry : new TreeMap<>(rawFields).entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (key == null || key.isEmpty() || value == null) {
                unknownFields.add(key == null || key.isEmpty() ? "<empty>" : safeFieldName(key));
                continue;
            }
            // Forbidden privacy roots always win, even over a directly constructed permissive spec.
            if (forbidden(spec, key)) {
                privacyDropped++;
                continue;
            }
            boolean whitelisted = BlueprintKeys.isGeometric(key) || BlueprintKeys.isConfig(key)
                    || spec.isAllowedField(key) || BlueprintKeys.isAllowedBeField(key);
            if (!whitelisted) {
                unknownFields.add(key);
                continue;
            }
            allowedRaw.put(key, value);
        }
        for (String field : unknownFields) {
            collector.warning(CODE_UNREADABLE, local, "field " + safeFieldName(field));
        }
        // Delegate value normalization and geometry/config/BE split to P079's frozen sanitizer.
        PrivacyResult sanitized = BlueprintPrivacy.sanitize(blockId, allowedRaw, spec);
        int before = sanitized.geometry().size() + sanitized.config().size() + sanitized.beFields().size();
        int expected = allowedRaw.size();
        if (before < expected) {
            int dropped = expected - before;
            List<String> names = new ArrayList<>(allowedRaw.keySet());
            for (String name : names) {
                boolean kept = sanitized.geometry().containsKey(name) || sanitized.config().containsKey(name)
                        || sanitized.beFields().containsKey(name);
                if (!kept && !unknownFields.contains(name)) {
                    collector.warning(CODE_UNREADABLE, local, "field " + safeFieldName(name));
                }
            }
        }
        // sanitized.issues() only ever names fields (never values); remap them to frozen 014.
        for (BlueprintIssue issue : sanitized.issues()) {
            String detail = issue.detail() == null || issue.detail().isBlank() ? "field" : issue.detail();
            collector.warning(CODE_UNREADABLE, local, "field " + safeFieldName(detail));
        }
        return new FilterResult(sanitized.geometry(), sanitized.config(), sanitized.beFields(), privacyDropped);
    }

    /**
     * Cleans a source name to a neutral file/region name: takes only the final path segment and
     * keeps letters/digits/underscore/hyphen (max 64 chars), falling back to {@code capture}.
     */
    public static String sanitizeSourceName(String raw) {
        if (raw == null) {
            return "capture";
        }
        String value = raw.trim();
        int slash = Math.max(value.lastIndexOf('/'), value.lastIndexOf('\\'));
        if (slash >= 0) {
            value = value.substring(slash + 1);
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_' || c == '-') {
                out.append(c);
            } else if (out.length() > 0 && out.charAt(out.length() - 1) != '_') {
                out.append('_');
            }
        }
        while (out.length() > 0 && (out.charAt(out.length() - 1) == '_' || out.charAt(out.length() - 1) == '-')) {
            out.setLength(out.length() - 1);
        }
        String cleaned = out.length() > 64 ? out.substring(0, 64) : out.toString();
        return cleaned.isEmpty() ? "capture" : cleaned;
    }

    private static String safeFieldName(String field) {
        String value = field == null ? "" : field;
        StringBuilder out = new StringBuilder();
        int limit = Math.min(value.length(), 64);
        for (int i = 0; i < limit; i++) {
            char c = value.charAt(i);
            out.append(c < 0x20 || c == 0x7f || c == ' ' ? '_' : c);
        }
        return out.length() == 0 ? "<empty>" : out.toString();
    }

    private static boolean forbidden(BlueprintCaptureSpec spec, String key) {
        if (spec.isForbidden(key) || BlueprintKeys.isForbidden(key)) {
            return true;
        }
        String root = BlueprintKeys.root(key).toLowerCase(java.util.Locale.ROOT);
        for (String value : BlueprintKeys.FORBIDDEN_ROOTS) {
            if (value.toLowerCase(java.util.Locale.ROOT).equals(root)) {
                return true;
            }
        }
        for (String value : spec.forbiddenRoots()) {
            if (value != null && value.toLowerCase(java.util.Locale.ROOT).equals(root)) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, String> sorted(Map<String, String> input) {
        Objects.requireNonNull(input, "input");
        TreeMap<String, String> tree = new TreeMap<>();
        for (Map.Entry<String, String> entry : input.entrySet()) {
            tree.put(Objects.requireNonNull(entry.getKey(), "key"), Objects.requireNonNull(entry.getValue(), "value"));
        }
        return Collections.unmodifiableMap(tree);
    }
}
