package com.gtnhrts.production.recipe;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SuccessfulRecipeRoutesTest {
    @Test
    void routesSurviveReloadAndStayInTheirWorld(@TempDir Path tmp) {
        ItemKey board = ItemKey.of("test:board", 0);
        ItemKey plate = ItemKey.of("test:plate", 0);
        File base = tmp.resolve("base.json").toFile();
        File other = tmp.resolve("other.json").toFile();
        SuccessfulRecipeRoutes routes = new SuccessfulRecipeRoutes();
        routes.useWorld(base);
        Map<String, String> chain = Map.of(board.canonicalKey(), "assemble", plate.canonicalKey(), "press");
        routes.remember(board, chain);
        routes.remember(board, Map.of(board.canonicalKey(), "assemble"));

        SuccessfulRecipeRoutes reloaded = new SuccessfulRecipeRoutes();
        reloaded.useWorld(base);
        assertEquals(chain, reloaded.get(board));
        reloaded.remember(board, Map.of(board.canonicalKey(), "assemble", plate.canonicalKey(), ""));
        assertEquals(Map.of(board.canonicalKey(), "assemble"), reloaded.get(board));
        reloaded.useWorld(other);
        assertTrue(reloaded.get(board).isEmpty());
        reloaded.useWorld(base);
        Map<String, String> changed = Map.of(board.canonicalKey(), "craft");
        reloaded.remember(board, changed);
        assertEquals(changed, reloaded.get(board));
        reloaded.forget(board);
        routes.useWorld(null);
        routes.useWorld(base);
        assertTrue(routes.get(board).isEmpty());
    }
}
