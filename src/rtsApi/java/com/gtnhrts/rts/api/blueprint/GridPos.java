package com.gtnhrts.rts.api.blueprint;

/**
 * Integer grid coordinate shared by blueprints, structures, build plans and wiring.
 * A coordinate is local to a blueprint when it addresses source content, and is an absolute world
 * coordinate when returned by a plan or route.
 */
public record GridPos(int x, int y, int z) {
}
