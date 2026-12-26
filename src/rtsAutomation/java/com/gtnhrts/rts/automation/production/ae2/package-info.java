/**
 * P071 MC adapter layer. All AE2-facing operations go through injected read-only terminal,
 * craftability, window, dispatch/poll receipt and supply-ledger ports; no direct AE2 classes,
 * packets, pattern/CPU writes or Minecraft container access are implemented here.
 */
package com.gtnhrts.rts.automation.production.ae2;
