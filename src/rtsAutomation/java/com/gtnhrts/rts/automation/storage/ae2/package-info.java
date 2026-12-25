/**
 * P036 read-only AE2 terminal storage adapter ({@code ae2.terminal}). Reads only server-confirmed
 * terminal/grid observations through {@code Ae2TerminalGateway}; never opens/clicks/closes windows,
 * submits AE2 requests, extracts items, writes patterns or mutates AE2/network state. All lifecycle
 * entry points are main-thread only; snapshots/observations are immutable.
 */
package com.gtnhrts.rts.automation.storage.ae2;
