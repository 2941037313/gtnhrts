package com.gtnhrts.rts.architect.select;

import com.gtnhrts.rts.api.blueprint.Bounds;
import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.nav.InputEvent;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Single-instance main-thread selection state machine. It mutates only its own selection/history,
 * never BuildPlan/tasks/world/items/files/net. Inputs are explicit hits/commands from P094/P107.
 */
public final class SelectionWorkspace {
    private final SelectionLimits limits;
    private SelectionTool tool = SelectionTool.BOX;
    private SelectionState state = SelectionState.IDLE;
    private SelectionBox box;
    private SelectionRegion region;
    private LayerSelection layers = LayerSelection.ALL;
    private SelectionClip clip;
    private SelectionRejection lastRejection;
    private final SelectionHistory history = new SelectionHistory();
    private final EnumMap<SelectionTool, SelectionPin> pins = new EnumMap<>(SelectionTool.class);
    private int dimension = -1;
    private long worldRevision = -1L;
    private long observedAtTick = -1L;
    private int worldMinY;
    private int worldMaxY;
    private long selectionRevision = -1L;
    private final Map<BlockPos, Boolean> loaded = new HashMap<>();
    private boolean hasSnapshot;

    private SelectionBox dragBaselineBox;
    private SelectionRegion dragBaselineRegion;
    private LayerSelection dragBaselineLayers;
    private SelectionState dragBaselineState = SelectionState.IDLE;
    private SelectionHandle activeHandle;
    private boolean handleDrag;

    public SelectionWorkspace() {
        this(SelectionLimits.standard());
    }

    public SelectionWorkspace(SelectionLimits limits) {
        this.limits = Objects.requireNonNull(limits, "limits");
        this.worldMinY = 0;
        this.worldMaxY = 255;
    }

    public SelectionLimits limits() {
        return limits;
    }

    public SelectionTool tool() {
        return tool;
    }

    public SelectionState state() {
        return state;
    }

    public LayerSelection layers() {
        return layers;
    }

    public int dimension() {
        return dimension;
    }

    public long worldRevision() {
        return worldRevision;
    }

    public Optional<SelectionBox> box() {
        return Optional.ofNullable(box);
    }

    public Optional<SelectionRegion> region() {
        return Optional.ofNullable(region);
    }

    public Optional<SelectionClip> currentClip() {
        return Optional.ofNullable(clip);
    }

    public Optional<SelectionRejection> lastRejection() {
        return Optional.ofNullable(lastRejection);
    }

    public Optional<SelectionPin> currentPin() {
        return Optional.ofNullable(pins.get(tool));
    }

    public SelectionHistory history() {
        return history;
    }

    public SelectionSnapshot snapshot() {
        return new SelectionSnapshot(tool, state, box, region, layers, clip, pins.get(tool), Math.max(0, dimension),
                worldRevision, observedAtTick);
    }

    private Optional<SelectionRejection> reject(SelectionCode code, GridPos at, String detail) {
        SelectionRejection rejection = SelectionRejection.of(code, at, detail);
        lastRejection = rejection;
        return Optional.of(rejection);
    }

