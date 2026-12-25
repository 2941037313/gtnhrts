package com.gtnhrts.rts.architect.blueprint.library;

import java.util.*;

/** Bounded undo/redo stacks; top is the last element. Overflow drops the oldest undo and reports it. */
public record EditHistory(List<BlueprintEditOp> undoStack, List<BlueprintEditOp> redoStack) {
    public EditHistory {
        undoStack = List.copyOf(Objects.requireNonNull(undoStack, "undoStack"));
        redoStack = List.copyOf(Objects.requireNonNull(redoStack, "redoStack"));
        if (undoStack.size() > BlueprintLibraryLimits.MAX_UNDO_DEPTH || redoStack.size() > BlueprintLibraryLimits.MAX_UNDO_DEPTH)
            throw new IllegalArgumentException("history depth exceeds maximum");
    }
    public static EditHistory none() { return new EditHistory(List.of(), List.of()); }
    public boolean empty() { return undoStack.isEmpty() && redoStack.isEmpty(); }
    public boolean canUndo() { return !undoStack.isEmpty(); }
    public boolean canRedo() { return !redoStack.isEmpty(); }
    public Optional<BlueprintEditOp> nextUndo() { return undoStack.isEmpty() ? Optional.empty() : Optional.of(undoStack.get(undoStack.size() - 1)); }
    public Optional<BlueprintEditOp> nextRedo() { return redoStack.isEmpty() ? Optional.empty() : Optional.of(redoStack.get(redoStack.size() - 1)); }
    public record Pushed(EditHistory history, boolean droppedOldest) { }
    public Pushed push(BlueprintEditOp operation) {
        Objects.requireNonNull(operation, "operation");
        ArrayList<BlueprintEditOp> undo = new ArrayList<>(undoStack);
        undo.add(operation);
        boolean dropped = false;
        while (undo.size() > BlueprintLibraryLimits.MAX_UNDO_DEPTH) { undo.remove(0); dropped = true; }
        return new Pushed(new EditHistory(undo, List.of()), dropped);
    }
    public record Step(BlueprintEditOp operation, EditHistory history) { }
    public Optional<Step> undo() {
        if (undoStack.isEmpty()) return Optional.empty();
        ArrayList<BlueprintEditOp> undo = new ArrayList<>(undoStack);
        BlueprintEditOp op = undo.remove(undo.size() - 1);
        ArrayList<BlueprintEditOp> redo = new ArrayList<>(redoStack);
        redo.add(op);
        while (redo.size() > BlueprintLibraryLimits.MAX_UNDO_DEPTH) redo.remove(0);
        return Optional.of(new Step(op, new EditHistory(undo, redo)));
    }
    public Optional<Step> redo() {
        if (redoStack.isEmpty()) return Optional.empty();
        ArrayList<BlueprintEditOp> redo = new ArrayList<>(redoStack);
        BlueprintEditOp op = redo.remove(redo.size() - 1);
        ArrayList<BlueprintEditOp> undo = new ArrayList<>(undoStack);
        undo.add(op);
        while (undo.size() > BlueprintLibraryLimits.MAX_UNDO_DEPTH) undo.remove(0);
        return Optional.of(new Step(op, new EditHistory(undo, redo)));
    }
}
