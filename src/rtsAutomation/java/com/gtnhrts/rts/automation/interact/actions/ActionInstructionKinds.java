package com.gtnhrts.rts.automation.interact.actions;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.interact.ClickKind;
import com.gtnhrts.rts.api.world.BlockFace;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Frozen instruction kind names, strict serializable argument grammar and message keys. */
public final class ActionInstructionKinds {
    public static final String USE = "automation.use";
    public static final String PLACE = "automation.place";
    public static final String BREAK = "automation.break";
    public static final String ATTACK = "automation.attack";
    public static final String CONFIGURE = "automation.configure";
    public static final String LANG_PREFIX = "rts.automation.interact.actions.";
    private static final Set<String> COMMON = Set.of("dim", "x", "y", "z", "face", "expectedBlockId",
            "expectedStateKey", "maxReachMm", "autoMove");
    private ActionInstructionKinds() { }

    public static final class InvalidArgs extends RuntimeException {
        public final String code;
        public InvalidArgs(String code) {
            super(code, null, false, false);
            this.code = code;
        }
    }

    public static ActionRequest parse(Instruction instruction) {
        if (instruction == null) throw new InvalidArgs(ActionCodes.INVALID_ARGS);
        ActionKind kind = ActionKind.fromInstructionKind(instruction.kind());
        if (kind == null) throw new InvalidArgs(ActionCodes.UNSUPPORTED);
        Map<String, String> in = instruction.args();
        try {
            Set<String> allowed = switch (kind) {
                case USE -> union(COMMON, "hand", "sneak");
                case PLACE -> union(COMMON, "itemToken", "sneak");
                case BREAK -> union(COMMON, "toolClass", "minHarvestLevel", "minDurability", "maxBreakTicks");
                case ATTACK -> union(COMMON, "entityId", "entityType", "maxSwings", "swingCooldownTicks");
                case CONFIGURE -> union(COMMON, "containerType", "slot", "expectedItemToken", "expectedCount",
                        "targetItemToken", "targetCount", "clickKind", "button");
            };
            for (String key : in.keySet()) if (!allowed.contains(key)) throw new InvalidArgs(ActionCodes.INVALID_ARGS);
            LinkedHashMap<String, String> out = new LinkedHashMap<>();
            int dim = integer(in, "dim", null, 0, Integer.MAX_VALUE);
            out.put("dim", Integer.toString(dim));
            out.put("x", Integer.toString(integer(in, "x", null, Integer.MIN_VALUE, Integer.MAX_VALUE)));
            out.put("y", Integer.toString(integer(in, "y", null, 0, 4095)));
            out.put("z", Integer.toString(integer(in, "z", null, Integer.MIN_VALUE, Integer.MAX_VALUE)));
            String face = in.get("face");
            out.put("face", BlockFace.valueOf(face == null ? "" : face).name());
            optionalToken(in, "expectedBlockId", out);
            optionalToken(in, "expectedStateKey", out);
            out.put("maxReachMm", Long.toString(integer64(in, "maxReachMm", 4500L, 1L, 1_000_000L)));
            out.put("autoMove", Boolean.toString(bool(in, "autoMove", true)));
            switch (kind) {
                case USE -> {
                    String hand = in.getOrDefault("hand", "MAIN");
                    if (!hand.equals("MAIN") && !hand.equals("OFF")) throw new IllegalArgumentException("hand");
                    out.put("hand", hand);
                    out.put("sneak", Boolean.toString(bool(in, "sneak", false)));
                }
                case PLACE -> {
                    optionalToken(in, "itemToken", out);
                    out.put("sneak", Boolean.toString(bool(in, "sneak", false)));
                }
                case BREAK -> {
                    String tool = requiredToken(in, "toolClass");
                    out.put("toolClass", tool);
                    out.put("minHarvestLevel", Integer.toString(integer(in, "minHarvestLevel", 0, 0, 1000)));
                    out.put("minDurability", Integer.toString(integer(in, "minDurability", 1, 0, Integer.MAX_VALUE)));
                    out.put("maxBreakTicks", Integer.toString(integer(in, "maxBreakTicks", 20, 1, 72000)));
                }
                case ATTACK -> {
                    String entityId = requiredToken(in, "entityId");
                    if (entityId.length() > 128) throw new IllegalArgumentException("entityId");
                    out.put("entityId", entityId);
                    String entityType = in.getOrDefault("entityType", "");
                    if (entityType.length() > 128) throw new IllegalArgumentException("entityType");
                    out.put("entityType", entityType);
                    out.put("maxSwings", Integer.toString(integer(in, "maxSwings", 4, 1, 64)));
                    out.put("swingCooldownTicks", Integer.toString(integer(in, "swingCooldownTicks", 10, 0, 72000)));
                }
                case CONFIGURE -> {
                    out.put("containerType", requiredToken(in, "containerType"));
                    out.put("slot", Integer.toString(integer(in, "slot", null, 0, 255)));
                    optionalToken(in, "expectedItemToken", out);
                    optionalToken(in, "targetItemToken", out);
                    int expectedCount = integer(in, "expectedCount", 0, 0, 64 * 1024);
                    int targetCount = integer(in, "targetCount", 0, 0, 64 * 1024);
                    if (expectedCount > 0 && !out.containsKey("expectedItemToken")
                            || targetCount > 0 && !out.containsKey("targetItemToken")) {
                        throw new IllegalArgumentException("count token");
                    }
                    out.put("expectedCount", Integer.toString(expectedCount));
                    out.put("targetCount", Integer.toString(targetCount));
                    ClickKind click = ClickKind.valueOf(in.getOrDefault("clickKind", ""));
                    if (click != ClickKind.PICKUP && click != ClickKind.PLACE
                            && click != ClickKind.QUICK_MOVE && click != ClickKind.SWAP_HOTBAR) {
                        throw new IllegalArgumentException("clickKind");
                    }
                    out.put("clickKind", click.name());
                    out.put("button", Integer.toString(integer(in, "button", 0, 0, 2)));
                }
                default -> throw new InvalidArgs(ActionCodes.UNSUPPORTED);
            }
            return new ActionRequest(kind, out);
        } catch (InvalidArgs invalid) {
            throw invalid;
        } catch (RuntimeException invalid) {
            throw new InvalidArgs(ActionCodes.INVALID_ARGS);
        }
    }

