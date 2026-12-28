package com.gtnhrts.forge.ui;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ServiceRegistry;
import com.gtnhrts.rts.archcore.blueprint.diff.OccupancyView;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintBuilder;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintDigest;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintModel;
import com.gtnhrts.rts.archcore.blueprint.transform.ArrayExpander;
import com.gtnhrts.rts.archcore.blueprint.transform.BlueprintTransformer;
import com.gtnhrts.rts.archcore.projection.*;
import com.gtnhrts.rts.archcore.structure.StructureTemplate;
import com.gtnhrts.rts.archcore.structure.StructureTemplateRegistry;
import com.gtnhrts.rts.architect.blueprint.library.BlueprintLibraryService;
import com.gtnhrts.rts.architect.projection.ProjectionPreview;
import com.gtnhrts.rts.architect.projection.ProjectionRenderConfig;
import com.gtnhrts.rts.architect.projection.ProjectionRenderService;
import com.gtnhrts.rts.core.command.CommandRegistry;
import com.gtnhrts.rts.ui.page.build.BlueprintLibraryView;
import com.gtnhrts.rts.ui.page.build.BuildPage;
import com.gtnhrts.rts.ui.page.build.ProjectionView;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Supplier;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.util.MovingObjectPosition;
import net.minecraftforge.common.util.ForgeDirection;

/** Main-thread adapter. Only explicit commands derive a model; rendering consumes cached DTOs. */
final class BlueprintUiBridge implements BuildPage.BuildSource {
    private static final String TEMPLATE = "template:";
    private static final String KEY = "rts.ui.build.preview.";
    private static final ArraySpec SINGLE = new ArraySpec(1, 1, 1, new GridPos(0, 0, 0), false);
    private static final List<Face> DIRECTIONS = List.of(Face.SOUTH, Face.WEST, Face.NORTH, Face.EAST);
    private static final ProtectionPolicy UNKNOWN = (p, action, revision) ->
            new ProtectionVerdict(ProtectionDecision.UNKNOWN, ProtectionSource.PASSIVE, "preview-only");

    record Target(GridPos anchor, ProjectionWorld world) { }
    private record Active(ProjectionModel model, ProjectionView.Projection view, GridPos anchor, int turns) { }
    private final ServiceRegistry services;
    private final Supplier<Target> target;
    private final boolean registered;
    private Active active;
    private BuildPage.BuildData data = BuildPage.BuildData.empty();

    BlueprintUiBridge(ServiceRegistry services) { this(services, BlueprintUiBridge::clientTarget); }

    BlueprintUiBridge(ServiceRegistry services, Supplier<Target> target) {
        this.services = services;
        this.target = target;
        registered = services.find(CommandRegistry.class).map(bus ->
                bus.register("build.project", new ModuleId("ui"), this::handle)).orElse(false);
    }

    @Override public boolean previewEnabled() {
        return registered && services.find(ProjectionPreview.class).isPresent()
                && services.find(ProjectionRenderService.class).isPresent();
    }

    @Override public BuildPage.BuildData read() { return data; }

    void refresh() {
        var entries = new ArrayList<BlueprintLibraryView.Entry>();
        try {
            var library = services.find(BlueprintLibraryService.class).orElse(null);
            if (library != null) for (var asset : library.view().activeAssets()) {
                var meta = asset.meta();
                var result = library.readCurrent(meta.assetId());
                entries.add(entry(meta.assetId(), meta.name().isBlank() ? meta.assetId() : meta.name(),
                        result.value(), result.messageKey(), Set.copyOf(meta.tags())));
            }
        } catch (RuntimeException unreadable) {
            // A damaged library must not hide the independent registered structure templates.
            entries.add(entry("unreadable", "rts.ui.build.blueprint.unreadable", null, "", Set.of()));
        }
        services.find(StructureTemplateRegistry.class).ifPresent(registry -> {
            for (var template : registry.all()) {
                if (template.variable()) continue; // no fixed pose or cells to project
                entries.add(entry(TEMPLATE + template.templateId(), template.displayName(), shape(template),
                        KEY + "template", Set.of(template.family().name())));
            }
        });
        if (!ownsPreview()) active = null;
        publish(entries);
    }

    private void publish(List<BlueprintLibraryView.Entry> entries) {
        data = new BuildPage.BuildData(entries, active == null ? List.of() : List.of(active.view()),
                List.of(), List.of(), null);
    }

    private static BlueprintLibraryView.Entry entry(String id, String name, Blueprint blueprint, String note, Set<String> tags) {
        var size = blueprint == null ? new GridPos(0, 0, 0) : blueprint.size();
        int roles = blueprint == null ? 0 : (int) blueprint.cells().values().stream()
                .flatMap(cell -> cell.roles().stream()).filter(role -> role != StructureRole.ANY).distinct().count();
        return new BlueprintLibraryView.Entry(id, name, size.x(), size.y(), size.z(), blueprint == null ? 0 : 1,
                roles, note, blueprint != null, tags);
    }

