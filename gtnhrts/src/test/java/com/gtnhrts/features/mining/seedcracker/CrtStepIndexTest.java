package com.gtnhrts.features.mining.seedcracker;

import java.util.BitSet;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CrtStepIndexTest {
    @Test void indexedHitsMatchLinearScanIncludingWrapAndShortLastBlock() {
        for (int bound : new int[] {37, 567}) {
            long stride = 8L * bound * 0x5DEECE66DL;
            CrtStepIndex index = new CrtStepIndex(bound, (int) stride);
            for (int first : new int[] {0, 1, 123456789, Integer.MAX_VALUE,
                    (int) (-stride & Integer.MAX_VALUE)}) {
                for (int count : new int[] {1, 127, CrtStepIndex.SIZE}) {
                    BitSet[] expected = new BitSet[bound];
                    for (int r = 0; r < bound; r++) expected[r] = new BitSet();
                    for (int k = 0; k < count; k++) {
                        int bits = (int) ((first + k * stride) & Integer.MAX_VALUE);
                        expected[bits % bound].set(k);
                    }
                    for (int r = 0; r < bound; r++) {
                        BitSet actual = new BitSet();
                        index.forEachHit(first, r, count, k -> {
                            assertFalse(actual.get(k), "重复候选");
                            actual.set(k);
                        });
                        assertEquals(expected[r], actual);
                    }
                }
            }
        }
    }
}
