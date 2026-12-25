package com.gtnhrts.rts.architect.build.place;

/** Any stable terminal receipt is delivered here once; this interface never mutates the plan. */
@FunctionalInterface
public interface PlacementReceiptSink { void accept(PlacementReceipt receipt); }