    /** P029 observation: only selection staleness/loaded cache is updated; never loads/reads more. */
    public Optional<SelectionRejection> onWorldSnapshot(WorldSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        boolean hadSnapshot = hasSnapshot;
        int previousDimension = dimension;
        long previousRevision = worldRevision;
        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;
        loaded.clear();
        for (BlockView block : snapshot.blocks()) {
            if (block == null) continue;
            loaded.put(block.pos(), block.loaded());
            if (block.loaded()) {
                minY = Math.min(minY, block.pos().y());
                maxY = Math.max(maxY, block.pos().y());
            }
        }
        dimension = snapshot.dimension();
        worldRevision = snapshot.revision();
        observedAtTick = snapshot.tick();
        worldMinY = minY == Integer.MAX_VALUE ? 0 : minY;
        worldMaxY = maxY == Integer.MIN_VALUE ? 255 : maxY;
        hasSnapshot = true;
        if (hadSnapshot && previousDimension != dimension) {
            box = null;
            region = null;
            clip = null;
            layers = LayerSelection.ALL;
            state = SelectionState.STALE;
            history.reset();
            pins.remove(tool);
            clearDrag();
            selectionRevision = worldRevision;
            return reject(SelectionCode.DIMENSION_MISMATCH, null, "dimension-changed");
        }
        if (!hadSnapshot) {
            return Optional.empty();
        }
        if (box == null && region == null) {
            return Optional.empty();
        }
        boolean revisionChanged = previousRevision != worldRevision;
        rebuild(state == SelectionState.STALE || revisionChanged);
        return Optional.ofNullable(lastRejection);
    }

    private boolean isLoaded(GridPos pos) {
        return Boolean.TRUE.equals(loaded.get(new BlockPos(pos.x(), pos.y(), pos.z())));
    }

    private boolean inHeight(int y) {
        return y >= worldMinY && y <= worldMaxY;
    }

    private GridPos staleAnchor() {
        if (box != null) return box.first();
        if (region != null) return new GridPos(region.minX(), region.baseY(), region.minZ());
        return null;
    }

    private boolean cornersLoaded() {
        if (box != null) {
            return isLoaded(box.first()) && isLoaded(box.second());
        }
        if (region != null) {
            return isLoaded(new GridPos(region.minX(), region.baseY(), region.minZ()))
                    && isLoaded(new GridPos(region.maxX(), region.baseY(), region.maxZ()));
        }
        return true;
    }

    private GridPos firstUnloadedCorner() {
        if (box != null) {
            if (!isLoaded(box.first())) return box.first();
            if (!isLoaded(box.second())) return box.second();
        }
        if (region != null) {
            GridPos a = new GridPos(region.minX(), region.baseY(), region.minZ());
            GridPos b = new GridPos(region.maxX(), region.baseY(), region.maxZ());
            if (!isLoaded(a)) return a;
            if (!isLoaded(b)) return b;
        }
        return staleAnchor();
    }

