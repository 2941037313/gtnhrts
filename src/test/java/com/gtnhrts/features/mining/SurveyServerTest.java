package com.gtnhrts.features.mining;

import java.net.InetSocketAddress;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SurveyServerTest {
    @Test
    void directConnectionsAndListEntriesAgreeWithoutResolvingDns() {
        var address = InetSocketAddress.createUnresolved("test.invalid", 25565);
        assertEquals("mp:test.invalid", SurveyServer.key(" Test.INVALID:25565 ", null));
        assertEquals(SurveyServer.key("test.invalid", null), SurveyServer.key(null, address));
        assertEquals("mp:test.invalid:25565", SurveyServer.legacy("mp:test.invalid"));
        assertEquals("mp:other.invalid", SurveyServer.key("other.invalid", address));
        assertEquals(SurveyServer.UNKNOWN, SurveyServer.key("  ", null));
        assertNull(SurveyServer.legacy(SurveyServer.UNKNOWN));
        assertNull(SurveyServer.legacy("sp:test.invalid"));
    }

    @Test
    void customPortsAndVirtualHostsStaySeparate() {
        var actual = InetSocketAddress.createUnresolved("127.0.0.1", 25566);
        assertEquals("mp:127.0.0.1:25566", SurveyServer.key("", actual));
        assertEquals("mp:alpha.invalid", SurveyServer.key("ALPHA.INVALID", actual));
        assertNotEquals(SurveyServer.key("alpha.invalid", actual), SurveyServer.key("beta.invalid", actual));
        assertNotEquals(SurveyServer.key("", actual), SurveyServer.key("127.0.0.1", actual));
        assertNull(SurveyServer.legacy(SurveyServer.key(null, actual)));
        assertEquals(SurveyServer.UNKNOWN, SurveyServer.key("test.invalid:0", actual));
        assertEquals(SurveyServer.UNKNOWN, SurveyServer.key("test.invalid:ab", actual));
    }

    @Test
    void ipv6AddressDoesNotMistakeTheFinalGroupForAPort() {
        assertEquals("mp:[::1]", SurveyServer.key("::1", null));
        assertEquals("mp:[::1]", SurveyServer.key("[::1]:25565", null));
        assertEquals("mp:[::1]:31000", SurveyServer.key("[::1]:31000", null));
        assertEquals("mp:[::1]:25565", SurveyServer.legacy("mp:[::1]"));
        assertNull(SurveyServer.legacy("mp:[::1]:31000"));
        assertEquals(SurveyServer.UNKNOWN, SurveyServer.key("[::1", null));
    }
}
