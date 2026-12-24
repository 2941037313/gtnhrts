package com.gtnhrts.rts.core.text;

/** Read-only text resolution facade; never returns null and never returns a raw key. */
public interface TextResolver {

    String resolve(String key);

    String resolve(String key, Object... args);
}