    /** Rebuilds the immutable clip from current selection and explicit layers; never scans world. */
    private void rebuild(boolean forceStale) {
        if (box == null && region == null) {
            clip = null;
            if (!forceStale && state != SelectionState.PICKING && state != SelectionState.DRAGGING) {
                state = SelectionState.IDLE;
            }
            return;
        }
        boolean interactive = state == SelectionState.PICKING || state == SelectionState.DRAGGING;
        GridPos first;
        GridPos second;
        Bounds bounds;
        int columnsX;
        int columnsZ;
        List<Integer> yLayers;
        if (region != null) {
            first = new GridPos(region.minX(), region.baseY(), region.minZ());
            second = new GridPos(region.maxX(), region.baseY(), region.maxZ());
            bounds = new com.gtnhrts.rts.api.blueprint.FirstCorner(first, second).normalize();
            columnsX = region.maxX() - region.minX() + 1;
            columnsZ = region.maxZ() - region.minZ() + 1;
            yLayers = layers.resolve(worldMinY, worldMaxY, region.baseY());
        } else {
            bounds = box.normalize();
            first = box.first();
            second = box.second();
            columnsX = bounds.size().x();
            columnsZ = bounds.size().z();
            int minBoxY = bounds.min().y();
            int maxBoxY = minBoxY + bounds.size().y() - 1;
            yLayers = layers.resolve(minBoxY, maxBoxY, box.first().y());
        }
        boolean stale = forceStale || selectionRevision != worldRevision || !cornersLoaded()
                || (box != null && (!inHeight(box.first().y()) || !inHeight(box.second().y())))
                || (region != null && !inHeight(region.baseY()));
        if (!cornersLoaded()) {
            stale = true;
            SelectionRejection rejection = SelectionRejection.of(SelectionCode.UNLOADED, firstUnloadedCorner(),
                    "selected-corner-unloaded");
            lastRejection = rejection;
        } else if (selectionRevision != worldRevision) {
            lastRejection = SelectionRejection.of(SelectionCode.STALE, staleAnchor(), "world-revision-changed");
        } else if (yLayers.isEmpty()) {
            lastRejection = SelectionRejection.of(SelectionCode.LAYER_EMPTY, first, "no-layers-in-selection");
        } else if (!stale && lastRejection != null && (lastRejection.reason() == SelectionCode.STALE
                || lastRejection.reason() == SelectionCode.UNLOADED
                || lastRejection.reason() == SelectionCode.LAYER_EMPTY
                || lastRejection.reason() == SelectionCode.LIMIT_EXCEEDED)) {
            lastRejection = null;
        }
        if (yLayers.isEmpty()) {
            clip = SelectionClip.empty(first, second, bounds, stale);
            state = stale ? SelectionState.STALE : (interactive ? state : SelectionState.READY);
            return;
        }
        long perLayerLong = (long) columnsX * (long) columnsZ;
        long total = perLayerLong * yLayers.size();
        if (columnsX > limits.maxDim() || columnsZ > limits.maxDim() || total > limits.maxCells()
                || total > Integer.MAX_VALUE) {
            clip = null;
            state = stale ? SelectionState.STALE : (interactive ? state : SelectionState.READY);
            lastRejection = SelectionRejection.of(SelectionCode.LIMIT_EXCEEDED, first,
                    total > limits.maxCells() || perLayerLong > limits.maxCells() ? "max-cells" : "max-dimension");
            return;
        }
        LinkedHashMap<Integer, Integer> perLayer = new LinkedHashMap<>();
        for (int y : yLayers) perLayer.put(y, (int) perLayerLong);
        clip = new SelectionClip(first, second, bounds, yLayers, perLayer, (int) total, false, stale);
        state = stale ? SelectionState.STALE : (interactive ? state : SelectionState.READY);
    }

    private Optional<SelectionRejection> validateWorldPoint(GridPos pos, boolean hitLoaded) {
        if (pos == null) {
            return reject(SelectionCode.INVALID_BOX, null, "null-point");
        }
        if (!inHeight(pos.y())) {
            return reject(SelectionCode.OUT_OF_BOUNDS, pos, "height-out-of-bounds");
        }
        if (!hitLoaded || !isLoaded(pos)) {
            return reject(SelectionCode.UNLOADED, pos, "point-unloaded");
        }
        return Optional.empty();
    }

    private boolean boxWithinLimits(SelectionBox candidate) {
        SelectionSize size = candidate.size();
        return limits.accepts(size);
    }

    private void saveBaseline() {
        dragBaselineBox = box;
        dragBaselineRegion = region;
        dragBaselineLayers = layers;
        dragBaselineState = state;
        activeHandle = null;
        handleDrag = false;
    }

    private void clearDrag() {
        dragBaselineBox = null;
        dragBaselineRegion = null;
        dragBaselineLayers = null;
        dragBaselineState = SelectionState.IDLE;
        activeHandle = null;
        handleDrag = false;
    }

    private void commitHistory() {
        if (clip == null || clip.empty() || clip.stale()) return;
        if (region != null) {
            history.commit(SelectionHistory.Entry.region(region, layers));
        } else if (box != null) {
            history.commit(SelectionHistory.Entry.box(box, layers));
        }
    }

