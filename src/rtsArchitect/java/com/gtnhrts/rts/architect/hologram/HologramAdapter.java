package com.gtnhrts.rts.architect.hologram;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import java.util.*;

/**
 * Pure read-only hologram/StructureLib adapter. It never writes NBT/world, calls internal provider
 * classes, injects input or treats projection/self-report as completion. All I/O is through caller
 * supplied read-only probes, snapshots and policies.
 */
public final class HologramAdapter {
    public static final String PROVIDER_HOLOGRAM = "rts-hologram";
    public static final String PROVIDER_STRUCTURELIB = "structurelib";
    public static final Set<String> HOLOGRAM_VERSIONS = Set.of("1.0.0", "1.1.0", "1.2.0");
    public static final Set<String> STRUCTURELIB_VERSIONS = Set.of("1.0.0", "1.1.0", "1.2.0");
    private static final String CROSS_DIMENSION = "RTS-BLD-015";
    private static final String CHUNK_UNLOADED = "RTS-BLD-016";
    private static final String PROTECTION_DENIED = "RTS-BLD-017";
    private static final String PROTECTION_UNKNOWN = "RTS-BLD-018";
    private static final String TOOL_CAPABILITY = "RTS-BLD-021";
    private static final String STALE_PLAN = "RTS-BLD-035";
    private static final String MISSING = "RTS-BLD-012";
    private static final String MISMATCH = "RTS-BLD-013";
    private static final String UNREADABLE = "RTS-BLD-014";
    public HologramAdapter() { }

    public HologramResult prepare(BuildPlan plan, BuildSite site, BuildWorldView world, ProtectionPolicy protection,
            HologramProbe probe, StructureLibProbe structureLib, HologramMode mode) {
        return prepare(plan, site, world, protection, probe, structureLib, mode, HologramDegradePolicy.standard());
    }
    public HologramResult prepare(BuildPlan plan, BuildSite site, BuildWorldView world, ProtectionPolicy protection,
            HologramProbe probe, StructureLibProbe structureLib, HologramMode mode, HologramDegradePolicy policy) {
        HologramDegradePolicy effectivePolicy = policy == null ? HologramDegradePolicy.standard() : policy;
        HologramPlanMapping mapping;
        try { mapping = HologramPlanMapping.from(plan); }
        catch (RuntimeException invalid) { return invalidPlan(site, world, effectivePolicy, "plan_invalid"); }
        Evaluation ev = evaluate(mapping, site, world, protection, probe, structureLib, mode);
        Optional<HologramGuide> guide = Optional.empty();
        HologramOutcome outcome;
        String primary;
        if (ev.reasons().isEmpty()) {
            primary = "";
            if (mode == HologramMode.VERIFY || mapping.projection().empty()) outcome = HologramOutcome.READY;
            else {
                guide = Optional.of(HologramGuide.of(mode, mapping, ev.observedAtTick()));
                outcome = HologramOutcome.GUIDED;
            }
        } else {
            outcome = effectivePolicy.chooseFallback();
            primary = firstCode(ev.diagnostics());
        }
        return new HologramResult(outcome, primary, ev.diagnostics(), ev.descriptor(), ev.capability(),
                ev.worldRevision(), ev.observedAtTick(), Optional.of(ev.scope()), Optional.of(mapping), guide,
                Optional.empty(), ev.lib());
    }

