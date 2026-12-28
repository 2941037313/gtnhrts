package com.gtnhrts.rts.ui.page.recipe;

import java.util.List;
import java.util.Objects;

/** Read-only P077 favorite projection. Refresh is the only way confirmed items/selection change. */
public final class RecipeFavoritesView {
    public enum LoadState {
        IDLE,
        READY,
        EMPTY,
        UNAVAILABLE
    }

    public record Item(String id, String name, String targetKey, String recipeId, String selectionMode,
            List<String> tags, boolean sourceReadOnly, boolean selected) {
        public Item {
            if (id == null || id.isBlank() || targetKey == null || targetKey.isBlank()) {
                throw new IllegalArgumentException("favorite identity required");
            }
            name = name == null ? "" : name;
            recipeId = recipeId == null ? "" : recipeId;
            selectionMode = selectionMode == null ? "" : selectionMode;
            tags = List.copyOf(Objects.requireNonNull(tags, "tags"));
        }
    }

    public record Snapshot(String revision, List<Item> items, String readbackCode) {
        public Snapshot {
            revision = revision == null ? "" : revision;
            items = List.copyOf(Objects.requireNonNull(items, "items"));
            readbackCode = readbackCode == null ? "" : readbackCode;
        }
    }

    @FunctionalInterface
    public interface ReadPort {
        Snapshot read();
    }

    private final ReadPort port;
    private List<Item> items = List.of();
    private LoadState state = LoadState.IDLE;
    private String revision = "";
    private boolean stale;
    private String errorCode = "";

    public RecipeFavoritesView(ReadPort port) {
        this.port = Objects.requireNonNull(port, "port");
    }

    /** A failed read never clears confirmed items and never reports EMPTY. */
    public LoadState refresh() {
        Snapshot snapshot;
        try {
            snapshot = port.read();
        } catch (RuntimeException failure) {
            snapshot = null;
        }
        if (snapshot == null || !snapshot.readbackCode().isEmpty()) {
            stale = true;
            errorCode = snapshot == null ? "RTS-UI-010" : snapshot.readbackCode();
            if (state != LoadState.IDLE) state = LoadState.UNAVAILABLE;
            return state;
        }
        List<Item> next = snapshot.items();
        revision = snapshot.revision();
        items = next;
        stale = false;
        errorCode = "";
        state = next.isEmpty() ? LoadState.EMPTY : LoadState.READY;
        return state;
    }

    public List<Item> items() {
        return items;
    }

    public LoadState state() {
        return state;
    }

    public String revision() {
        return revision;
    }

    public boolean stale() {
        return stale;
    }

    public String errorCode() {
        return errorCode;
    }

    public List<Item> visibleItems(RecipeViewState view) {
        if (view == null) return items;
        String selected = view.favoriteSelected();
        java.util.ArrayList<Item> out = new java.util.ArrayList<>(items.size());
        for (Item item : items) {
            boolean isSelected = !selected.isEmpty() && selected.equals(item.id());
            out.add(new Item(item.id(), item.name(), item.targetKey(), item.recipeId(), item.selectionMode(),
                    item.tags(), item.sourceReadOnly(), isSelected));
        }
        return List.copyOf(out);
    }
}