    /** Logical slots are not real block/item ids: do not pick one of a part's allowed alternatives. */
    private static Blueprint shape(StructureTemplate template) {
        var spec = template.toSpec();
        var builder = new BlueprintBuilder().name(template.displayName()).sourceHash(template.templateId())
                .size(spec.size()).anchor(new BlueprintAnchor(spec.pivot(), spec.controllerCell()));
        spec.parts().forEach((pos, part) -> {
            String slot = part.required() ? part.role().name() : "OPTIONAL";
            builder.cell(new BlueprintCell(pos, "rts:slot/" + slot, 0, Map.of(), Map.of(), Map.of(), List.of(part.role())));
        });
        return builder.build();
    }

    private Blueprint resolve(String id) {
        if (id.startsWith(TEMPLATE)) return services.find(StructureTemplateRegistry.class)
                .flatMap(registry -> registry.byId(id.substring(TEMPLATE.length())))
                .filter(t -> !t.variable()).map(BlueprintUiBridge::shape).orElse(null);
        return services.find(BlueprintLibraryService.class).map(library -> library.readCurrent(id).value()).orElse(null);
    }

    private boolean ownsPreview() {
        return active != null && services.find(ProjectionPreview.class).flatMap(ProjectionPreview::currentModel)
                .orElse(null) == active.model();
    }

    void reset() {
        if (ownsPreview()) services.require(ProjectionPreview.class).clear();
        active = null;
        data = BuildPage.BuildData.empty();
    }

    private CommandResult handle(CommandContext context, RtsCommand command) {
        if (command.origin() != CommandOrigin.PLAYER_UI || !context.attributes().isEmpty() || !previewEnabled())
            return reject(command, "unavailable");
        var args = command.args();
        var preview = services.require(ProjectionPreview.class);
        if ("stop".equals(args.get("action"))) {
            if (!ownsPreview() || !args.equals(Map.of("action", "stop", "projectionId", active.view().projectionId())))
                return reject(command, "stale");
            preview.clear();
            active = null;
            publish(data.blueprints());
            return new CommandResult(command.id(), true, "", KEY + "cleared", Map.of(), context.tick());
        }
        String id = args.get("blueprintId");
        var entry = data.blueprints().stream().filter(e -> e.blueprintId().equals(id) && !e.empty()).findFirst().orElse(null);
        if (entry == null || !"start".equals(args.get("action"))) return reject(command, "unavailable");
        boolean rotate = "rotate".equals(args.get("anchorRef"));
        if (rotate) {
            if (!ownsPreview() || !active.view().blueprintId().equals(id)
                    || !active.view().projectionId().equals(args.get("projectionId")) || args.size() != 4)
                return reject(command, "stale");
        } else if (!"crosshair".equals(args.get("anchorRef")) || args.size() != 3) return reject(command, "unavailable");
        try {
            Target site = target.get();
            if (site == null || (rotate && active.model().dimension() != site.world().dimension())) return reject(command, "stale");
            GridPos anchor = rotate ? active.anchor() : site.anchor();
            if (anchor == null) return reject(command, "aim");
            int turns = rotate ? (active.turns() + 1) % DIRECTIONS.size() : 0;
            Blueprint blueprint = resolve(id);
            if (blueprint == null || !BlueprintModel.isValid(blueprint)) return reject(command, "unavailable");
            if (blueprint.cells().size() > ProjectionRenderConfig.DEFAULT_CELLS) return reject(command, "large");
            String projectionId = command.id().canonical();
            var request = request(projectionId, blueprint, anchor, turns, site.world(), context.tick(), id.startsWith(TEMPLATE));
            if (request == null) return reject(command, "invalid");
            var model = preview.show(request);
            var view = describe(entry, model, anchor, turns);
            active = new Active(model, view, anchor, turns);
            publish(data.blueprints());
            return new CommandResult(command.id(), true, "", KEY + "shown", Map.of("projectionId", projectionId), context.tick());
        } catch (RuntimeException failure) {
            return reject(command, "unavailable");
        }
    }

    private static CommandResult reject(RtsCommand command, String reason) {
        return new CommandResult(command.id(), false, "RTS-UI-003", KEY + reason, Map.of(), 0);
    }

