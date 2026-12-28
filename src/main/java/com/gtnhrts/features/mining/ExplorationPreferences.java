package com.gtnhrts.features.mining;

import com.gtnhrts.features.mining.ExplorationIndex.Filter;
import com.gtnhrts.features.mining.ExplorationIndex.Source;
import com.gtnhrts.features.mining.seedcracker.LootGame;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureType;

import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;

/** Client display preferences only. Never persist coordinates, seeds, navigation or unconfirmed edits. */
public record ExplorationPreferences(String tab, String veins, String oil, int chunks, String structures,
                                     String biomes, int radius, Filter structureFilter, Filter biomeFilter) {
    public static final String COORDINATES = "coordinates";
    public static final String SURFACE_OIL = "surfaceOil";
    public static final List<String> TABS = List.of("veins", "oil", COORDINATES, SURFACE_OIL,
            "structures", "biomes", "cracker", "esp");
    public static final ExplorationPreferences DEFAULT = new ExplorationPreferences(
            "veins", "", "", 24, "", "", 2048, Filter.ALL, Filter.ALL);

    static ExplorationPreferences read(Properties p) {
        String tab = p.getProperty("search.tab", DEFAULT.tab);
        if (!TABS.contains(tab)) tab = DEFAULT.tab;
        int chunks = number(p, "search.chunks", DEFAULT.chunks);
        int radius = number(p, "search.radius", DEFAULT.radius);
        Set<String> valid = new HashSet<>(Set.of(ExplorationIndex.SPAWNER, ExplorationIndex.ENCHANT, "scattered"));
        for (var type : StructureType.values()) valid.add(type.name());
        for (var game : LootGame.values()) valid.add(game.filterKey());
        Set<String> types = new HashSet<>();
        for (String type : p.getProperty("search.types", "").split(",")) if (valid.contains(type)) types.add(type);
        Source biome = source(p, "search.biomeSource");
        if (biome == Source.MANUAL || biome == Source.BIOME_MATCH) biome = Source.ALL;
        return new ExplorationPreferences(tab, query(p, "veins", 32), query(p, "oil", 32),
                chunks >= 8 && chunks <= 64 ? chunks : DEFAULT.chunks,
                query(p, "structures", 48), query(p, "biomes", 48),
                switch (radius) { case 512, 1024, 2048, 4096, 8192 -> radius; default -> DEFAULT.radius; },
                new Filter(types, source(p, "search.structureSource")), new Filter(Set.of(), biome));
    }

    void store(Properties p) {
        p.setProperty("search.tab", tab);
        p.setProperty("search.veins", veins);
        p.setProperty("search.oil", oil);
        p.setProperty("search.chunks", Integer.toString(chunks));
        p.setProperty("search.structures", structures);
        p.setProperty("search.biomes", biomes);
        p.setProperty("search.radius", Integer.toString(radius));
        p.setProperty("search.types", String.join(",", new TreeSet<>(structureFilter.types())));
        p.setProperty("search.structureSource", structureFilter.source().name());
        p.setProperty("search.biomeSource", biomeFilter.source().name());
    }

    private static String query(Properties p, String key, int max) {
        String value = p.getProperty("search." + key, "");
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static Source source(Properties p, String key) {
        try { return Source.valueOf(p.getProperty(key, "ALL")); }
        catch (IllegalArgumentException ignored) { return Source.ALL; }
    }

    private static int number(Properties p, String key, int fallback) {
        try { return Integer.parseInt(p.getProperty(key, "")); }
        catch (NumberFormatException ignored) { return fallback; }
    }
}
