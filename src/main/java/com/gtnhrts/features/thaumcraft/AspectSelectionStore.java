package com.gtnhrts.features.thaumcraft;

import com.gtnhrts.production.recipe.ItemKey;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

/** 按原始存档目录名或服务器地址和玩家 UUID 隔离。维度间共享选择，但不共享库存。 */
final class AspectSelectionStore {
    private final Path file;
    private Map<String, Set<ItemKey>> selected = Map.of();

    AspectSelectionStore(Path directory, String world, UUID player) throws IOException {
        if (world == null || world.isBlank() || player == null) throw new IllegalArgumentException("Missing scope");
        UUID scope = UUID.nameUUIDFromBytes(world.getBytes(StandardCharsets.UTF_8));
        file = directory.resolve(scope + "_" + player + ".properties");
        if (Files.notExists(file)) return;
        Properties saved = new Properties();
        try (Reader in = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            saved.load(in);
        } catch (IllegalArgumentException malformed) {
            throw new IOException("Invalid aspect selection file", malformed);
        }
        Map<String, Set<ItemKey>> entries = new HashMap<>();
        for (String id : saved.stringPropertyNames()) {
            int split = id.indexOf('|');
            if (split < 1) continue;
            String tag = id.substring(0, split);
            String canonical = id.substring(split + 1);
            ItemKey key = ItemKey.fromCanonicalKey(canonical);
            // fromCanonicalKey 对坏 meta 会退到 0，这里不能把坏授权解释成另一种物品。
            if (!concrete(key) || !key.canonicalKey().equals(canonical)) continue;
            entries.computeIfAbsent(tag, ignored -> new LinkedHashSet<>())
                    .add(ItemKey.of(key.registryId, key.meta, saved.getProperty(id)));
        }
        entries.replaceAll((tag, keys) -> Set.copyOf(keys));
        selected = Map.copyOf(entries);
    }

    static boolean concrete(ItemKey key) {
        return key != null && !key.isFluid() && !key.isSmelteryFluid() && !key.registryId.isBlank()
                && key.meta >= 0 && key.meta != ItemKey.WILDCARD_META && key.registryId.indexOf('#') < 0;
    }

    Map<String, Set<ItemKey>> selections() { return selected; }

    boolean contains(String tag, ItemKey key) {
        return tag != null && key != null && selected.getOrDefault(tag, Set.of()).contains(key);
    }

    boolean set(String tag, ItemKey key, boolean checked) throws IOException {
        if (tag == null || tag.isBlank() || tag.contains("|") || !concrete(key)) return false;
        if (contains(tag, key) == checked) return true;
        Map<String, Set<ItemKey>> next = new HashMap<>(selected);
        Set<ItemKey> row = new LinkedHashSet<>(next.getOrDefault(tag, Set.of()));
        if (checked) row.add(key);
        else row.remove(key);
        if (row.isEmpty()) next.remove(tag);
        else next.put(tag, Set.copyOf(row));
        Properties out = new Properties();
        next.forEach((aspect, keys) -> keys.forEach(item ->
                out.setProperty(aspect + "|" + item.canonicalKey(), item.displayName)));
        Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(file.getParent(), "aspect-", ".tmp");
        try {
            try (Writer writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                out.store(writer, "TC4 aspect materials");
            }
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
        selected = Map.copyOf(next);
        return true;
    }
}