    public HologramResult readback(BuildPlan plan, BuildSite site, BuildWorldView world, ProtectionPolicy protection,
            HologramProbe probe, StructureLibProbe structureLib, FormationVerifier verifier, StructureSpec structure,
            int copyIndex, HologramMode mode) {
        return readback(plan, site, world, protection, probe, structureLib, verifier, structure, copyIndex, mode,
                HologramDegradePolicy.standard());
    }
    public HologramResult readback(BuildPlan plan, BuildSite site, BuildWorldView world, ProtectionPolicy protection,
            HologramProbe probe, StructureLibProbe structureLib, FormationVerifier verifier, StructureSpec structure,
            int copyIndex, HologramMode mode, HologramDegradePolicy policy) {
        HologramDegradePolicy effectivePolicy = policy == null ? HologramDegradePolicy.standard() : policy;
        HologramPlanMapping mapping;
        try { mapping = HologramPlanMapping.from(plan); }
        catch (RuntimeException invalid) { return invalidPlan(site, world, effectivePolicy, "plan_invalid"); }
        if (copyIndex < 0) return invalidPlan(site, world, effectivePolicy, "copy_index_invalid");
        Evaluation ev = evaluate(mapping, site, world, protection, probe, structureLib, mode);
        HologramReadback rb = buildReadback(mapping, site, world, ev, verifier, structure, copyIndex);
        LinkedHashSet<String> diagnostics = new LinkedHashSet<>(ev.diagnostics());
        diagnostics.addAll(rb.codes());
        HologramOutcome outcome;
        String primary;
        if (!ev.reasons().isEmpty()) {
            outcome = effectivePolicy.chooseFallback();
            primary = firstCode(new ArrayList<>(diagnostics));
        } else if (mapping.projection().empty()) {
            outcome = HologramOutcome.READY;
            primary = "";
        } else if (rb.stale()) {
            outcome = effectivePolicy.chooseFallback();
            primary = STALE_PLAN;
        } else if (rb.allMatched() && rb.formationConfirmed()) {
            outcome = HologramOutcome.READBACK_CONFIRMED;
            primary = "";
        } else {
            outcome = HologramOutcome.GUIDED;
            primary = rb.codes().isEmpty() ? UNREADABLE : rb.codes().get(0).split(":", 2)[0];
        }
        return new HologramResult(outcome, primary, List.copyOf(diagnostics), ev.descriptor(), ev.capability(),
                ev.worldRevision(), ev.observedAtTick(), Optional.of(ev.scope()), Optional.of(mapping), Optional.empty(),
                Optional.of(rb), ev.lib());
    }
    /** Cancels guidance locally only; never claims world rollback and never writes anything. */
    public HologramGuide cancel(HologramGuide guide) {
        return guide == null ? null : guide.cancel();
    }

    private HologramResult invalidPlan(BuildSite site, BuildWorldView world, HologramDegradePolicy policy, String reason) {
        long rev = safeRevision(world);
        long tick = site == null ? 0L : site.observedAtTick();
        ProjectorDescriptor d = ProjectorDescriptor.unavailable(tick, "invalid-plan");
        List<String> denied = List.of(UNREADABLE + ":" + reason);
        ToolCapability capability = new ToolCapability(ToolKind.HOLOGRAM, true, false, 0, 0, 0L, false, Set.of(), denied);
        // Malformed plans cannot be degraded into new build work automatically; require a fresh valid plan.
        HologramOutcome outcome = HologramOutcome.BLOCKED;
        return new HologramResult(outcome, UNREADABLE, denied, d, capability, rev, tick, Optional.empty(),
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty());
    }

    private record Evaluation(ProjectorDescriptor descriptor, ToolCapability capability, HologramScope scope,
            List<String> reasons, List<String> diagnostics, long worldRevision, long observedAtTick,
            Optional<StructureLibReadback> lib) { }

    private Evaluation evaluate(HologramPlanMapping mapping, BuildSite site, BuildWorldView world,
            ProtectionPolicy protection, HologramProbe probe, StructureLibProbe libProbe, HologramMode mode) {
        long revision = safeRevision(world);
        ProjectorState state = safeProbe(probe);
        Optional<StructureLibReadback> lib = safeLibProbe(libProbe);
        long tick = state != null ? state.observedAtTick() : site == null ? 0L : site.observedAtTick();
        ProjectorDescriptor descriptor = state != null ? state.descriptor() : ProjectorDescriptor.unavailable(tick, "probe-unavailable");
        LinkedHashSet<String> reasons = new LinkedHashSet<>();
        LinkedHashSet<String> diagnostics = new LinkedHashSet<>();
        if (state == null) {
            add(reasons, diagnostics, TOOL_CAPABILITY + ":projector_unavailable");
        } else {
            if (!descriptor.detected()) add(reasons, diagnostics, TOOL_CAPABILITY + ":projector_unavailable");
            if (!PROVIDER_HOLOGRAM.equals(descriptor.providerId())) add(reasons, diagnostics, TOOL_CAPABILITY + ":provider_unsupported");
            if (!descriptor.verified()) add(reasons, diagnostics, TOOL_CAPABILITY + ":projector_unverified");
            if (!HOLOGRAM_VERSIONS.contains(descriptor.modVersion())) add(reasons, diagnostics, TOOL_CAPABILITY + ":version_unsupported");
            if (mode == null || !descriptor.supports(mode)) add(reasons, diagnostics, TOOL_CAPABILITY + ":mode_unsupported");
            if (!state.energySufficient()) add(reasons, diagnostics, TOOL_CAPABILITY + ":energy_insufficient");
            if (state.cameraActive()) add(reasons, diagnostics, TOOL_CAPABILITY + ":camera_active");
            if (!state.remoteControlEnabled()) add(reasons, diagnostics, TOOL_CAPABILITY + ":remote_control_unavailable");
        }
        if (lib.isEmpty()) {
            add(reasons, diagnostics, TOOL_CAPABILITY + ":structurelib_unavailable");
        } else {
            StructureLibReadback l = lib.get();
            if (!l.available()) add(reasons, diagnostics, TOOL_CAPABILITY + ":structurelib_unavailable");
            if (!l.verified()) add(reasons, diagnostics, TOOL_CAPABILITY + ":structurelib_unverified");
            if (!STRUCTURELIB_VERSIONS.contains(l.modVersion())) add(reasons, diagnostics, TOOL_CAPABILITY + ":structurelib_version_unsupported");
        }
        HologramScope scope = evaluateScope(mapping, site, world, protection, state, revision);
        for (String code : scope.codes()) add(reasons, diagnostics, code);
        for (HologramScopeCheck failure : scope.failures())
            diagnostics.add(failure.code() + ":" + failure.kind() + (failure.target().isPresent() ? "@" + coords(failure.target().get()) : "") + ":" + failure.detail());
        boolean pass = reasons.isEmpty();
        Set<String> modeNames = new TreeSet<>();
        for (HologramMode supported : descriptor.supportedModes()) modeNames.add(supported.name());
        // P006 frozen rule (README cross-package ruling): readOnly=true => canExecute=false.
        // Readiness for native guidance is expressed by empty deniedReasons plus the adapter's independent checks.
        ToolCapability capability = new ToolCapability(ToolKind.HOLOGRAM, true, false,
                state == null ? 0 : state.tier(), state == null ? 0 : state.rangeBlocks(), state == null ? 0L : state.charge(),
                state != null && state.energySufficient(), modeNames,
                pass ? List.of() : List.copyOf(reasons));
        return new Evaluation(descriptor, capability, scope, List.copyOf(reasons), List.copyOf(diagnostics), revision, tick, lib);
    }

