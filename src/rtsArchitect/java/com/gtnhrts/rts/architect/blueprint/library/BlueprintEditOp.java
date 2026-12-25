package com.gtnhrts.rts.architect.blueprint.library;

import java.util.*;

/** Committed edit operation; inverse and re-application are pure data transforms. */
public record BlueprintEditOp(Op op, String assetId, String oldName, String newName, List<String> oldTags,
        List<String> newTags, String oldDescription, String newDescription, int oldVersion, int newVersion) {
    public enum Op { RENAME, TAGS, DESCRIPTION, SWITCH_VERSION }
    public BlueprintEditOp {
        Objects.requireNonNull(op, "op");
        if (assetId == null || assetId.isBlank()) throw new IllegalArgumentException("assetId required");
        oldName = oldName == null ? "" : oldName; newName = newName == null ? "" : newName;
        oldDescription = oldDescription == null ? "" : oldDescription;
        newDescription = newDescription == null ? "" : newDescription;
        oldTags = List.copyOf(Objects.requireNonNull(oldTags, "oldTags"));
        newTags = List.copyOf(Objects.requireNonNull(newTags, "newTags"));
        switch (op) {
            case RENAME -> { if (oldName.isBlank() || newName.isBlank()) throw new IllegalArgumentException("rename names required"); }
            case TAGS -> { }
            case DESCRIPTION -> { }
            case SWITCH_VERSION -> { if (oldVersion < 1 || newVersion < 1 || oldVersion == newVersion) throw new IllegalArgumentException("switch versions invalid"); }
        }
    }
    public static BlueprintEditOp rename(String assetId, String oldName, String newName) {
        return new BlueprintEditOp(Op.RENAME, assetId, oldName, newName, List.of(), List.of(), "", "", 0, 0);
    }
    public static BlueprintEditOp tags(String assetId, List<String> oldTags, List<String> newTags) {
        return new BlueprintEditOp(Op.TAGS, assetId, "", "", oldTags, newTags, "", "", 0, 0);
    }
    public static BlueprintEditOp description(String assetId, String oldDescription, String newDescription) {
        return new BlueprintEditOp(Op.DESCRIPTION, assetId, "", "", List.of(), List.of(), oldDescription, newDescription, 0, 0);
    }
    public static BlueprintEditOp switchVersion(String assetId, int oldVersion, int newVersion) {
        return new BlueprintEditOp(Op.SWITCH_VERSION, assetId, "", "", List.of(), List.of(), "", "", oldVersion, newVersion);
    }
    public BlueprintEditOp inverse() {
        return switch (op) {
            case RENAME -> rename(assetId, newName, oldName);
            case TAGS -> tags(assetId, newTags, oldTags);
            case DESCRIPTION -> description(assetId, newDescription, oldDescription);
            case SWITCH_VERSION -> switchVersion(assetId, newVersion, oldVersion);
        };
    }
}
