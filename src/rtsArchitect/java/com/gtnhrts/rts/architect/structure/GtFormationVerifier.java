package com.gtnhrts.rts.architect.structure;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.world.*;
import com.gtnhrts.rts.archcore.structure.*;
import java.util.*;

/**
 * Read-only GT formation verifier. It consumes WorldQuery snapshots and injected read-only controller/
 * StructureLib ports; it never writes NBT/world and never invokes GT construct/checkStructure.
 */
public final class GtFormationVerifier implements FormationVerifier {
    private final WorldQuery query;
    private final GtControllerReader controllerReader;
    private final StructureLibReader structureLibReader;
    private final GtCompatProbe compatProbe;
    private final MachineTemplateResolver resolver;
    private final FormationCache cache;
    public GtFormationVerifier(WorldQuery query, GtControllerReader controllerReader, StructureLibReader structureLibReader,
            GtCompatProbe compatProbe, MachineTemplateResolver resolver, FormationCache cache) {
        this.query = Objects.requireNonNull(query, "query");
        this.controllerReader = Objects.requireNonNull(controllerReader, "controllerReader");
        this.structureLibReader = structureLibReader;
        this.compatProbe = compatProbe == null ? () -> GtCompatProbe.VersionProbe.unavailable() : compatProbe;
        this.resolver = Objects.requireNonNull(resolver, "resolver");
        this.cache = cache;
    }
    public Optional<FormationCache> cache() { return Optional.ofNullable(cache); }