    private HologramScope evaluateScope(HologramPlanMapping mapping, BuildSite site, BuildWorldView world,
            ProtectionPolicy protection, ProjectorState projector, long revision) {
        List<HologramScopeCheck> checks = new ArrayList<>();
        LinkedHashSet<String> codes = new LinkedHashSet<>();
        boolean dimOk = site != null && site.dimension() == mapping.dimension()
                && (projector == null || projector.dimension() == mapping.dimension());
        if (!dimOk) {
            checks.add(new HologramScopeCheck(false, Optional.empty(), "dimension", CROSS_DIMENSION, "site/projector dimension mismatch"));
            codes.add(CROSS_DIMENSION);
        }
        boolean fresh = revision >= 0L && mapping.worldRevision() == revision && site != null && site.worldRevision() == revision;
        if (!fresh) {
            checks.add(new HologramScopeCheck(false, Optional.empty(), "stale", STALE_PLAN, "plan/site/world revision mismatch"));
            codes.add(STALE_PLAN);
        }
        if (site == null) {
            checks.add(new HologramScopeCheck(false, Optional.empty(), "site", UNREADABLE, "site observation missing"));
            codes.add(UNREADABLE);
        }
        for (HologramProjection.Cell cell : mapping.projection().cells()) {
            GridPos target = cell.target();
            boolean anyFailure = false;
            if (site != null && !inSite(site, target)) {
                checks.add(new HologramScopeCheck(false, Optional.of(target), "site", MISMATCH, "target outside observed site bounds"));
                codes.add(MISMATCH);
                anyFailure = true;
            }
            boolean loaded;
            if (world == null) loaded = false;
            else {
                try { loaded = world.chunkLoaded(target); }
                catch (RuntimeException | LinkageError | AssertionError failure) { loaded = false; }
            }
            if (!loaded) {
                checks.add(new HologramScopeCheck(false, Optional.of(target), "chunk", CHUNK_UNLOADED, "target chunk not loaded or unreadable"));
                codes.add(CHUNK_UNLOADED);
                anyFailure = true;
            }
            String protectionCode = protectionCode(protection, target, revision);
            if (protectionCode != null) {
                checks.add(new HologramScopeCheck(false, Optional.of(target), "protection", protectionCode,
                        protectionCode.equals(PROTECTION_DENIED) ? "protection denied" : "protection unknown or unreadable"));
                codes.add(protectionCode);
                anyFailure = true;
            }
            if (projector == null) {
                checks.add(new HologramScopeCheck(false, Optional.of(target), "range", TOOL_CAPABILITY, "projector unavailable for range check"));
                codes.add(TOOL_CAPABILITY);
                anyFailure = true;
            } else if (projector.rangeBlocks() <= 0 || chebyshev(projector.origin(), target) > projector.rangeBlocks()) {
                checks.add(new HologramScopeCheck(false, Optional.of(target), "range", TOOL_CAPABILITY, "target outside projector range"));
                codes.add(TOOL_CAPABILITY);
                anyFailure = true;
            }
            if (!anyFailure) checks.add(new HologramScopeCheck(true, Optional.of(target), "cell", "", "in scope"));
        }
        return new HologramScope(codes.isEmpty(), mapping.dimension(), revision,
                mapping.projection().targetMin(), mapping.projection().targetMax(), checks, List.copyOf(codes));
    }

