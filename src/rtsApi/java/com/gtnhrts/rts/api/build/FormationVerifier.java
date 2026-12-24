package com.gtnhrts.rts.api.build;

/**
 * Read-only formation acceptance boundary. {@code FORMED} may only be returned from
 * actual controller/StructureLib/world read-back; finishing placement is not evidence.
 */
public interface FormationVerifier {

    FormationResult verify(StructureSpec spec, BuildSite site, int copyIndex, BuildWorldView view);
}
