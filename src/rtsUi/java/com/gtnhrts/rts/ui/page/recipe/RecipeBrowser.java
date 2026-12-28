package com.gtnhrts.rts.ui.page.recipe;

import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.List;

/** Read-only client port. A pattern is a registered recipe, not a saved or executable order. */
public interface RecipeBrowser {
    enum Status { BUILDING, AVAILABLE, UNAVAILABLE }

    record Pattern(Recipe recipe, int width, List<Integer> slots) {
        public Pattern { slots = List.copyOf(slots); }
    }

    record Matches(Status status, List<Pattern> patterns, boolean limited) {
        public Matches { patterns = List.copyOf(patterns); }
    }

    record Line(int depth, String text) { }

    static String itemLabel(ItemKey item) {
        return item.itemId() + "@" + (item.meta() == 32767 ? "*" : item.meta());
    }

    /** Called on selection and, only while BUILDING, once per client tick. */
    Matches lookup(String registryId);
    List<Line> tree(Pattern pattern);
    List<Line> preview(Pattern pattern);
    default void reset() { }
}
