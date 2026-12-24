package com.gtnhrts.rts.test.core.text;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.gtnhrts.rts.core.text.TextLocale;
import com.gtnhrts.rts.core.text.TextService;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class TextFormatTest {

    @Test
    void placeholdersRepeatReplaceNullAndPreserveMissingArguments() {
        TextService service = serviceWith(
                "rts.core.fmt.repeat={0}-{1}-{0}-{0}",
                "rts.core.fmt.missing={0}/{1}/{9}",
                "rts.core.fmt.norecurse={0}",
                "rts.core.fmt.literal=Keep {x} and {10} and {} and } {");
        service.reload();
        service.selectLocale(TextLocale.EN_US);
        assertEquals("A--A-A", service.resolve("rts.core.fmt.repeat", "A", null, "C"));
        assertEquals("only/{1}/{9}", service.resolve("rts.core.fmt.missing", "only"));
        assertEquals("{1}", service.resolve("rts.core.fmt.norecurse", "{1}", "B"));
        assertEquals("Keep {x} and {10} and {} and } {", service.resolve("rts.core.fmt.literal"));
        assertEquals("{0}/{1}/{9}", service.resolve("rts.core.fmt.missing", (Object[]) null));
        assertEquals("{0}-{1}-{0}-{0}", service.resolve("rts.core.fmt.repeat"));
        assertEquals("1-true-1.5", service.resolve("rts.core.fmt.types", 1, true, 1.5d));
    }

    @Test
    void formattingMissingKeyStaysEllipsisAndOutOfRangeDoesNotThrow() {
        TextService service = serviceWith("rts.core.fmt.edge={9}{8}{7}");
        service.reload();
        assertEquals(TextService.MISSING_TEXT, service.resolve("rts.core.no.such.key", "x"));
        assertEquals("{9}{8}{7}", service.resolve("rts.core.fmt.edge", "a", "b"));
        assertEquals("{9}{8}{7}", service.resolve("rts.core.fmt.edge", "x9", "y8", "z7"));
    }

    private static TextService serviceWith(String... keyValues) {
        StringBuilder content = new StringBuilder();
        for (String line : keyValues) {
            content.append(line).append('\n');
        }
        content.append("rts.core.fmt.types={0}-{1}-{2}\n");
        Map<String, String> fragments = Map.of("core.lang", content.toString());
        return new TextService(locale -> fragments, event -> { });
    }
}
