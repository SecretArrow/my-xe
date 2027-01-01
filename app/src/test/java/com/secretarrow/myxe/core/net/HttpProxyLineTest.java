package com.secretarrow.myxe.core.net;

import static org.junit.Assert.*;

import org.junit.Test;

import java.net.Proxy;
import java.util.Arrays;

public class HttpProxyLineTest {
    @Test public void parsesAuthenticatedProxy() {
        Http.ProxyLine p = Http.ProxyLine.parse("http://mob-user_1:gp_abc@gate.example.net:8080");
        assertNotNull(p);
        assertEquals(Proxy.Type.HTTP, p.type);
        assertEquals("gate.example.net", p.host);
        assertEquals(8080, p.port);
        assertEquals("mob-user_1", p.user);
        assertEquals("gp_abc", p.password);
        assertFalse(p.toString().contains("gp_abc")); // never leak credentials in logs
    }

    @Test public void parsesPlainAndSocksProxies() {
        Http.ProxyLine plain = Http.ProxyLine.parse("45.79.202.166:10002");
        assertEquals("45.79.202.166", plain.host);
        assertEquals(10002, plain.port);
        assertNull(plain.user);
        Http.ProxyLine socks = Http.ProxyLine.parse("socks5://127.0.0.1:1080");
        assertEquals(Proxy.Type.SOCKS, socks.type);
        assertEquals(1080, socks.port);
        assertNotNull(socks.toJavaProxy());
    }

    @Test public void rejectsGarbage() {
        assertNull(Http.ProxyLine.parse(""));
        assertNull(Http.ProxyLine.parse("   "));
        assertNull(Http.ProxyLine.parse("# comment"));
        assertNull(Http.ProxyLine.parse("ftp://x:1"));
        assertNull(Http.ProxyLine.parse("host:notaport"));
    }

    @Test public void clientFactoryWithoutProxiesIsSingle() {
        Http http = Http.create(null, 1000, Arrays.asList("  ", "#x"));
        assertFalse(http.hasProxies());
        assertEquals(1, http.proxyCount());
    }
}