    /** Primary pointer hit from P094/P107. Tool BOX/POINT/HANDLE/SIZE/LAYER use box; REGION uses x/z. */
    public Optional<SelectionRejection> click(GridPos hit, Face face, boolean hitLoaded, SnapMode snapMode) {
        lastRejection = null;
        if (hit == null || snapMode == null) {
            return reject(SelectionCode.INVALID_BOX, hit, "invalid-hit");
        }
        if (snapMode == SnapMode.FACE_ADJACENT && face == null) {
            return reject(SelectionCode.INVALID_BOX, hit, "missing-face");
        }
        if (state == SelectionState.PICKING || state == SelectionState.DRAGGING) {
            if (box != null || region != null) {
                if (state == SelectionState.DRAGGING) {
                    return reject(SelectionCode.INVALID_BOX, hit, "drag-in-progress");
                }
            }
        }
        SelectionBox referenceForEdge = tool == SelectionTool.REGION ? null : box;
        GridPos snapped = SelectionSnap.apply(hit, face, snapMode, referenceForEdge);
        Optional<SelectionRejection> invalid = validateWorldPoint(snapped, hitLoaded);
        if (invalid.isPresent()) return invalid;

        if (tool == SelectionTool.POINT) {
            SelectionBox candidate = new SelectionBox(snapped, snapped);
            if (!boxWithinLimits(candidate)) return reject(SelectionCode.LIMIT_EXCEEDED, snapped, "box-limit");
            SelectionBox previousBox = box;
            SelectionRegion previousRegion = region;
            LayerSelection previousLayers = layers;
            SelectionState previousState = state;
            box = candidate;
            region = null;
            selectionRevision = worldRevision;
            state = SelectionState.READY;
            clearDrag();
            rebuild(false);
            if (lastRejection != null && lastRejection.reason() == SelectionCode.LIMIT_EXCEEDED) {
                box = previousBox;
                region = previousRegion;
                layers = previousLayers;
                state = previousState;
                return Optional.of(lastRejection);
            }
            if (lastRejection == null) commitHistory();
            return Optional.ofNullable(lastRejection);
        }

        if (tool == SelectionTool.REGION) {
            if (state == SelectionState.IDLE || state == SelectionState.READY || state == SelectionState.STALE
                    || region == null) {
                saveBaseline();
                region = new SelectionRegion(snapped.x(), snapped.x(), snapped.z(), snapped.z(), snapped.y(), layers);
                box = null;
                selectionRevision = worldRevision;
                state = SelectionState.PICKING;
                rebuild(false);
                if (lastRejection != null && lastRejection.reason() == SelectionCode.LIMIT_EXCEEDED) {
                    restoreBaseline();
                    return Optional.of(lastRejection);
                }
                return Optional.ofNullable(lastRejection);
            }
            // second click while PICKING commits the footprint
            SelectionRegion previous = region;
            SelectionRegion candidate = region.withFootprint(region.minX(), snapped.x(), region.minZ(), snapped.z(),
                    snapped.y(), layers);
            if (candidate.widthX() > limits.maxDim() || candidate.widthZ() > limits.maxDim()) {
                return reject(SelectionCode.LIMIT_EXCEEDED, snapped, "max-dimension");
            }
            region = candidate;
            state = SelectionState.READY;
            rebuild(false);
            if (lastRejection != null && lastRejection.reason() == SelectionCode.LIMIT_EXCEEDED) {
                region = previous;
                rebuild(false);
                return Optional.of(lastRejection);
            }
            if (lastRejection == null) {
                commitHistory();
                clearDrag();
            }
            return Optional.ofNullable(lastRejection);
        }

        // BOX and edit tools (HANDLE/SIZE/LAYER) use two-click box picking.
        if (state == SelectionState.PICKING && box != null) {
            SelectionBox previous = box;
            SelectionBox candidate = box.withSecond(snapped);
            if (!boxWithinLimits(candidate)) {
                return reject(SelectionCode.LIMIT_EXCEEDED, snapped, "box-limit");
            }
            box = candidate;
            region = null;
            state = SelectionState.READY;
            rebuild(false);
            if (lastRejection != null && lastRejection.reason() == SelectionCode.LIMIT_EXCEEDED) {
                box = previous;
                rebuild(false);
                return Optional.of(lastRejection);
            }
            if (lastRejection == null) {
                commitHistory();
                clearDrag();
            }
            return Optional.ofNullable(lastRejection);
        }
        // first/third click starts a new uncommitted box, baseline remains restorable by cancelDrag.
        saveBaseline();
        box = new SelectionBox(snapped, snapped);
        region = null;
        selectionRevision = worldRevision;
        state = SelectionState.PICKING;
        rebuild(false);
        if (lastRejection != null && lastRejection.reason() == SelectionCode.LIMIT_EXCEEDED) {
            restoreBaseline();
            return Optional.of(lastRejection);
        }
        return Optional.ofNullable(lastRejection);
    }

