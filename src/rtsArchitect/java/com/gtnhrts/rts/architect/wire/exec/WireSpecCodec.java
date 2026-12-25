package com.gtnhrts.rts.architect.wire.exec;

import com.gtnhrts.rts.api.core.TaskSpec;
import com.gtnhrts.rts.api.wire.WireConstraints;
import com.gtnhrts.rts.api.wire.WireEndpoint;
import com.gtnhrts.rts.api.wire.WiringFamily;
import com.gtnhrts.rts.api.wire.WiringSpec;
import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Strict canonical parameter codec. Unknown/missing/duplicate/non-canonical values fail 024. */
public final class WireSpecCodec {
    private static final Set<String> KEYS = Set.of(WiringTaskKinds.WIRING_ID, WiringTaskKinds.DIMENSION,
            WiringTaskKinds.FAMILY, WiringTaskKinds.CABLE_ID, WiringTaskKinds.ENDPOINTS, WiringTaskKinds.CONSTRAINTS,
            WiringTaskKinds.JUNCTION_ALLOWED, WiringTaskKinds.REUSE_EXISTING, WiringTaskKinds.VIA,
            WiringTaskKinds.SOURCE_STORAGE);
    public static final class Invalid extends IllegalArgumentException {
        public final String code;
        public Invalid(String code) { super(code); this.code = code; }
    }
    private WireSpecCodec() { }

    public static Map<String, String> encode(WiringSpec spec, List<GridPos> via, String materialSource) {
        if (spec == null || via == null || spec.endpoints().size() < 2 || spec.endpoints().size() > 16) {
            throw new Invalid(WireExecCodes.INVALID);
        }
        validateToken(spec.wiringId(), true, 128);
        validateToken(spec.cableId(), true, 128);
        if (spec.dimension() < 0 || spec.dimension() > 1_000_000 || via.size() > 64) {
            throw new Invalid(WireExecCodes.INVALID);
        }
        StringBuilder endpoints = new StringBuilder();
        Set<String> endpointKeys = new LinkedHashSet<>();
        for (WireEndpoint endpoint : spec.endpoints()) {
            if (endpoint == null || endpoint.family() != spec.family()) throw new Invalid(WireExecCodes.INVALID);
            validateToken(endpoint.cableId(), true, 128);
            String encoded = point(endpoint.pos()) + "," + endpoint.side().name() + "," + endpoint.cableId();
            if (!endpointKeys.add(encoded)) throw new Invalid(WireExecCodes.INVALID);
            if (endpoints.length() > 0) endpoints.append(';');
            endpoints.append(encoded);
        }
        WireConstraints c = spec.constraints();
        if (c.maxLength() < 1 || c.maxLength() > WireConstraints.WIRE_MAX_LENGTH
                || c.maxBends() < 0 || c.maxBends() > WireConstraints.WIRE_MAX_BENDS
                || c.minSeparation() < 0 || c.minSeparation() > WireConstraints.WIRE_MAX_LENGTH
                || c.avoid().size() > WireConstraints.WIRE_MAX_NODES) throw new Invalid(WireExecCodes.INVALID);
        StringBuilder avoid = new StringBuilder();
        for (GridPos p : c.avoid()) {
            if (p == null) throw new Invalid(WireExecCodes.INVALID);
            if (avoid.length() > 0) avoid.append(';');
            avoid.append(point(p));
        }
        if (avoid.length() == 0) avoid.append('=');
        String constraints = c.maxLength() + "," + c.maxBends() + "," + (c.canPassThroughMachines() ? "1" : "0")
                + "," + c.minSeparation() + "," + avoid;
        StringBuilder viaText = new StringBuilder();
        for (GridPos p : via) {
            if (p == null) throw new Invalid(WireExecCodes.INVALID);
            if (viaText.length() > 0) viaText.append(';');
            viaText.append(point(p));
        }
        if (viaText.length() == 0) viaText.append('-');
        String source = materialSource == null || materialSource.isEmpty() ? "-" : materialSource;
        validateToken(source, false, 128);
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        out.put(WiringTaskKinds.WIRING_ID, spec.wiringId());
        out.put(WiringTaskKinds.DIMENSION, Integer.toString(spec.dimension()));
        out.put(WiringTaskKinds.FAMILY, spec.family().name());
        out.put(WiringTaskKinds.CABLE_ID, spec.cableId());
        out.put(WiringTaskKinds.ENDPOINTS, endpoints.toString());
        out.put(WiringTaskKinds.CONSTRAINTS, constraints);
        out.put(WiringTaskKinds.JUNCTION_ALLOWED, Boolean.toString(spec.junctionAllowed()));
        out.put(WiringTaskKinds.REUSE_EXISTING, Boolean.toString(spec.reuseExisting()));
        out.put(WiringTaskKinds.VIA, viaText.toString());
        out.put(WiringTaskKinds.SOURCE_STORAGE, source);
        return out;
    }