    private HologramReadback buildReadback(HologramPlanMapping mapping, BuildSite site, BuildWorldView world,
            Evaluation ev, FormationVerifier verifier, StructureSpec structure, int copyIndex) {
        long revision = ev.worldRevision();
        boolean current = revision >= 0L && mapping.worldRevision() == revision && site != null && site.worldRevision() == revision;
        List<HologramReadback.Cell> cells = new ArrayList<>();
        int matched = 0, mismatched = 0, missing = 0, unknown = 0, outOfRange = 0;
        LinkedHashSet<String> codes = new LinkedHashSet<>();
        for (HologramProjection.Cell expected : mapping.projection().cells()) {
            GridPos target = expected.target();
            HologramReadback.Cell result;
            if (site == null || !inSite(site, target) || !withinProjectorRange(mapping, site, world, target, ev)) {
                outOfRange++;
                String code = site == null || !inSite(site, target) ? MISMATCH : TOOL_CAPABILITY;
                result = new HologramReadback.Cell(expected.stepIndex(), target, expected.expectedBlockId(), expected.expectedMeta(),
                        expected.expectedConfig().isEmpty(), "", null, HologramReadback.Status.OUT_OF_RANGE, code,
                        site == null || !inSite(site, target) ? "out_of_site" : "out_of_range_or_projector_unavailable");
                codes.add(code);
            } else {
                BlockIdentity actual = null;
                boolean loaded;
                try { loaded = world != null && world.chunkLoaded(target); }
                catch (RuntimeException | LinkageError | AssertionError failure) { loaded = false; }
                if (!loaded) {
                    unknown++;
                    result = new HologramReadback.Cell(expected.stepIndex(), target, expected.expectedBlockId(), expected.expectedMeta(),
                            expected.expectedConfig().isEmpty(), "", null, HologramReadback.Status.UNKNOWN, UNREADABLE, "chunk_unloaded");
                    codes.add(UNREADABLE);
                } else {
                    try { actual = world.blockAt(target); }
                    catch (RuntimeException | LinkageError | AssertionError failure) { actual = null; }
                    if (actual == null) {
                        unknown++;
                        result = new HologramReadback.Cell(expected.stepIndex(), target, expected.expectedBlockId(), expected.expectedMeta(),
                                expected.expectedConfig().isEmpty(), "", null, HologramReadback.Status.UNKNOWN, UNREADABLE, "block_unreadable");
                        codes.add(UNREADABLE);
                    } else if ("minecraft:air".equals(actual.blockId()) && !"minecraft:air".equals(expected.expectedBlockId())) {
                        missing++;
                        result = new HologramReadback.Cell(expected.stepIndex(), target, expected.expectedBlockId(), expected.expectedMeta(),
                                expected.expectedConfig().isEmpty(), actual.blockId(), actual.meta(), HologramReadback.Status.MISSING, MISSING, "missing_block");
                        codes.add(MISSING);
                    } else if (!actual.blockId().equals(expected.expectedBlockId()) || actual.meta() != expected.expectedMeta()) {
                        mismatched++;
                        result = new HologramReadback.Cell(expected.stepIndex(), target, expected.expectedBlockId(), expected.expectedMeta(),
                                expected.expectedConfig().isEmpty(), actual.blockId(), actual.meta(), HologramReadback.Status.MISMATCHED, MISMATCH,
                                "expected=" + expected.expectedBlockId() + "/" + expected.expectedMeta() + " actual=" + actual.blockId() + "/" + actual.meta());
                        codes.add(MISMATCH);
                    } else if (!expected.expectedConfig().isEmpty()) {
                        unknown++;
                        result = new HologramReadback.Cell(expected.stepIndex(), target, expected.expectedBlockId(), expected.expectedMeta(),
                                false, actual.blockId(), actual.meta(), HologramReadback.Status.UNKNOWN, UNREADABLE, "expected_config_unavailable");
                        codes.add(UNREADABLE);
                    } else {
                        matched++;
                        result = new HologramReadback.Cell(expected.stepIndex(), target, expected.expectedBlockId(), expected.expectedMeta(),
                                true, actual.blockId(), actual.meta(), HologramReadback.Status.MATCHED, "", "");
                    }
                }
            }
            cells.add(result);
        }
        Optional<FormationState> formationState = Optional.empty();
        boolean formationConfirmed = true;
        if (structure != null && !cells.isEmpty()) {
            if (verifier == null) {
                formationState = Optional.of(FormationState.UNKNOWN);
                formationConfirmed = false;
                codes.add(UNREADABLE);
            } else {
                FormationResult result;
                try { result = verifier.verify(structure, site, copyIndex, world); }
                catch (RuntimeException | LinkageError | AssertionError failure) { result = null; }
                if (result == null) {
                    formationState = Optional.of(FormationState.UNKNOWN);
                    formationConfirmed = false;
                    codes.add(UNREADABLE);
                } else {
                    formationState = Optional.of(result.state());
                    formationConfirmed = result.state() == FormationState.FORMED;
                    for (FormationIssue issue : result.issues()) if (!issue.code().isEmpty()) codes.add(issue.code());
                    if (!formationConfirmed && result.issues().isEmpty()) codes.add(result.state() == FormationState.UNKNOWN ? UNREADABLE : MISSING);
                }
            }
        }
        return new HologramReadback(revision, ev.observedAtTick(), !current, current, formationState, cells,
                matched, mismatched, missing, unknown, outOfRange, List.copyOf(codes), formationConfirmed);
    }