    private void restoreBaseline() {
        box = dragBaselineBox;
        region = dragBaselineRegion;
        layers = dragBaselineLayers == null ? LayerSelection.ALL : dragBaselineLayers;
        state = dragBaselineState == null ? SelectionState.IDLE : dragBaselineState;
        clearDrag();
        rebuild(state == SelectionState.STALE);
    }

    /** Real-time drag updates second (box) or x/z footprint (region) without committing history. */
    public Optional<SelectionRejection> dragTo(GridPos hit, Face face, boolean hitLoaded, SnapMode snapMode) {
        lastRejection = null;
        if (state != SelectionState.PICKING && state != SelectionState.DRAGGING) {
            return reject(SelectionCode.NO_SELECTION, hit, "no-active-drag");
        }
        if (box == null && region == null) {
            return reject(SelectionCode.NO_SELECTION, hit, "no-active-selection");
        }
        if (hit == null || snapMode == null || (snapMode == SnapMode.FACE_ADJACENT && face == null)) {
            return reject(SelectionCode.INVALID_BOX, hit, "invalid-drag-hit");
        }
        GridPos snapped = SelectionSnap.apply(hit, face, snapMode, box);
        Optional<SelectionRejection> invalid = validateWorldPoint(snapped, hitLoaded);
        if (invalid.isPresent()) return invalid;
        if (region != null) {
            SelectionRegion previous = region;
            SelectionRegion candidate = region.withFootprint(region.minX(), snapped.x(), region.minZ(), snapped.z(),
                    snapped.y(), layers);
            if (candidate.widthX() > limits.maxDim() || candidate.widthZ() > limits.maxDim()) {
                return reject(SelectionCode.LIMIT_EXCEEDED, snapped, "max-dimension");
            }
            region = candidate;
            state = SelectionState.DRAGGING;
            rebuild(false);
            if (lastRejection != null && lastRejection.reason() == SelectionCode.LIMIT_EXCEEDED) {
                region = previous;
                rebuild(false);
                return Optional.of(lastRejection);
            }
            return Optional.ofNullable(lastRejection);
        }
        SelectionBox previous = box;
        SelectionBox candidate = box.withSecond(snapped);
        if (!boxWithinLimits(candidate)) {
            return reject(SelectionCode.LIMIT_EXCEEDED, snapped, "box-limit");
        }
        box = candidate;
        state = SelectionState.DRAGGING;
        rebuild(false);
        if (lastRejection != null && lastRejection.reason() == SelectionCode.LIMIT_EXCEEDED) {
            box = previous;
            rebuild(false);
            return Optional.of(lastRejection);
        }
        return Optional.ofNullable(lastRejection);
    }

    /** Explicit end of a pointer drag commits one history entry if valid. */
    public Optional<SelectionRejection> finishDrag() {
        if (state != SelectionState.DRAGGING) {
            return Optional.empty();
        }
        state = SelectionState.READY;
        rebuild(false);
        if (lastRejection == null) {
            commitHistory();
            clearDrag();
            return Optional.empty();
        }
        return Optional.of(lastRejection);
    }

