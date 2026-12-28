package com.gtnhrts.world;

import java.util.Locale;

/** Captured on the client thread. Path searches never read live equipment. */
public record HazardPolicy(boolean heat, boolean electrical) {
    public static final HazardPolicy UNPROTECTED = new HazardPolicy(false, false);

    public static boolean backpack(String wornType, boolean abilitiesEnabled) {
        return abilitiesEnabled && ("PIGMAN".equals(wornType) || "DRAGON".equals(wornType));
    }

    public static boolean bauble(String id, String className) {
        return "Botania:superLavaPendant".equalsIgnoreCase(id)
                || "vazkii.botania.common.item.equipment.bauble.ItemSuperLavaPendant".equals(className)
                || "gtPlusPlus.core.item.bauble.FireProtectionBauble".equals(className)
                || "miscutils:GTPP.bauble.fireprotection.0.name".equalsIgnoreCase(id);
    }

    public static HazardPolicy equipped(boolean fireProtection, boolean gtHeat, boolean gtElectric,
                                        int fullHazmatPieces) {
        boolean suit = fullHazmatPieces == 4;
        return new HazardPolicy(fireProtection || gtHeat || suit, gtElectric || suit);
    }

    public enum Pipe {
        NORMAL, HOT, COLD;

        public Pipe include(int kelvin, String fluid) {
            if (this == COLD || kelvin <= 220) return COLD;
            if (this == HOT || kelvin >= 350) return HOT;
            String name = fluid == null ? "" : fluid.toLowerCase(Locale.ROOT);
            return name.contains("steam") || name.contains("lava") || name.contains("molten")
                    || name.contains("plasma") ? HOT : NORMAL;
        }
    }

    public boolean dangerousPipe(Pipe pipe) {
        return pipe == Pipe.COLD || pipe == Pipe.HOT && !heat;
    }

    public boolean avoidPipeInFlight(Pipe pipe) {
        return pipe != Pipe.HOT || !heat;
    }

    public boolean dangerousCable(boolean insulated) {
        return !insulated && !electrical;
    }

    public boolean dangerousHeat(boolean lavaOrFire) {
        return lavaOrFire && !heat;
    }
}