    private static Set<String> union(Set<String> base, String... extra) {
        java.util.LinkedHashSet<String> set = new java.util.LinkedHashSet<>(base);
        for (String value : extra) set.add(value);
        return java.util.Collections.unmodifiableSet(set);
    }

    private static int integer(Map<String, String> in, String key, Integer fallback, int min, int max) {
        String raw = in.get(key);
        if (raw == null) {
            if (fallback == null) throw new IllegalArgumentException(key);
            return fallback;
        }
        int v = Integer.parseInt(raw);
        if (v < min || v > max) throw new IllegalArgumentException(key);
        return v;
    }

    private static long integer64(Map<String, String> in, String key, long fallback, long min, long max) {
        String raw = in.get(key);
        long v = raw == null ? fallback : Long.parseLong(raw);
        if (v < min || v > max) throw new IllegalArgumentException(key);
        return v;
    }

    private static boolean bool(Map<String, String> in, String key, boolean fallback) {
        String raw = in.get(key);
        if (raw == null) return fallback;
        if (raw.equals("true")) return true;
        if (raw.equals("false")) return false;
        throw new IllegalArgumentException(key);
    }

    private static String requiredToken(Map<String, String> in, String key) {
        String value = in.get(key);
        if (value == null || value.isBlank() || value.length() > 128) throw new IllegalArgumentException(key);
        return value;
    }

    private static void optionalToken(Map<String, String> in, String key, Map<String, String> out) {
        if (!in.containsKey(key)) return;
        out.put(key, requiredToken(in, key));
    }

    /** Five fresh handler bindings; drivers are stateless and per-instruction state is in context. */
    public static List<com.gtnhrts.rts.api.core.InstructionHandler> handlers() {
        return List.of(new ActionInstructionHandler(ActionKind.USE, new UseBlockAction()),
                new ActionInstructionHandler(ActionKind.PLACE, new PlaceBlockAction()),
                new ActionInstructionHandler(ActionKind.BREAK, new BreakBlockAction()),
                new ActionInstructionHandler(ActionKind.ATTACK, new AttackAction()),
                new ActionInstructionHandler(ActionKind.CONFIGURE, new ConfigureMachineAction()));
    }

    public static Optional<com.gtnhrts.rts.api.core.InstructionHandler> handlerFor(String instructionKind) {
        for (com.gtnhrts.rts.api.core.InstructionHandler handler : handlers()) {
            if (handler.kind().equals(instructionKind)) return Optional.of(handler);
        }
        return Optional.empty();
    }

    /** Host startup seam: registers the five fresh bindings in the real core registry (duplicates rejected). */
    public static void registerAll(com.gtnhrts.rts.core.action.InstructionHandlerRegistry registry) {
        if (registry == null) throw new IllegalArgumentException("registry");
        for (com.gtnhrts.rts.api.core.InstructionHandler handler : handlers()) registry.register(handler);
    }

    public static String messageKey(String code) {
        return LANG_PREFIX + switch (code) {
            case ActionCodes.INVALID_ARGS -> "invalidArgs";
            case ActionCodes.UNSUPPORTED -> "unsupported";
            case ActionCodes.TARGET_CHANGED -> "targetChanged";
            case ActionCodes.TOOL_REQUIRED -> "toolRequired";
            case ActionCodes.TOOL_UNSAFE -> "toolUnsafe";
            case ActionCodes.REJECTED -> "rejected";
            case ActionCodes.UNCONFIRMED -> "unconfirmed";
            case ActionCodes.WINDOW_UNUSABLE, ActionCodes.INT_WINDOW, ActionCodes.INT_SLOT -> "windowUnusable";
            case ActionCodes.PROTECTION_DENIED -> "protectionDenied";
            case ActionCodes.TARGET_FORBIDDEN -> "targetForbidden";
            case ActionCodes.INT_YIELDED, ActionCodes.INT_OWNERSHIP, ActionCodes.INT_CANCELLED -> "yielded";
            default -> "rejected";
        };
    }
}
