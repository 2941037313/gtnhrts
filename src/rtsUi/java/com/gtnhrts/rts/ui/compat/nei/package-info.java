/**
 * P116 optional NotEnoughItems (NEI) integration. Everything here is presentation/coordination
 * only: probe/version state, read-only favorites import plans, input ownership policy, layout
 * reservation and R2 view/command requests. NEI is never required for the R2 recipe page.
 *
 * <p>This package deliberately contains no NEI or Minecraft imports. The optional
 * {@code com.gtnhrts.forge.compat.nei} adapter is the only code allowed to touch the real NEI
 * classes, and it is loaded only after the probe reports a supported NEI version.</p>
 */
package com.gtnhrts.rts.ui.compat.nei;