    /** Cancel uncommitted drag/pick/handle move; never touches committed history. */
    public void cancelDrag() {
        if (handleDrag && activeHandle != null) {
            restoreBaseline();
            return;
        }
        if (state == SelectionState.PICKING || state == SelectionState.DRAGGING) {
            restoreBaseline();
        }
    }

    public Optional<SelectionRejection> beginHandleDrag(SelectionHandle handle) {
        lastRejection = null;
        if (box == null) {
            return reject(SelectionCode.NO_SELECTION, null, "no-box-for-handle");
        }
        if (handle == null || !SelectionHandles.isHandle(box, handle)) {
            return reject(SelectionCode.INVALID_BOX, handle == null ? null : handle.pos(), "invalid-handle");
        }
        if (lastRejection != null && lastRejection.reason() == SelectionCode.STALE || state == SelectionState.STALE) {
            return reject(SelectionCode.STALE, handle.pos(), "selection-stale");
        }
        saveBaseline();
        activeHandle = handle;
        handleDrag = true;
        state = SelectionState.DRAGGING;
        lastRejection = null;
        return Optional.empty();
    }

    public Optional<SelectionRejection> dragHandleTo(GridPos hit, Face face, boolean hitLoaded, SnapMode snapMode) {
        lastRejection = null;
        if (!handleDrag || activeHandle == null || dragBaselineBox == null) {
            return reject(SelectionCode.NO_SELECTION, hit, "no-handle-drag");
        }
        if (hit == null || snapMode == null || (snapMode == SnapMode.FACE_ADJACENT && face == null)) {
            return reject(SelectionCode.INVALID_BOX, hit, "invalid-handle-hit");
        }
        GridPos snapped = SelectionSnap.apply(hit, face, snapMode, box);
        Optional<SelectionRejection> invalid = validateWorldPoint(snapped, hitLoaded);
        if (invalid.isPresent()) return invalid;
        SelectionBox candidate;
        try {
            candidate = SelectionHandles.drag(dragBaselineBox, activeHandle, snapped);
        } catch (IllegalArgumentException ex) {
            return reject(SelectionCode.INVALID_BOX, snapped, "handle-drag-invalid");
        }
        if (!boxWithinLimits(candidate)) {
            return reject(SelectionCode.LIMIT_EXCEEDED, snapped, "box-limit");
        }
        if (!inHeight(candidate.first().y()) || !inHeight(candidate.second().y())) {
            return reject(SelectionCode.OUT_OF_BOUNDS, snapped, "height-out-of-bounds");
        }
        SelectionBox previous = box;
        box = candidate;
        region = null;
        state = SelectionState.DRAGGING;
        rebuild(false);
        if (lastRejection != null && lastRejection.reason() == SelectionCode.LIMIT_EXCEEDED) {
            box = previous;
            rebuild(false);
            return Optional.of(lastRejection);
        }
        return Optional.ofNullable(lastRejection);
    }

    /** Explicit layer mode/range; EXCLUDE_BOTTOM drops only normalized A.y. */
    public Optional<SelectionRejection> setLayer(LayerSelection next) {
        lastRejection = null;
        if (next == null) {
            return reject(SelectionCode.LAYER_EMPTY, null, "null-layers");
        }
        if (box == null && region == null) {
            layers = next;
            lastRejection = null;
            return Optional.empty();
        }
        LayerSelection previousLayers = layers;
        SelectionRegion previousRegion = region;
        layers = next;
        if (region != null) {
            region = new SelectionRegion(region.minX(), region.maxX(), region.minZ(), region.maxZ(), region.baseY(),
                    next);
        }
        state = SelectionState.READY;
        rebuild(false);
        if (lastRejection != null && lastRejection.reason() == SelectionCode.LIMIT_EXCEEDED) {
            layers = previousLayers;
            region = previousRegion;
            rebuild(false);
            return Optional.of(lastRejection);
        }
        if (lastRejection == null) {
            commitHistory();
            return Optional.empty();
        }
        return Optional.of(lastRejection);
    }

