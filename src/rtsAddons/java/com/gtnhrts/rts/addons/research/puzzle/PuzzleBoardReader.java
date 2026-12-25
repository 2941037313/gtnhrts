package com.gtnhrts.rts.addons.research.puzzle;

import java.util.Optional;

/**
 * P107/P147 adapter port: return only the explicitly visible supported puzzle board, never hidden
 * cells/memory/files. Empty means closed, unsupported layout/version or not a puzzle screen.
 */
@FunctionalInterface
public interface PuzzleBoardReader {
    Optional<PuzzleReadback> readCurrentBoard();
}