    public static WireExecRequest decode(Map<String, String> params, long expectedRevision) {
        try {
            if (params == null || !params.keySet().equals(KEYS) || params.containsValue(null)) {
                throw new Invalid(WireExecCodes.INVALID);
            }
            for (String required : List.of(WiringTaskKinds.WIRING_ID, WiringTaskKinds.DIMENSION,
                    WiringTaskKinds.FAMILY, WiringTaskKinds.CABLE_ID, WiringTaskKinds.ENDPOINTS,
                    WiringTaskKinds.CONSTRAINTS, WiringTaskKinds.JUNCTION_ALLOWED, WiringTaskKinds.REUSE_EXISTING)) {
                if (!params.containsKey(required)) throw new Invalid(WireExecCodes.INVALID);
            }
            String wiringId = token(params.get(WiringTaskKinds.WIRING_ID), 128);
            int dim = integer(params.get(WiringTaskKinds.DIMENSION), 0, 1_000_000);
            WiringFamily family = WiringFamily.valueOf(params.get(WiringTaskKinds.FAMILY));
            String cableId = token(params.get(WiringTaskKinds.CABLE_ID), 128);
            List<WireEndpoint> endpoints = new ArrayList<>();
            for (String part : params.get(WiringTaskKinds.ENDPOINTS).split(";", -1)) {
                String[] fields = part.split(",", -1);
                if (fields.length != 5) throw new Invalid(WireExecCodes.INVALID);
                endpoints.add(new WireEndpoint(point(fields[0], fields[1], fields[2]), Face.valueOf(fields[3]),
                        family, token(fields[4], 128)));
            }
            if (endpoints.size() < 2 || endpoints.size() > 16) throw new Invalid(WireExecCodes.INVALID);
            String[] parts = params.get(WiringTaskKinds.CONSTRAINTS).split(",", -1);
            if (parts.length != 5) throw new Invalid(WireExecCodes.INVALID);
            int maxLength = integer(parts[0], 1, WireConstraints.WIRE_MAX_LENGTH);
            int maxBends = integer(parts[1], 0, WireConstraints.WIRE_MAX_BENDS);
            boolean pass = strictBoolFlag(parts[2]);
            int minSep = integer(parts[3], 0, WireConstraints.WIRE_MAX_LENGTH);
            LinkedHashSet<GridPos> avoid = new LinkedHashSet<>();
            if (!parts[4].equals("=")) {
                for (String p : parts[4].split(";", -1)) {
                    String[] xyz = p.split(",", -1);
                    if (xyz.length != 3) throw new Invalid(WireExecCodes.INVALID);
                    avoid.add(point(xyz[0], xyz[1], xyz[2]));
                }
            }
            WireConstraints constraints = new WireConstraints(maxLength, maxBends, avoid, pass, minSep);
            boolean junction = strictBool(params.get(WiringTaskKinds.JUNCTION_ALLOWED));
            boolean reuse = strictBool(params.get(WiringTaskKinds.REUSE_EXISTING));
            List<GridPos> via = new ArrayList<>();
            if (params.containsKey(WiringTaskKinds.VIA) && !params.get(WiringTaskKinds.VIA).equals("-")) {
                for (String p : params.get(WiringTaskKinds.VIA).split(";", -1)) {
                    String[] xyz = p.split(",", -1);
                    if (xyz.length != 3) throw new Invalid(WireExecCodes.INVALID);
                    via.add(point(xyz[0], xyz[1], xyz[2]));
                }
            }
            String source = params.getOrDefault(WiringTaskKinds.SOURCE_STORAGE, "-");
            if (source.equals("-")) source = "";
            else validateToken(source, false, 128);
            WiringSpec spec = new WiringSpec(wiringId, dim, family, cableId, endpoints, constraints,
                    junction, reuse);
            return new WireExecRequest(spec, via, source, expectedRevision);
        } catch (Invalid invalid) {
            throw invalid;
        } catch (RuntimeException malformed) {
            throw new Invalid(WireExecCodes.INVALID);
        }
    }

    public static WireExecRequest decode(TaskSpec task, long expectedRevision) {
        if (task == null || !WiringTaskKinds.TASK_KIND.equals(task.kind())) throw new Invalid(WireExecCodes.INVALID);
        return decode(task.params(), expectedRevision);
    }

    private static String token(String value, int max) {
        if (value == null || value.isEmpty() || value.length() > max
                || !value.matches("[A-Za-z0-9_.:/-]+")) throw new Invalid(WireExecCodes.INVALID);
        return value;
    }
    private static void validateToken(String value, boolean nonempty, int max) { token(value, max); }
    private static String point(GridPos p) {
        if (p == null) throw new Invalid(WireExecCodes.INVALID);
        return p.x() + "," + p.y() + "," + p.z();
    }
    private static GridPos point(String xs, String ys, String zs) {
        int x = Integer.parseInt(xs), y = Integer.parseInt(ys), z = Integer.parseInt(zs);
        if (x < -30_000_000 || x > 30_000_000 || y < -4096 || y > 4096
                || z < -30_000_000 || z > 30_000_000) throw new Invalid(WireExecCodes.INVALID);
        return new GridPos(x, y, z);
    }
    private static int integer(String raw, int min, int max) {
        if (raw == null || !raw.matches("-?[0-9]{1,9}")) throw new Invalid(WireExecCodes.INVALID);
        int value = Integer.parseInt(raw);
        if (value < min || value > max) throw new Invalid(WireExecCodes.INVALID);
        return value;
    }
    private static boolean strictBool(String raw) {
        if ("true".equals(raw)) return true;
        if ("false".equals(raw)) return false;
        throw new Invalid(WireExecCodes.INVALID);
    }
    private static boolean strictBoolFlag(String raw) {
        if ("1".equals(raw)) return true;
        if ("0".equals(raw)) return false;
        throw new Invalid(WireExecCodes.INVALID);
    }
}
