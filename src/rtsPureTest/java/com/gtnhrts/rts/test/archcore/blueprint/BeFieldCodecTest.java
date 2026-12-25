package com.gtnhrts.rts.test.archcore.blueprint;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.archcore.blueprint.model.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class BeFieldCodecTest {
    @Test void allCanonicalTagsRoundTripAndMapsSortKeysWithoutWhitespace() {
        for (BeFieldCodec.Tagged v : List.of(BeFieldCodec.byteValue(-128), BeFieldCodec.shortValue(32767), BeFieldCodec.intValue(-123), BeFieldCodec.longValue(Long.MIN_VALUE),
                BeFieldCodec.floatValue(0.1f), BeFieldCodec.doubleValue(1.5d), BeFieldCodec.boolValue(true), BeFieldCodec.stringValue("hé\"\\\n\t中\u0001"))) {
            String encoded = BeFieldCodec.encode(v); assertEquals(v, BeFieldCodec.decode(encoded)); assertEquals(encoded, BeFieldCodec.normalize(encoded,32));
            assertFalse(encoded.contains("\n")); assertFalse(encoded.contains("\t"));
        }
        Map<String,BeFieldCodec.Tagged> unsorted = new LinkedHashMap<>();
        unsorted.put("z", BeFieldCodec.listValue(List.of(BeFieldCodec.boolValue(true), BeFieldCodec.doubleValue(1.5))));
        unsorted.put("a", BeFieldCodec.intValue(1)); unsorted.put("m", BeFieldCodec.stringValue("hé\"q\"\n"));
        BeFieldCodec.Tagged compound = BeFieldCodec.compoundValue(unsorted);
        String encoded = BeFieldCodec.encode(compound);
        assertTrue(encoded.startsWith("{\"compound\":{\"a\":{\"int\":1},\"m\":")); assertTrue(encoded.indexOf("\"a\":") < encoded.indexOf("\"m\":") && encoded.indexOf("\"m\":") < encoded.indexOf("\"z\":"));
        assertEquals(compound, BeFieldCodec.decode(encoded)); assertFalse(encoded.contains(" ")); assertFalse(encoded.contains("\n"));
        String raw = " { \"compound\" : { \"b\":{\"int\":1}, \"a\": {\"int\":2} } } ";
        assertEquals("{\"compound\":{\"a\":{\"int\":2},\"b\":{\"int\":1}}}",BeFieldCodec.normalize(raw,32));
        assertEquals("中😀",BeFieldCodec.decode("{\"string\":\"\\u4e2d\\ud83d\\ude00\"}").value());
    }

    @Test void invalidTypesRangesNansUnknownTagsAndJunkNumbersAreRejectedAs009() {
        for (String raw : List.of("{\"int\":1.5}","{\"float\":NaN}","{\"double\":Infinity}","{\"double\":1e400}","{\"byte\":128}","{\"byte\":-129}",
                "{\"short\":32768}","{\"int\":2147483648}","{\"string\":1}","{\"bool\":\"true\"}","{\"int\":1,\"byte\":2}","{\"unknown\":1}",
                "{\"int\":01}","{\"int\":1} trailing","{}","null","{\"list\":[}","{\"compound\":{\"a\":1}}")) {
            assertEquals("RTS-BLD-009",BeFieldCodec.validationCode(raw,32),raw);
            assertTrue(BeFieldCodec.sanitize(raw,32).isEmpty(),raw);
        }
        assertThrows(IllegalArgumentException.class, () -> BeFieldCodec.byteValue(128));
        assertThrows(IllegalArgumentException.class, () -> BeFieldCodec.doubleValue(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> BeFieldCodec.floatValue(Float.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> new BeFieldCodec.Tagged("compound", Map.of("a", "notTagged")));
    }

    @Test void depthLimitIs007At33AndValidAt32WithoutKeepingUnknownRawTags() {
        BeFieldCodec.Tagged deep = BeFieldCodec.intValue(1); for (int i=1;i<32;i++) deep=BeFieldCodec.listValue(List.of(deep));
        assertEquals(32,BeFieldCodec.depth(deep)); String encoded32=BeFieldCodec.encode(deep); assertNull(BeFieldCodec.validationCode(encoded32,32));
        assertEquals(encoded32,BeFieldCodec.normalize(encoded32,32));
        BeFieldCodec.Tagged tooDeep=BeFieldCodec.listValue(List.of(deep)); assertThrows(IllegalArgumentException.class, () -> BeFieldCodec.encode(tooDeep));
        StringBuilder raw=new StringBuilder(); for(int i=0;i<32;i++)raw.append("{\"list\":["); raw.append("{\"int\":1}"); for(int i=0;i<32;i++)raw.append("]}");
        assertEquals("RTS-BLD-007",BeFieldCodec.validationCode(raw.toString(),32)); assertTrue(BeFieldCodec.sanitize(raw.toString(),32).isEmpty());
        assertNotEquals("RTS-BLD-007",BeFieldCodec.validationCode(raw.substring(9,raw.length()-2),32));
        assertEquals(1,BeFieldCodec.depth(BeFieldCodec.boolValue(true)));
    }
}
