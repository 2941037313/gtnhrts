package com.gtnhrts.rts.addons.seed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

final class SeedParserTest {

    @Test
    void parsesSignedDecimal64BitAfterAsciiWhitespaceTrim() {
        assertEquals(123L, value("  123  "));
        assertEquals(123L, value("\t+00123\r\n"));
        assertEquals(0L, value(" -0 "));
        assertEquals(Long.MAX_VALUE, value("9223372036854775807"));
        assertEquals(Long.MIN_VALUE, value("-9223372036854775808"));
        assertEquals(1L, value("000000000000000000000000000000000000001"));
    }

    @Test
    void nonDecimalTextUsesTrimmedStringHashCodeSignExtended() {
        String text = "not-a-number";
        long expected = (long) text.hashCode();
        assertEquals(expected, value(" \t\r\n" + text + "  "));
        if (text.hashCode() < 0) {
            assertEquals(0xffffffff00000000L | (text.hashCode() & 0xffffffffL), expected);
        }
        assertEquals((long) "abc".hashCode(), value("abc"));
        assertEquals((long) ("\u00a0abc").hashCode(), value("\u00a0abc"));
    }

    @Test
    void rejectsNullBlankAndOutOfRangeOrOversizedDecimalWithoutHashingIt() {
        for (String invalid : new String[] {null, "", "   ", "\t\r\n", "9223372036854775808",
                "-9223372036854775809", "99999999999999999999999999999999999999999999999999",
                "-99999999999999999999999999999999999999999999999999"}) {
            assertTrue(SeedParser.parse(invalid).isEmpty(), String.valueOf(invalid));
        }
    }

    @Test
    void inputTextIsNotDerivableFromToStringAndFailureIsEmpty() {
        SeedInput parsed = SeedParser.parse("  SECRET-RAW-INPUT  ").orElseThrow();
        assertEquals("SeedInput[REDACTED]", parsed.toString());
        assertEquals(value("SECRET-RAW-INPUT"), parsed.seedValueForModel());
        assertEquals("SeedInput[REDACTED]", SeedPrivacy.describeInput(parsed));
    }

    private static long value(String raw) {
        return SeedParser.parse(raw).orElseThrow().seedValueForModel();
    }
}
