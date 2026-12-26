/**
 * Neutral, read-only Thaumcraft research-table model, deterministic solver and driver.
 *
 * <p>No Minecraft or Thaumcraft class is referenced. Real UI observation and interaction are
 * injected through explicit read-only/action ports; without a real adapter the module is
 * unavailable and never touches a game window, player inventory, NBT or research manager.</p>
 */
package com.gtnhrts.rts.addons.research.thaum;
