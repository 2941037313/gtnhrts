package com.gtnhrts.rts.api.migrate;
public enum ImportKindPolicy { IMPORT, SKIP;
    public boolean importing() { return this == IMPORT; }
}
