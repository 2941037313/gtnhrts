package com.gtnhrts.rts.autocore.recipe.favorite;

import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import com.gtnhrts.rts.core.store.CanonicalJson;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Pure import planner. It never mutates inputs or writes anywhere: it validates the bounded R2
 * JSON transfer, checks the outer checksum, resolves each row against live recipe evidence,
 * applies only explicit per-row confirmations, and proposes a new immutable list. Only new
 * favorites are added; existing rows and recipes are never overwritten or executed.
 */
public final class FavoriteImporter {

    private FavoriteImporter() {}

    public static FavoriteImportPlan plan(FavoriteList existing, RecipeCatalog catalog, byte[] data,
            FavoriteImportOptions options, String ownerScope) {
        return plan(existing, catalog, data, options, ownerScope, FavoriteLimits.DEFAULT);
    }

    public static FavoriteImportPlan plan(FavoriteList existing, RecipeCatalog catalog, byte[] data,
            FavoriteImportOptions options, String ownerScope, FavoriteLimits limits) {
        Objects.requireNonNull(existing, "existing");
        Objects.requireNonNull(catalog, "catalog");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(limits, "limits");
        String owner = FavoriteRules.requireOwnerScope(ownerScope);
        if (!existing.isEmpty() && !owner.equals(existing.ownerScope())) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        if (data == null) {
            return wholeFailure(existing, FavoriteMatchStatus.INVALID, FavoriteCodes.INVALID,
                    FavoriteCodes.INVALID_KEY);
        }
        if (data.length > limits.maxBytes()) {
            return wholeFailure(existing, FavoriteMatchStatus.LIMIT_EXCEEDED, FavoriteCodes.LIMIT,
                    FavoriteCodes.LIMIT_KEY);
        }
        if (data.length >= 3 && (data[0] & 0xff) == 0xef && (data[1] & 0xff) == 0xbb
                && (data[2] & 0xff) == 0xbf) {
            return wholeFailure(existing, FavoriteMatchStatus.CORRUPT, FavoriteCodes.CORRUPT,
                    FavoriteCodes.CORRUPT_KEY);
        }
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data)).toString();
        } catch (CharacterCodingException invalid) {
            return wholeFailure(existing, FavoriteMatchStatus.CORRUPT, FavoriteCodes.CORRUPT,
                    FavoriteCodes.CORRUPT_KEY);
        }
        Json parsed;
        try {
            parsed = CanonicalJson.parse(text);
        } catch (RuntimeException invalid) {
            return wholeFailure(existing, FavoriteMatchStatus.CORRUPT, FavoriteCodes.CORRUPT,
                    FavoriteCodes.CORRUPT_KEY);
        }
        if (!(parsed instanceof Json.Obj root)) {
            return wholeFailure(existing, FavoriteMatchStatus.CORRUPT, FavoriteCodes.CORRUPT,
                    FavoriteCodes.CORRUPT_KEY);
        }
        Integer version = FavoriteJson.peekInt(root, "formatVersion");
        if (version != null && version > FavoriteExport.CURRENT_FORMAT_VERSION) {
            return wholeFailure(existing, FavoriteMatchStatus.FORMAT_TOO_NEW, FavoriteCodes.FORMAT_TOO_NEW,
                    FavoriteCodes.TOO_NEW_KEY);
        }
        if (version == null) {
            return wholeFailure(existing, FavoriteMatchStatus.CORRUPT, FavoriteCodes.CORRUPT,
                    FavoriteCodes.CORRUPT_KEY);
        }
        if (version < 1) {
            return wholeFailure(existing, FavoriteMatchStatus.FORMAT_UNSUPPORTED,
                    FavoriteCodes.FORMAT_UNSUPPORTED, FavoriteCodes.UNSUPPORTED_FORMAT_KEY);
        }
        if (version != FavoriteExport.CURRENT_FORMAT_VERSION) {
            return wholeFailure(existing, FavoriteMatchStatus.FORMAT_UNSUPPORTED,
                    FavoriteCodes.FORMAT_UNSUPPORTED, FavoriteCodes.UNSUPPORTED_FORMAT_KEY);
        }
        String generator;
        Json.Arr entryArray;
        String checksum;
        try {
            FavoriteJson.exact(parsed, "$", "formatVersion", "generator", "entries", "checksum");
            generator = FavoriteJson.asString(FavoriteJson.required(root, "generator", "$"),
                    "$.generator");
            entryArray = FavoriteJson.asArray(FavoriteJson.required(root, "entries", "$"),
                    "$.entries");
            checksum = FavoriteJson.asString(FavoriteJson.required(root, "checksum", "$"),
                    "$.checksum");
        } catch (FavoriteJson.DecodeFailure invalid) {
            return wholeFailure(existing, FavoriteMatchStatus.CORRUPT, FavoriteCodes.CORRUPT,
                    FavoriteCodes.CORRUPT_KEY);
        }
        if (!FavoriteExport.GENERATOR.equals(generator)) {
            return wholeFailure(existing, FavoriteMatchStatus.FORMAT_UNSUPPORTED,
                    FavoriteCodes.FORMAT_UNSUPPORTED, FavoriteCodes.UNSUPPORTED_FORMAT_KEY);
        }
        if (entryArray.items().size() > limits.maxEntries()) {
            return wholeFailure(existing, FavoriteMatchStatus.LIMIT_EXCEEDED, FavoriteCodes.LIMIT,
                    FavoriteCodes.LIMIT_KEY);
        }
        Json.Obj unsigned = FavoriteJson.object(
                "formatVersion", FavoriteJson.required(root, "formatVersion", "$"),
                "generator", FavoriteJson.str(generator),
                "entries", entryArray);
        String actualChecksum = FavoriteJson.sha256Prefixed(CanonicalJson.bytes(unsigned));
        if (!actualChecksum.equals(checksum)) {
            return wholeFailure(existing, FavoriteMatchStatus.CORRUPT, FavoriteCodes.CORRUPT,
                    FavoriteCodes.CORRUPT_KEY);
        }

        FavoriteMatcher.Index recipeIndex = FavoriteMatcher.index(catalog);
        List<FavoriteEntry> working = new ArrayList<>(existing.entries());
        List<FavoriteEntry> additions = new ArrayList<>();
        Set<String> usedIds = new HashSet<>();
        Set<String> usedNames = new HashSet<>();
        Map<String, FavoriteEntry> bySemantic = new HashMap<>();
        for (FavoriteEntry entry : working) {
            usedIds.add(entry.id());
            usedNames.add(entry.name());
            bySemantic.put(entry.semanticSignature(), entry);
        }
        List<FavoriteImportItem> items = new ArrayList<>();
        List<FavoriteDiff> allDiffs = new ArrayList<>();
        int accepted = 0;
        int rebound = 0;
        int needsRepair = 0;
        int skipped = 0;
        int rejected = 0;

        for (int sourceIndex = 0; sourceIndex < entryArray.items().size(); sourceIndex++) {
            Json rawEntry = entryArray.items().get(sourceIndex);
            String path = "$.entries[" + sourceIndex + "]";
            String rawName = rawName(rawEntry);
            FavoriteEntry exported;
            try {
                Json.Obj entryObject = FavoriteJson.asObject(rawEntry, path);
                Integer entryVersion = FavoriteJson.peekInt(entryObject, "formatVersion");
                if (entryVersion != null && entryVersion > FavoriteEntry.CURRENT_FORMAT_VERSION) {
                    rejected++;
                    items.add(rejectedItem(sourceIndex, rawName, FavoriteMatchStatus.FORMAT_TOO_NEW));
                    continue;
                }
                if (entryVersion != null && entryVersion < FavoriteEntry.CURRENT_FORMAT_VERSION) {
                    rejected++;
                    items.add(rejectedItem(sourceIndex, rawName,
                            FavoriteMatchStatus.FORMAT_UNSUPPORTED));
                    continue;
                }
                exported = FavoriteJson.decodeEntry(rawEntry, path);
            } catch (FavoriteJson.TooNewException tooNew) {
                rejected++;
                items.add(rejectedItem(sourceIndex, rawName, FavoriteMatchStatus.FORMAT_TOO_NEW));
                continue;
            } catch (FavoriteJson.DecodeFailure invalid) {
                rejected++;
                items.add(rejectedItem(sourceIndex, rawName, FavoriteMatchStatus.CORRUPT));
                continue;
            } catch (FavoriteException invalid) {
                rejected++;
                FavoriteMatchStatus status = FavoriteCodes.FORMAT_TOO_NEW.equals(invalid.code())
                        ? FavoriteMatchStatus.FORMAT_TOO_NEW
                        : FavoriteCodes.FORMAT_UNSUPPORTED.equals(invalid.code())
                                ? FavoriteMatchStatus.FORMAT_UNSUPPORTED
                                : FavoriteCodes.INVALID.equals(invalid.code())
                                        ? FavoriteMatchStatus.INVALID
                                        : FavoriteMatchStatus.CORRUPT;
                items.add(rejectedItem(sourceIndex, rawName, status));
                continue;
            } catch (RuntimeException invalid) {
                rejected++;
                items.add(rejectedItem(sourceIndex, rawName, FavoriteMatchStatus.CORRUPT));
                continue;
            }
            if (!FavoriteRules.EXPORT_OWNER.equals(exported.ownerScope())) {
                rejected++;
                items.add(rejectedItem(sourceIndex, rawName, FavoriteMatchStatus.CORRUPT));
                continue;
            }
            try {
                FavoriteRules.requireWithinLimits(exported, limits);
            } catch (FavoriteException limit) {
                rejected++;
                items.add(rejectedItem(sourceIndex, rawName, FavoriteMatchStatus.LIMIT_EXCEEDED));
                continue;
            }

            FavoriteMatcher.Resolution resolution = recipeIndex.resolve(exported.selection(), sourceIndex);
            FavoriteMatchStatus status = resolution.status();
            if (status == FavoriteMatchStatus.INVALID) {
                rejected++;
                items.add(rejectedItem(sourceIndex, exported.name(), FavoriteMatchStatus.INVALID));
                continue;
            }
            if (status == FavoriteMatchStatus.RECIPE_UNAVAILABLE || status == FavoriteMatchStatus.MULTIPLE_CANDIDATES
                    || (status == FavoriteMatchStatus.FIELD_CHANGED
                            && !options.confirmsFieldChange(sourceIndex))
                    || (status == FavoriteMatchStatus.EQUIVALENT_REBIND
                            && !options.confirmsRebind(sourceIndex))) {
                needsRepair++;
                List<FavoriteAction> actions = status == FavoriteMatchStatus.EQUIVALENT_REBIND
                        ? List.of(FavoriteAction.CONFIRM_REBIND, FavoriteAction.SKIP)
                        : status == FavoriteMatchStatus.FIELD_CHANGED
                                ? List.of(FavoriteAction.CONFIRM_FIELD_CHANGE, FavoriteAction.REPAIR,
                                        FavoriteAction.SKIP)
                                : List.of(FavoriteAction.REPAIR, FavoriteAction.SKIP);
                FavoriteImportItem item = new FavoriteImportItem(sourceIndex, exported.name(), status,
                        resolution.diff(), resolution.resolvedRecipe(), actions, false, null, null,
                        resolution.candidateRecipeIds());
                items.add(item);
                allDiffs.addAll(item.diff());
                continue;
            }
            Recipe liveRecipe = resolution.resolvedRecipe();
            if (liveRecipe == null) {
                rejected++;
                items.add(rejectedItem(sourceIndex, exported.name(), FavoriteMatchStatus.CORRUPT));
                continue;
            }
            FavoriteEntry candidate;
            try {
                RecipeSelectionSnapshot liveSelection = new RecipeSelectionSnapshot(liveRecipe,
                        exported.selection().branchId());
                candidate = FavoriteEntry.create(exported.id(), exported.name(), exported.targetKey(),
                        liveSelection, exported.selectionMode(), exported.tags(), owner);
            } catch (RuntimeException invalid) {
                rejected++;
                items.add(rejectedItem(sourceIndex, exported.name(), FavoriteMatchStatus.CORRUPT));
                continue;
            }
            FavoriteEntry duplicate = bySemantic.get(candidate.semanticSignature());
            if (duplicate != null) {
                FavoriteMatchStatus duplicateStatus = duplicate.name().equals(candidate.name())
                        ? FavoriteMatchStatus.EXACT
                        : FavoriteMatchStatus.NAME_ONLY;
                skipped++;
                List<FavoriteDiff> rowDiff = duplicateStatus == FavoriteMatchStatus.NAME_ONLY
                        ? List.of(new FavoriteDiff(sourceIndex, "name", duplicate.name(), candidate.name()))
                        : resolution.diff();
                FavoriteImportItem item = new FavoriteImportItem(sourceIndex, exported.name(),
                        duplicateStatus, rowDiff, liveRecipe, List.of(FavoriteAction.SKIP,
                                FavoriteAction.DEDUPLICATE), false, null, null, List.of());
                items.add(item);
                allDiffs.addAll(item.diff());
                continue;
            }

            String assignedId = candidate.id();
            String assignedName = candidate.name();
            boolean idConflict = usedIds.contains(assignedId);
            boolean nameConflict = usedNames.contains(assignedName);
            FavoriteMatchStatus finalStatus;
            if (status == FavoriteMatchStatus.FIELD_CHANGED) {
                finalStatus = FavoriteMatchStatus.FIELD_CHANGED;
            } else if (status == FavoriteMatchStatus.EQUIVALENT_REBIND) {
                finalStatus = FavoriteMatchStatus.EQUIVALENT_REBIND;
            } else if (nameConflict) {
                finalStatus = FavoriteMatchStatus.SAME_NAME_CONFLICT;
            } else if (idConflict) {
                finalStatus = FavoriteMatchStatus.SAME_ID_CONFLICT;
            } else {
                finalStatus = FavoriteMatchStatus.NEW;
            }
            if (idConflict) {
                assignedId = FavoriteNaming.uniqueId(candidate.id(), usedIds, limits.maxIdLength());
            }
            if (nameConflict) {
                assignedName = FavoriteNaming.uniqueName(candidate.name(), usedNames,
                        limits.maxNameLength());
            }
            FavoriteEntry finalEntry = candidate;
            if (!assignedId.equals(candidate.id())) {
                finalEntry = finalEntry.withId(assignedId);
            }
            if (!assignedName.equals(candidate.name())) {
                finalEntry = finalEntry.withName(assignedName);
            }
            List<FavoriteAction> actions = new ArrayList<>();
            actions.add(FavoriteAction.IMPORT);
            if (finalStatus == FavoriteMatchStatus.EQUIVALENT_REBIND) {
                actions.add(FavoriteAction.CONFIRM_REBIND);
            } else if (finalStatus == FavoriteMatchStatus.FIELD_CHANGED) {
                actions.add(FavoriteAction.CONFIRM_FIELD_CHANGE);
            }
            if (idConflict || nameConflict) {
                actions.add(FavoriteAction.KEEP_BOTH);
                actions.add(FavoriteAction.RENAME);
            }
            working.add(finalEntry);
            additions.add(finalEntry);
            usedIds.add(assignedId);
            usedNames.add(assignedName);
            bySemantic.put(finalEntry.semanticSignature(), finalEntry);
            accepted++;
            if (finalStatus == FavoriteMatchStatus.EQUIVALENT_REBIND) {
                rebound++;
            }
            FavoriteImportItem item = new FavoriteImportItem(sourceIndex, exported.name(), finalStatus,
                    resolution.diff(), liveRecipe, actions, true, assignedId, assignedName,
                    resolution.candidateRecipeIds());
            items.add(item);
            allDiffs.addAll(item.diff());
        }

        FavoriteList after = additions.isEmpty() ? existing : existing.withEntries(working);
        FavoriteImportReport report = new FavoriteImportReport(accepted, rebound, needsRepair, skipped,
                rejected, allDiffs, items, "", "");
        return new FavoriteImportPlan(existing, after, report);
    }

    private static FavoriteImportPlan wholeFailure(FavoriteList existing, FavoriteMatchStatus status,
            String code, String messageKey) {
        FavoriteImportItem item = new FavoriteImportItem(-1, "", status, List.of(), null,
                List.of(FavoriteAction.SKIP), false, null, null, List.of());
        FavoriteImportReport report = new FavoriteImportReport(0, 0, 0, 0, 1, List.of(),
                List.of(item), code, messageKey);
        return new FavoriteImportPlan(existing, existing, report);
    }

    /** A whole-import rejection report with no proposed changes, for callers that rejected at the file boundary. */
    public static FavoriteImportPlan reject(FavoriteList existing, FavoriteMatchStatus status) {
        Objects.requireNonNull(existing, "existing");
        Objects.requireNonNull(status, "status");
        return switch (status) {
            case LIMIT_EXCEEDED -> wholeFailure(existing, status, FavoriteCodes.LIMIT,
                    FavoriteCodes.LIMIT_KEY);
            case FORMAT_TOO_NEW -> wholeFailure(existing, status, FavoriteCodes.FORMAT_TOO_NEW,
                    FavoriteCodes.TOO_NEW_KEY);
            case FORMAT_UNSUPPORTED -> wholeFailure(existing, status,
                    FavoriteCodes.FORMAT_UNSUPPORTED, FavoriteCodes.UNSUPPORTED_FORMAT_KEY);
            case INVALID -> wholeFailure(existing, status, FavoriteCodes.INVALID,
                    FavoriteCodes.INVALID_KEY);
            default -> wholeFailure(existing, FavoriteMatchStatus.CORRUPT, FavoriteCodes.CORRUPT,
                    FavoriteCodes.CORRUPT_KEY);
        };
    }

    private static FavoriteImportItem rejectedItem(int index, String name, FavoriteMatchStatus status) {
        return new FavoriteImportItem(index, name == null ? "" : name, status, List.of(), null,
                List.of(FavoriteAction.SKIP), false, null, null, List.of());
    }

    private static String rawName(Json raw) {
        if (raw instanceof Json.Obj object && object.fields().get("name") instanceof Json.Str string) {
            return FavoriteRules.safeText(string.value(), 64);
        }
        return "";
    }

}
