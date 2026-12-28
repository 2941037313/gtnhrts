/**
 * Optional Forge/NEI adapter for P116. Only this package may touch the real NEI or Forge client.
 * NEI is optional: absence, an unsupported version or a reflection failure must degrade to the R2
 * fallback with a stable diagnostic and must never crash the client or block R2 input.
 */
package com.gtnhrts.forge.compat.nei;
