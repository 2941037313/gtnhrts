package com.rtsforeman.legacy.production.execution.actions;

import com.rtsforeman.legacy.world.BlockPos3;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

/** LP 不提供撤单确认。先记账再发送，只有背包和目标格同时确认到货才冲销。 */
final class RequestTableOrders {
    private final Path directory;

    RequestTableOrders(Path base, String world, UUID player) {
        this.directory = base.resolve(id(world + "/" + player));
    }

    private static String id(String text) {
        return UUID.nameUUIDFromBytes(text.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private Path path(String key) {
        return directory.resolve(id(key) + ".order");
    }

    record Order(BlockPos3 table, int quantity) {
        String encode(String item) {
            return table.x + " " + table.y + " " + table.z + " " + quantity + "\n" + item;
        }
    }

    Order read(String item) throws IOException {
        String data;
        try {
            data = Files.readString(path(item));
        } catch (NoSuchFileException absent) {
            return null;
        }
        String[] parts = data.split("\n", 2);
        String[] fields = parts[0].split(" ");
        if (parts.length == 2 && parts[1].equals(item) && fields.length == 4) {
            try {
                int count = Integer.parseInt(fields[3]);
                if (count > 0) return new Order(new BlockPos3(Integer.parseInt(fields[0]),
                        Integer.parseInt(fields[1]), Integer.parseInt(fields[2])), count);
            } catch (NumberFormatException ignored) {}
        }
        throw new IOException("Invalid LP order: " + path(item));
    }

    void submit(String item, BlockPos3 table, int count) throws IOException {
        if (count <= 0) throw new IllegalArgumentException("Empty LP order");
        Files.createDirectories(directory);
        Files.writeString(path(item), new Order(table, count).encode(item), StandardOpenOption.CREATE_NEW);
    }

    void credit(String item, BlockPos3 table, int quantity) throws IOException {
        Order current = read(item);
        if (current == null || !current.table.equals(table) || quantity <= 0 || quantity > current.quantity) {
            throw new IOException("LP order changed: " + path(item));
        }
        if (quantity == current.quantity) {
            Files.delete(path(item));
            return;
        }
        Path tmp = Files.createTempFile(directory, "lp-", ".tmp");
        try {
            Files.writeString(tmp, new Order(table, current.quantity - quantity).encode(item));
            Files.move(tmp, path(item), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
