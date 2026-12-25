/**
 * P100 read-only Matter Manipulator state adapter.
 *
 * <p>This package only reads held-item/chat/tooltip facts, an explicit read-only copy of
 * whitelisted NBT keys, the P029 world snapshot and a player position. It never writes NBT,
 * inventories or the world, never invokes Matter Manipulator internals/network packets, never
 * simulates right clicks or drives native input, and never executes a build.</p>
 */
package com.gtnhrts.rts.architect.mm.state;
