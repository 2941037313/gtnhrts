package com.gtnhrts.rts.api.blueprint;

/**
 * Blueprint format boundary. Decoding is read-only over the supplied bytes and must classify
 * unsupported, corrupt, too-new and over-limit input through issues or {@code RTS-BLD-*} codes
 * without modifying source files or trusting embedded material lists.
 */
public interface BlueprintCodec {

    Blueprint decode(byte[] bytes, String fileName, BlueprintLimits limits);

    byte[] encode(Blueprint blueprint, BlueprintFormat target);
}
