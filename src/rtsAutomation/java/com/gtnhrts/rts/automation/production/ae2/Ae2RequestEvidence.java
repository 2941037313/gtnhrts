package com.gtnhrts.rts.automation.production.ae2;

import com.gtnhrts.rts.api.plan.Ae2RequestState;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Bounded stable evidence/receipt codec for AE2 requests. Fields are references only (grid,
 * terminal, receipt, reservation, tick, interrupts); there are no UI strings, stack/NBT payloads,
 * player/network addresses, exception texts or unbounded diagnostics.
 */
public final class Ae2RequestEvidence {
    private static final String VERSION = "1";
    private static final int MAX_TOKEN = 16384;
    private static final int MAX_VALUE = 768;

    public record Evidence(String code, String detail, String gridIdentity, String terminalRef,
            String receiptRef, String reservationId, int interruptions, long tick) {
        public Evidence {
            code = code == null ? "" : code;
            detail = detail == null ? "" : detail;
            gridIdentity = gridIdentity == null ? "" : gridIdentity;
            terminalRef = terminalRef == null ? "" : terminalRef;
            receiptRef = receiptRef == null ? "" : receiptRef;
            reservationId = reservationId == null ? "" : reservationId;
            if (!code.isEmpty() && !code.matches("RTS-[A-Z0-9]+-[0-9]{3}"))
                throw new IllegalArgumentException("evidence code must be a stable RTS-* code");
            if (!detail.isEmpty() && !detail.matches("[A-Za-z0-9_.:+-]{1,96}"))
                throw new IllegalArgumentException("detail must be a stable token");
            if (gridIdentity.length() > 256 || terminalRef.length() > 256 || receiptRef.length() > 160
                    || reservationId.length() > 160)
                throw new IllegalArgumentException("evidence reference too long");
            for (String value : new String[] {gridIdentity, terminalRef, receiptRef, reservationId}) {
                if (value.chars().anyMatch(c -> c < 0x20 || c == 0x7f))
                    throw new IllegalArgumentException("evidence reference contains control characters");
            }
            if (interruptions < 0 || tick < 0L) throw new IllegalArgumentException("interruptions/tick must be >= 0");
        }

        public String encode() {
            return "v=" + VERSION
                    + ";code=" + escape(code)
                    + ";detail=" + escape(detail)
                    + ";grid=" + escape(gridIdentity)
                    + ";terminal=" + escape(terminalRef)
                    + ";receipt=" + escape(receiptRef)
                    + ";reservation=" + escape(reservationId)
                    + ";interruptions=" + interruptions
                    + ";tick=" + tick;
        }
    }

    public record Receipt(String receiptId, String requestId, String action, Ae2RequestState state,
            int requested, int confirmed, int observed, long tick, String evidence) {
        public Receipt {
            requireToken(receiptId, "receiptId", 200);
            requireToken(requestId, "requestId", 128);
            Objects.requireNonNull(action, "action");
            if (!action.matches("[A-Z][A-Z0-9_]{1,31}"))
                throw new IllegalArgumentException("receipt action must be a stable upper-case token");
            Objects.requireNonNull(state, "state");
            if (requested < 0 || confirmed < 0 || confirmed > requested || observed < 0 || tick < 0L)
                throw new IllegalArgumentException("invalid receipt amounts/tick");
            Objects.requireNonNull(evidence, "evidence");
            if (evidence.length() > MAX_TOKEN) throw new IllegalArgumentException("receipt evidence too long");
        }
    }

    private Ae2RequestEvidence() { }

    public static String encode(String code, String detail, String gridIdentity, String terminalRef,
            String receiptRef, String reservationId, int interruptions, long tick) {
        return new Evidence(code, detail, gridIdentity, terminalRef, receiptRef, reservationId,
                interruptions, tick).encode();
    }

    public static Evidence decode(String token) {
        Objects.requireNonNull(token, "token");
        if (token.isEmpty() || token.length() > MAX_TOKEN) throw new IllegalArgumentException("invalid evidence token");
        String[] parts = token.split(";", -1);
        if (parts.length != 9) throw new IllegalArgumentException("evidence field count");
        String[] keys = {"v", "code", "detail", "grid", "terminal", "receipt", "reservation", "interruptions", "tick"};
        String[] values = new String[keys.length];
        for (int i = 0; i < keys.length; i++) {
            String part = parts[i];
            int eq = part.indexOf('=');
            if (eq <= 0 || !part.substring(0, eq).equals(keys[i]))
                throw new IllegalArgumentException("evidence field order");
            values[i] = unescape(part.substring(eq + 1));
        }
        if (!VERSION.equals(values[0])) throw new IllegalArgumentException("unsupported evidence version");
        try {
            return new Evidence(values[1], values[2], values[3], values[4], values[5], values[6],
                    Integer.parseInt(values[7]), Long.parseLong(values[8]));
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("invalid evidence number");
        }
    }

    private static void requireToken(String value, String name, int max) {
        Objects.requireNonNull(value, name);
        if (value.isBlank() || value.length() > max || value.chars().anyMatch(c -> c <= 0x20 || c >= 0x7f))
            throw new IllegalArgumentException(name + " must be a bounded visible token");
    }

    private static String escape(String value) {
        if (value.length() > MAX_VALUE) throw new IllegalArgumentException("evidence value too long");
        StringBuilder out = new StringBuilder(value.length());
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        for (byte raw : bytes) {
            int b = raw & 0xff;
            if ((b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z') || (b >= '0' && b <= '9')
                    || b == '_' || b == '.' || b == ':' || b == '-') {
                out.append((char) b);
            } else {
                out.append('%').append(String.format(java.util.Locale.ROOT, "%02X", b));
            }
        }
        return out.toString();
    }

    private static String unescape(String value) {
        if (value.length() > MAX_VALUE * 3) throw new IllegalArgumentException("evidence value too long");
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '%') {
                if (i + 2 >= value.length()) throw new IllegalArgumentException("truncated escape");
                int hi = Character.digit(value.charAt(i + 1), 16), lo = Character.digit(value.charAt(i + 2), 16);
                if (hi < 0 || lo < 0) throw new IllegalArgumentException("invalid escape");
                bytes.write((hi << 4) | lo);
                i += 2;
            } else {
                if (c >= 0x80 || c < 0x20 || c == 0x7f) throw new IllegalArgumentException("unescaped character");
                bytes.write((byte) c);
            }
        }
        return bytes.toString(StandardCharsets.UTF_8);
    }
}