    private static boolean withinProjectorRange(HologramPlanMapping mapping, BuildSite site, BuildWorldView world,
            GridPos target, Evaluation ev) {
        // Re-read projector from capability facts is not available; range was already checked in scope.
        return ev.scope().checks().stream().noneMatch(c -> !c.ok() && c.kind().equals("range") && c.target().filter(target::equals).isPresent())
                && ev.scope().checks().stream().noneMatch(c -> !c.ok() && c.kind().equals("range") && c.target().isEmpty());
    }
    private static String protectionCode(ProtectionPolicy policy, GridPos target, long revision) {
        if (policy == null) return PROTECTION_UNKNOWN;
        try {
            ProtectionVerdict verdict = policy.check(target, "hologram-readonly-scope", revision);
            if (verdict == null || verdict.decision() == null) return PROTECTION_UNKNOWN;
            return switch (verdict.decision()) {
                case ALLOW -> null;
                case DENY -> PROTECTION_DENIED;
                case UNKNOWN -> PROTECTION_UNKNOWN;
            };
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            return PROTECTION_UNKNOWN;
        }
    }
    private static boolean inSite(BuildSite site, GridPos p) {
        return p.x() >= site.targetMin().x() && p.x() <= site.targetMax().x()
                && p.y() >= site.targetMin().y() && p.y() <= site.targetMax().y()
                && p.z() >= site.targetMin().z() && p.z() <= site.targetMax().z();
    }
    private static long chebyshev(GridPos a, GridPos b) {
        return Math.max(Math.abs((long) a.x() - b.x()), Math.max(Math.abs((long) a.y() - b.y()), Math.abs((long) a.z() - b.z())));
    }
    private static long safeRevision(BuildWorldView world) {
        if (world == null) return -1L;
        try { return world.revision(); }
        catch (RuntimeException | LinkageError | AssertionError failure) { return -1L; }
    }
    private static ProjectorState safeProbe(HologramProbe probe) {
        if (probe == null) return null;
        try {
            Optional<ProjectorState> result = probe.probe();
            return result == null ? null : result.orElse(null);
        } catch (RuntimeException | LinkageError | AssertionError failure) { return null; }
    }
    private static Optional<StructureLibReadback> safeLibProbe(StructureLibProbe probe) {
        if (probe == null) return Optional.empty();
        try {
            Optional<StructureLibReadback> result = probe.probe();
            return result == null ? Optional.empty() : result;
        } catch (RuntimeException | LinkageError | AssertionError failure) { return Optional.empty(); }
    }
    private static void add(Set<String> reasons, Set<String> diagnostics, String token) {
        reasons.add(token);
        diagnostics.add(token);
    }
    private static String firstCode(List<String> diagnostics) {
        for (String token : diagnostics) if (token != null && token.startsWith("RTS-BLD-") && token.length() >= 11)
            return token.substring(0, 11);
        return UNREADABLE;
    }
    private static String coords(GridPos p) { return p.x() + "," + p.y() + "," + p.z(); }
}
