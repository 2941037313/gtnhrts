package com.gtnhrts.rts.automation.recipe.favorite;

import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteCodes;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteException;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteExportPreview;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteLimits;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Objects;

/**
 * Explicit user-selected file exchange. Reads are bounded before allocation and writes only the
 * already-previewed bytes to a caller-supplied path via same-directory temporary + atomic move
 * (plain replace only where a filesystem lacks atomic move). No network, no default data-root
 * path, no automatic upload and no implicit directory creation.
 */
public final class FavoriteFileExchange {

    public byte[] readImportFile(Path path) {
        return readImportFile(path, FavoriteLimits.DEFAULT);
    }

    public byte[] readImportFile(Path path, FavoriteLimits limits) {
        Objects.requireNonNull(limits, "limits");
        Path source = normalize(path);
        try {
            if (!Files.exists(source, LinkOption.NOFOLLOW_LINKS)) {
                throw new FavoriteException(FavoriteCodes.NOT_FOUND, FavoriteCodes.NOT_FOUND_KEY);
            }
            if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
                throw new FavoriteException(FavoriteCodes.IO, FavoriteCodes.IO_KEY);
            }
            if (Files.size(source) > limits.maxBytes()) {
                throw new FavoriteException(FavoriteCodes.LIMIT, FavoriteCodes.LIMIT_KEY);
            }
            try (InputStream input = Files.newInputStream(source, StandardOpenOption.READ)) {
                byte[] data = input.readNBytes(limits.maxBytes() + 1);
                if (data.length > limits.maxBytes()) {
                    throw new FavoriteException(FavoriteCodes.LIMIT, FavoriteCodes.LIMIT_KEY);
                }
                return data;
            }
        } catch (FavoriteException failure) {
            throw failure;
        } catch (IOException | SecurityException failure) {
            throw new FavoriteException(FavoriteCodes.IO, FavoriteCodes.IO_KEY);
        }
    }

    public void writeExportFile(Path path, FavoriteExportPreview preview) {
        writeExportFile(path, preview, FavoriteLimits.DEFAULT);
    }

    public void writeExportFile(Path path, FavoriteExportPreview preview, FavoriteLimits limits) {
        Objects.requireNonNull(preview, "preview");
        Objects.requireNonNull(limits, "limits");
        Path target = normalize(path);
        byte[] bytes = preview.bytes();
        if (bytes.length > limits.maxBytes()) {
            throw new FavoriteException(FavoriteCodes.LIMIT, FavoriteCodes.LIMIT_KEY);
        }
        Path parent = target.getParent();
        if (parent == null || !Files.isDirectory(parent)) {
            throw new FavoriteException(FavoriteCodes.IO, FavoriteCodes.IO_KEY);
        }
        try {
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                throw new FavoriteException(FavoriteCodes.IO, FavoriteCodes.IO_KEY);
            }
        } catch (SecurityException failure) {
            throw new FavoriteException(FavoriteCodes.IO, FavoriteCodes.IO_KEY);
        }
        Path temporary = parent.resolve("." + target.getFileName() + ".tmp-"
                + ProcessHandle.current().pid() + "-" + System.nanoTime());
        boolean moved = false;
        try {
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } catch (FavoriteException failure) {
            throw failure;
        } catch (IOException | SecurityException failure) {
            throw new FavoriteException(FavoriteCodes.IO, FavoriteCodes.IO_KEY);
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException | SecurityException ignored) {
                }
            }
        }
    }

    private static Path normalize(Path path) {
        Objects.requireNonNull(path, "path");
        Path normalized = path.toAbsolutePath().normalize();
        if (normalized.getFileName() == null) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        return normalized;
    }
}