    private ProjectionRequest request(String id, Blueprint blueprint, GridPos anchor, int turns,
            ProjectionWorld world, long tick, boolean template) {
        var transform = new Transform(DIRECTIONS.get(turns), Face.UP, 0);
        var transformed = BlueprintTransformer.transform(blueprint, transform);
        var layout = ArrayExpander.expand(transformed, anchor, SINGLE);
        if (!layout.valid()) return null;
        var cells = new ArrayList<PlacementCell>();
        for (var placement : layout.uniquePlacements()) {
            var cell = transformed.cells().get(placement.local());
            if (Set.of("minecraft:air", "air", "minecraft:cave_air").contains(cell.blockId())) continue;
            if (!world.chunkLoaded(placement.world())) return null;
            cells.add(new PlacementCell(placement.world(), placement.sourceLocal(), 0, CellAction.PLACE,
                    cell.blockId(), cell.meta(), cell.config(), cell.roles().stream().findFirst().orElse(StructureRole.ANY), ""));
        }
        if (cells.isEmpty()) return null;
        String source = BlueprintDigest.contentHash(blueprint);
        String hash = BlueprintDigest.sha256((source + ":" + anchor + ":" + turns + ":" + world.dimension())
                .getBytes(StandardCharsets.UTF_8));
        // Only a geometric preview. No stock, item substitutions or permissions are inferred.
        var step = new BuildStep(0, BuildStepKind.PLACE, cells, Set.of(), false, Map.of());
        var plan = new BuildPlan(id, source, world.dimension(), anchor, blueprint.anchor().pivot(), transform,
                SINGLE, List.of(step), Map.of(), blueprint.issues(), hash, world.worldRevision());
        var site = new BuildSite(id, world.dimension(), anchor, layout.targetMin(), layout.targetMax(),
                world.worldRevision(), tick, true);
        var policy = template ? UNKNOWN : services.find(ProtectionPolicy.class).orElse(UNKNOWN);
        var occupancy = services.find(OccupancyView.class).orElseGet(OccupancyView::none);
        return new ProjectionRequest(plan, site, world, policy, pos -> occupancy.at(pos).stream().findFirst(),
                ProjectionStock.unknown(), new ProjectionConfig(anchor, -1, ""));
    }

    private static ProjectionView.Projection describe(BlueprintLibraryView.Entry entry, ProjectionModel model,
            GridPos anchor, int turns) {
        boolean template = entry.blueprintId().startsWith(TEMPLATE);
        var totals = new TreeMap<String, Integer>();
        for (var cell : model.cells().values()) {
            String key = template ? KEY + "slot." + cell.expectedBlockId().substring("rts:slot/".length())
                    : cell.expectedBlockId() + ":" + cell.expectedMeta();
            totals.merge(key, 1, Integer::sum);
        }
        var materials = totals.entrySet().stream().map(e -> new ProjectionView.Material(e.getKey(), e.getValue(), 0, 0, false)).toList();
        var lines = List.of(KEY + "anchor " + anchor.x() + ", " + anchor.y() + ", " + anchor.z() + "   " + turns * 90 + "°",
                KEY + (template ? "template" : "counts") + " " + model.summary().total());
        String status = model.summary().alreadyMatched() == model.summary().total() ? ProjectionView.ALREADY_MATCHED
                : ProjectionView.BLOCKED; // unknown protection/stock is never evidence of buildability
        return new ProjectionView.Projection(model.planId(), entry.blueprintId(), entry.titleKey(), status,
                model.stale(), model.worldRevision(), materials, lines, List.of());
    }

    private static Target clientTarget() {
        var mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) return null;
        var hit = mc.objectMouseOver;
        GridPos anchor = null;
        if (hit != null && hit.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK && hit.sideHit >= 0 && hit.sideHit < 6) {
            var side = ForgeDirection.getOrientation(hit.sideHit);
            anchor = new GridPos(hit.blockX + side.offsetX, hit.blockY + side.offsetY, hit.blockZ + side.offsetZ);
        }
        return new Target(anchor, new ClientWorld(mc.theWorld, mc.theWorld.getTotalWorldTime()));
    }

    /** Only retained during a single synchronous derivation. Client chunk lookup returns a blank for unloaded chunks. */
    private record ClientWorld(WorldClient world, long worldRevision) implements ProjectionWorld {
        @Override public int dimension() { return world.provider.dimensionId; }
        @Override public boolean chunkLoaded(GridPos p) {
            return p.y() >= 0 && p.y() < world.getHeight() && !world.getChunkFromBlockCoords(p.x(), p.z()).isEmpty();
        }
        @Override public BlockIdentity blockAt(GridPos p) {
            if (!chunkLoaded(p)) return null;
            var block = world.getBlock(p.x(), p.y(), p.z());
            var name = Block.blockRegistry.getNameForObject(block);
            return name == null ? null : new BlockIdentity(name, world.getBlockMetadata(p.x(), p.y(), p.z()), null);
        }
        @Override public boolean isReplaceable(GridPos pos) { return false; }
        @Override public boolean configObservable(GridPos pos) { return false; }
        @Override public Map<String, String> configAt(GridPos pos) { return Map.of(); }
    }
}
