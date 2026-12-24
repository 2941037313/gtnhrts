package com.gtnhrts.rts.core.text;

import java.io.IOException;
import java.util.Map;

/** Immutable resource port: fragment file name to UTF-8 text. */
public interface TextResourceSource {

    Map<String, String> loadAll(TextLocale locale) throws IOException;
}
