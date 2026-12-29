/**
 * W5 first-step craft order queue and driver: sequential single-order queue semantics, pause /
 * resume / cancel with safe workbench checkpoints, minimal RECOVERING recovery, and the controlled
 * 3x3 crafting driver (fetch -> walk -> open -> place -> craft -> close).
 */
package com.gtnhrts.rts.automation.step1.order;
