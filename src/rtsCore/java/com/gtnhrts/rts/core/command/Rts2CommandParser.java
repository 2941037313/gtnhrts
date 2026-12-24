package com.gtnhrts.rts.core.command;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Pure parser for the arguments following {@code /rts2}. The first token is a lowercase
 * subcommand; the remaining tokens are bounded {@code key=value} options. Any malformed or empty
 * invocation returns {@link Optional#empty()} so the bridge shows usage without touching the bus.
 */
public final class Rts2CommandParser {

    public static final int MAX_OPTIONS = 16;
    public static final int MAX_KEY_LENGTH = 32;
    public static final int MAX_VALUE_LENGTH = 256;

    private static final Pattern SUBCOMMAND = Pattern.compile("[a-z][a-z0-9-]{0,31}");
    private static final Pattern KEY = Pattern.compile("[a-zA-Z0-9_.-]{1,32}");

    private Rts2CommandParser() {
    }

    public static Optional<Rts2Request> parse(String[] args) {
        if (args == null || args.length == 0 || args[0] == null) {
            return Optional.empty();
        }
        String subcommand = args[0];
        if (!SUBCOMMAND.matcher(subcommand).matches()) {
            return Optional.empty();
        }
        int optionCount = args.length - 1;
        if (optionCount > MAX_OPTIONS) {
            return Optional.empty();
        }
        LinkedHashMap<String, String> options = new LinkedHashMap<>();
        for (int i = 1; i < args.length; i++) {
            String token = args[i];
            if (token == null) {
                return Optional.empty();
            }
            int separator = token.indexOf('=');
            if (separator <= 0 || separator == token.length() - 1) {
                return Optional.empty();
            }
            String key = token.substring(0, separator);
            String value = token.substring(separator + 1);
            if (!KEY.matcher(key).matches() || value.length() > MAX_VALUE_LENGTH) {
                return Optional.empty();
            }
            if (containsControlCharacter(value) || options.containsKey(key)) {
                return Optional.empty();
            }
            options.put(key, value);
        }
        return Optional.of(new Rts2Request("rts2." + subcommand, options));
    }

    private static boolean containsControlCharacter(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                return true;
            }
        }
        return false;
    }
}
