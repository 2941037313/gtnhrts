package com.gtnhrts.rts.testkit;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Creates only isolated temporary directory layout for headless tests; never launches MC or Forge. */
public final class McTestKit {
    private McTestKit() {}
    public static Path gameDir(Path tempRoot) throws IOException {
        if (tempRoot == null) throw new NullPointerException("tempRoot");
        Files.createDirectories(tempRoot.resolve("config").resolve("gtnhrts").resolve("r2"));
        Files.createDirectories(tempRoot.resolve("config").resolve("gtnhrts"));
        Files.createDirectories(tempRoot.resolve("logs").resolve("gtnhrts-r2"));
        return tempRoot;
    }
}