    public Optional<SelectionRejection> setSize(SelectionSize size, SizeAnchor anchor) {
        if (size == null) {
            return reject(SelectionCode.INVALID_BOX, box == null ? null : box.first(), "null-size");
        }
        if (anchor == null) {
            return reject(SelectionCode.INVALID_BOX, box == null ? null : box.first(), "null-anchor");
        }
        return applySize(size.x(), size.y(), size.z(), anchor);
    }

    public Optional<SelectionRejection> setSize(int x, int y, int z, SizeAnchor anchor) {
        return applySize(x, y, z, anchor);
    }

    private Optional<SelectionRejection> applySize(int x, int y, int z, SizeAnchor anchor) {
        lastRejection = null;
        if (box == null) {
            return reject(SelectionCode.NO_SELECTION, null, "no-box-for-size");
        }
        GridPos at = box.first();
        if (anchor == null) {
            return reject(SelectionCode.INVALID_BOX, at, "null-anchor");
        }
        if (x <= 0 || y <= 0 || z <= 0) {
            return reject(SelectionCode.INVALID_BOX, at, "non-positive-size");
        }
        if (x > limits.maxDim() || y > limits.maxDim() || z > limits.maxDim()) {
            return reject(SelectionCode.LIMIT_EXCEEDED, at, "max-dimension");
        }
        long volume = (long) x * (long) y * (long) z;
        if (volume > limits.maxCells()) {
            return reject(SelectionCode.LIMIT_EXCEEDED, at, "max-cells");
        }
        Bounds old = box.normalize();
        int minX = old.min().x();
        int minY = old.min().y();
        int minZ = old.min().z();
        int maxX = minX + old.size().x() - 1;
        int maxY = minY + old.size().y() - 1;
        int maxZ = minZ + old.size().z() - 1;
        long nx;
        long ny;
        long nz;
        switch (anchor) {
            case MIN -> {
                nx = minX;
                ny = minY;
                nz = minZ;
            }
            case MAX -> {
                nx = (long) maxX - x + 1L;
                ny = (long) maxY - y + 1L;
                nz = (long) maxZ - z + 1L;
            }
            case CENTER -> {
                nx = (long) Math.floor((minX + (double) maxX) / 2.0d - x / 2.0d);
                ny = (long) Math.floor((minY + (double) maxY) / 2.0d - y / 2.0d);
                nz = (long) Math.floor((minZ + (double) maxZ) / 2.0d - z / 2.0d);
            }
            default -> throw new IllegalStateException();
        }
        long nmaxX = nx + x - 1L;
        long nmaxY = ny + y - 1L;
        long nmaxZ = nz + z - 1L;
        if (nx < Integer.MIN_VALUE || nz < Integer.MIN_VALUE || nmaxX > Integer.MAX_VALUE
                || nmaxZ > Integer.MAX_VALUE) {
            return reject(SelectionCode.OUT_OF_BOUNDS, at, "horizontal-overflow");
        }
        if (ny < worldMinY || nmaxY > worldMaxY || ny < Integer.MIN_VALUE || nmaxY > Integer.MAX_VALUE) {
            return reject(SelectionCode.OUT_OF_BOUNDS, at, "height-out-of-bounds");
        }
        SelectionBox candidate = new SelectionBox(new GridPos((int) nx, (int) ny, (int) nz),
                new GridPos((int) nmaxX, (int) nmaxY, (int) nmaxZ));
        SelectionBox previous = box;
        box = candidate;
        region = null;
        state = SelectionState.READY;
        rebuild(false);
        if (lastRejection != null && lastRejection.reason() == SelectionCode.LIMIT_EXCEEDED) {
            box = previous;
            rebuild(false);
            return Optional.of(lastRejection);
        }
        if (lastRejection == null) commitHistory();
        return Optional.ofNullable(lastRejection);
    }

