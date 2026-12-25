/**
 * P037 LP request-table storage adapter and order records. Read-only table discovery/snapshot via
 * a neutral bridge; order records persist only intent/baseline/confirmed progress through P009
 * DataStore. Never sends LP requests, clicks windows, cancels orders, deletes order files or
 * resends; real LP/MC access is confined to the string-only public API probe in the bridge.
 */
package com.gtnhrts.rts.automation.storage.lp;
