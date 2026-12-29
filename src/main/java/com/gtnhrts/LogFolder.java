package com.gtnhrts;

import java.awt.Desktop;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;

/** The recorder and the footer must resolve the same game-relative directory. */
public final class LogFolder {
    private LogFolder() {}

    static Path path(Path game) {
        return game.resolve("logs").resolve("gtnhrts").toAbsolutePath().normalize();
    }

    public static IntConsumer clicks(Runnable toggle, Runnable open) {
        return button -> {
            if (button == 0 && toggle != null) toggle.run();
            if (button == 1) open.run();
        };
    }

    public static CompletableFuture<Path> open(Path game) {
        return open(game, LogFolder::launch);
    }

    interface Launcher { void open(Path folder) throws Exception; }

    static CompletableFuture<Path> open(Path game, Launcher launcher) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                Path folder = Files.createDirectories(path(game));
                launcher.open(folder);
                return folder;
            } catch (Exception | LinkageError | java.awt.AWTError failure) {
                throw new java.util.concurrent.CompletionException(failure);
            }
        }).orTimeout(10, TimeUnit.SECONDS);
    }

    private static void launch(Path folder) throws Exception {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(folder.toFile());
                return;
            }
        } catch (IOException | RuntimeException | LinkageError | java.awt.AWTError unavailable) {
            // Some Minecraft launchers run AWT in headless mode.
        }
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String program = os.startsWith("windows") ? "explorer.exe" : os.startsWith("mac") ? "open" : "xdg-open";
        Process child = new ProcessBuilder(program, folder.toString()).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        if (!os.startsWith("windows") && (!child.waitFor(5, TimeUnit.SECONDS) || child.exitValue() != 0))
            throw new IOException("Could not open " + folder);
    }
}