    public boolean undo() {
        Optional<SelectionHistory.Entry> restored = history.undo();
        if (restored.isEmpty()) return false;
        applyHistory(restored.get());
        return true;
    }

    public boolean redo() {
        Optional<SelectionHistory.Entry> restored = history.redo();
        if (restored.isEmpty()) return false;
        applyHistory(restored.get());
        return true;
    }

    private void applyHistory(SelectionHistory.Entry entry) {
        clearDrag();
        box = entry.box();
        region = entry.region();
        layers = entry.region() != null ? entry.region().layers() : entry.layers();
        state = SelectionState.READY;
        lastRejection = null;
        rebuild(false);
    }

    /** Switching clears the target tool's old selection/pin/history; other tools' pins are never current. */
    public void switchTool(SelectionTool next) {
        Objects.requireNonNull(next, "next");
        clearDrag();
        tool = next;
        box = null;
        region = null;
        clip = null;
        layers = LayerSelection.ALL;
        state = SelectionState.IDLE;
        lastRejection = null;
        history.reset();
        pins.remove(next);
    }

    public Optional<SelectionRejection> pinCurrent(String pinId, String sourceId, GridPos anchor, SelectionSize size) {
        if (anchor == null || size == null) {
            return reject(SelectionCode.INVALID_BOX, anchor, "explicit-pin-invalid");
        }
        if (box == null && region == null) {
            return reject(SelectionCode.NO_SELECTION, anchor, "no-selection-to-pin");
        }
        if (!inHeight(anchor.y())) {
            return reject(SelectionCode.OUT_OF_BOUNDS, anchor, "pin-height-out-of-bounds");
        }
        if (!limits.accepts(size)) {
            return reject(SelectionCode.LIMIT_EXCEEDED, anchor, "pin-size-limit");
        }
        try {
            pins.put(tool, new SelectionPin(pinId, sourceId, anchor, size, tool));
        } catch (RuntimeException invalid) {
            return reject(SelectionCode.INVALID_BOX, anchor, "explicit-pin-invalid");
        }
        return Optional.empty();
    }

    /** Selection-level confirmation only; returns null (and records rejection) when not confirmable. */
    public SelectionClip confirm() {
        if (box == null && region == null) {
            reject(SelectionCode.NO_SELECTION, null, "no-selection");
            return null;
        }
        if (state == SelectionState.PICKING || state == SelectionState.DRAGGING) {
            reject(SelectionCode.NO_SELECTION, staleAnchor(), "selection-incomplete");
            return null;
        }
        if (state == SelectionState.READY && clip != null && selectionRevision == worldRevision && cornersLoaded()) {
            rebuild(false);
        }
        if (state == SelectionState.STALE || clip == null || clip.stale()) {
            if (lastRejection == null || (lastRejection.reason() != SelectionCode.UNLOADED
                    && lastRejection.reason() != SelectionCode.STALE)) {
                reject(SelectionCode.STALE, staleAnchor(), "selection-stale");
            }
            return null;
        }
        if (clip.empty()) {
            reject(SelectionCode.LAYER_EMPTY, staleAnchor(), "clip-empty");
            return null;
        }
        lastRejection = null;
        return clip;
    }

    /** P094/P107 call only for the Enter binding after routing; non-WORLD/IME/synthetic never reaches confirm. */
    public SelectionClip confirmFromInput(InputEvent event, boolean cameraActive) {
        Optional<SelectionRejection> blocked = SelectInputGate.check(event, cameraActive);
        if (blocked.isPresent()) {
            lastRejection = blocked.get();
            return null;
        }
        return confirm();
    }

    /** UI opened or camera yielded: discard uncommitted drag/pick only, keep committed selection data. */
    public void onUiYield() {
        cancelDrag();
    }

    public void onCameraDeactivated() {
        cancelDrag();
    }
}