    @Override
    public FormationResult verify(StructureSpec spec, BuildSite site, int copyIndex, BuildWorldView view) {
        if (spec == null || site == null || view == null || copyIndex < 0)
            return failure(site == null ? new GridPos(0, 0, 0) : site.anchorCell(), StructureCodes.UNREADABLE, "invalid_verify_input");
        GridPos controllerWorldPos = site.anchorCell();
        GtCompatProbe.VersionProbe probe;
        try { probe = safeProbe(compatProbe); }
        catch (RuntimeException | LinkageError | AssertionError failure) { probe = GtCompatProbe.VersionProbe.unavailable(); }
        if (!probe.gtAvailable() || !ControllerErrorMapper.SUPPORTED_GT_VERSIONS.contains(probe.gtVersion()))
            return failure(controllerWorldPos, StructureCodes.UNREADABLE, "controller_version_unsupported:RTS-STR-012");
        WorldSnapshot snapshot;
        try {
            snapshot = query.snapshot(new ViewScope(site.dimension(), new WorldPos(site.dimension(),
                    new BlockPos(controllerWorldPos.x(), controllerWorldPos.y(), controllerWorldPos.z())), scopeRadius(site)));
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            return failure(controllerWorldPos, StructureCodes.UNREADABLE, "snapshot_unavailable");
        }
        if (snapshot == null) return failure(controllerWorldPos, StructureCodes.UNREADABLE, "snapshot_null");
        if (snapshot.dimension() != site.dimension())
            return failure(controllerWorldPos, StructureCodes.CROSS_DIMENSION, "snapshot_dimension_mismatch");
        if (snapshot.revision() != site.worldRevision() || view.revision() != site.worldRevision())
            return failure(controllerWorldPos, StructureCodes.STALE, "revision_mismatch");
        GtControllerState state;
        try {
            state = controllerReader.read(snapshot, new WorldPos(site.dimension(), new BlockPos(controllerWorldPos.x(), controllerWorldPos.y(), controllerWorldPos.z())), probe);
        } catch (RuntimeException | LinkageError | AssertionError failure) { state = GtControllerState.unavailable("", probe.gtVersion()); }
        if (state == null) state = GtControllerState.unavailable("", probe.gtVersion());
        if (!state.readable() || !state.supported())
            return failure(controllerWorldPos, StructureCodes.UNREADABLE, "controller_unreadable_or_unsupported");
        String effectiveGtVersion = state.gtVersion().isEmpty() ? probe.gtVersion() : state.gtVersion();
        if (!ControllerErrorMapper.SUPPORTED_GT_VERSIONS.contains(effectiveGtVersion))
            return failure(controllerWorldPos, StructureCodes.UNREADABLE, "controller_version_unsupported:RTS-STR-012");
        ControllerErrorKind errorKind = ControllerErrorMapper.map(state.rawErrorCode(), effectiveGtVersion);
        if (errorKind == ControllerErrorKind.UNKNOWN)
            return failure(controllerWorldPos, StructureCodes.UNREADABLE, "unknown_controller_error:" + state.rawErrorCode());
        Optional<MachineTemplateResolver.Binding> resolved = resolver.resolve(state.machineId());
        if (resolved.isEmpty())
            return failure(controllerWorldPos, StructureCodes.UNREADABLE, "template_binding_missing:RTS-STR-013");
        StructureTemplate template = resolved.get().template();
        if (template.variable())
            return failure(controllerWorldPos, StructureCodes.UNREADABLE, "variable_template_not_fixed");
        StructureSpec zero = template.toSpec();
        if (!zero.equals(spec))
            return failure(controllerWorldPos, StructureCodes.UNREADABLE, "template_spec_mismatch");
        if (site.targetMax().x() - site.targetMin().x() + 1 != zero.size().x()
                || site.targetMax().y() - site.targetMin().y() + 1 != zero.size().y()
                || site.targetMax().z() - site.targetMin().z() + 1 != zero.size().z())
            return failure(controllerWorldPos, StructureCodes.BOUNDS_INVALID, "site_bounds_do_not_match_template");
        String slVersion = probe.structureLibAvailable() ? probe.structureLibVersion() : "";
        FormationCacheKey key = new FormationCacheKey(template.templateId(), site.dimension(), controllerWorldPos,
                site.worldRevision(), effectiveGtVersion, slVersion, state.machineId());
        if (cache != null) {
            Optional<FormationResult> hit = cache.get(key);
            if (hit.isPresent()) return hit.get();
        }
        ControllerFacts facts = new ControllerFacts(state.machineId(), true, true, state.formedFlag(), errorKind,
                Integer.toString(state.rawErrorCode()), state.maintenanceDue(), snapshot.tick(), snapshot.revision());
        StructureWorldAdapter.Adaptation adapted = StructureWorldAdapter.adapt(zero, site, snapshot, facts, true, List.of());
        if (adapted.dimensionMismatch()) return failure(controllerWorldPos, StructureCodes.CROSS_DIMENSION, "snapshot_dimension_mismatch");
        if (adapted.revisionMismatch()) return failure(controllerWorldPos, StructureCodes.STALE, "revision_mismatch");
        FormationResult result = FormationRules.evaluate(template, adapted.evidence());
        if (structureLibReader != null) {
            Optional<FormationState> sl;
            try { sl = structureLibReader.read(snapshot, site, zero, probe); }
            catch (RuntimeException | LinkageError | AssertionError failure) { sl = Optional.empty(); }
            if (sl == null) sl = Optional.empty();
            if (sl.isPresent() && sl.get() != result.state())
                result = failure(controllerWorldPos, StructureCodes.UNREADABLE, "structurelib_conflict:" + sl.get());
        }
        if (cache != null) cache.put(key, result);
        return result;
    }
    private static GtCompatProbe.VersionProbe safeProbe(GtCompatProbe probe) {
        if (probe == null) return GtCompatProbe.VersionProbe.unavailable();
        GtCompatProbe.VersionProbe result = probe.probe();
        return result == null ? GtCompatProbe.VersionProbe.unavailable() : result;
    }
    private static int scopeRadius(BuildSite site) {
        Collection<GridPos> corners = List.of(site.targetMin(), site.targetMax(), site.anchorCell());
        int radius = 0;
        for (GridPos c : corners) {
            radius = Math.max(radius, Math.abs(c.x() - site.anchorCell().x()));
            radius = Math.max(radius, Math.abs(c.y() - site.anchorCell().y()));
            radius = Math.max(radius, Math.abs(c.z() - site.anchorCell().z()));
        }
        return radius;
    }
    private static FormationResult failure(GridPos controllerWorld, String code, String detail) {
        return new FormationResult(FormationState.UNKNOWN, controllerWorld,
                List.of(new FormationIssue(code, controllerWorld, detail)), "result=UNKNOWN:" + code + " detail=" + detail);
    }
}
