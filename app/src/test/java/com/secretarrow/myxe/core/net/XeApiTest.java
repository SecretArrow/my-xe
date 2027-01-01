package com.secretarrow.myxe.core.net;

import static org.junit.Assert.*;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;

import java.io.IOException;
import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

public class XeApiTest {
    /** Scripted transport: returns queued results and records requests (and per-request user agents). */
    static final class Fake implements Transport {
        final Deque<Http.Result> results = new ArrayDeque<>();
        final List<String> calls = new ArrayList<>();
        final List<String> userAgents = new ArrayList<>();

        Fake queue(int status, String body, String retryAfter) {
            results.add(new Http.Result(status, body, retryAfter, 1));
            return this;
        }

        @Override public Http.Result execute(String method, String url, String json) throws IOException {
            calls.add(method + " " + url + (json == null ? "" : " " + json));
            Http.Result r = results.poll();
            if (r == null) throw new IOException("no scripted response");
            return r;
        }

        @Override public Http.Result get(String url, String userAgent) throws IOException {
            userAgents.add(userAgent);
            return get(url);
        }

        @Override public Http.Result post(String url, String json, String userAgent) throws IOException {
            userAgents.add(userAgent);
            return post(url, json);
        }
    }

    private static XeApi api(Fake fake) {
        return new XeApi(fake, "https://ldn.test.network/", "https://ldn.test.network/faucet/request", "XE");
    }

    @Test public void uint64ValuesKeepFullPrecision() {
        JsonElement big = JsonParser.parseString("{\"v\":18446744073709551615,\"t\":1700000000123456789,\"s\":\"12345678901234567890\",\"n\":null,\"d\":12.0}");
        JsonObject o = big.getAsJsonObject();
        assertEquals(new BigInteger("18446744073709551615"), XeApi.toBigInteger(o.get("v")));
        assertEquals(new BigInteger("1700000000123456789"), XeApi.toBigInteger(o.get("t")));
        assertEquals(new BigInteger("12345678901234567890"), XeApi.toBigInteger(o.get("s")));
        assertEquals(BigInteger.ZERO, XeApi.toBigInteger(o.get("n")));
        assertEquals(BigInteger.ZERO, XeApi.toBigInteger(null));
        assertEquals(BigInteger.valueOf(12), XeApi.toBigInteger(o.get("d")));
    }

    @Test public void faucetRequestPostsAddressAndParsesResponse() throws Exception {
        Fake f = new Fake().queue(200, "{\"tx_hash\":\"abc\",\"amount\":1000,\"asset\":\"XE\"}", null);
        JsonObject res = api(f).requestFaucet("00ff");
        assertEquals("POST https://ldn.test.network/faucet/request {\"address\":\"00ff\"}", f.calls.get(0));
        assertEquals("abc", res.get("tx_hash").getAsString());
        assertEquals("1000", res.get("amount").toString());
    }

    @Test public void faucetRateLimitUsesHeaderThenBody() throws Exception {
        Fake f = new Fake().queue(429, "{\"error\":\"slow down\"}", "120");
        try {
            api(f).requestFaucet("00");
            fail();
        } catch (RateLimitedException e) {
            assertEquals(120, e.retryAfterSeconds);
            assertTrue(e.getMessage().contains("2m"));
            assertEquals(429, e.status);
        }
        f.queue(429, "{\"error\":\"slow down\",\"retry_after_seconds\":3605}", null);
        try {
            api(f).requestFaucet("00");
            fail();
        } catch (RateLimitedException e) {
            assertEquals(3605, e.retryAfterSeconds);
        }
        assertEquals("1h", RateLimitedException.formatRetry(3605));
        assertEquals("23h 5m", RateLimitedException.formatRetry(83100));
        assertEquals("45s", RateLimitedException.formatRetry(45));
        assertEquals("0s", RateLimitedException.formatRetry(-3));
    }

    @Test public void faucetOtherErrorsBecomeApiException() throws Exception {
        Fake f = new Fake().queue(503, "{\"error\":\"faucet empty\"}", null);
        try {
            api(f).requestFaucet("00");
            fail();
        } catch (ApiException e) {
            assertEquals(503, e.status);
            assertEquals("HTTP 503 — faucet empty", e.getMessage());
        }
        f.queue(500, "not json", null);
        try {
            api(f).requestFaucet("00");
            fail();
        } catch (ApiException e) {
            assertEquals("HTTP 500", e.getMessage());
        }
    }

    @Test public void balanceAndChainTailAndPendingParse() throws Exception {
        Fake f = new Fake()
                .queue(200, "{\"balances\":{\"XE\":\"1234567\",\"OTHER\":5},\"spendable\":{\"XE\":1234000}}", null)
                .queue(200, "{\"total\":7,\"blocks\":[{\"hash\":\"first\"}]}", null)
                .queue(200, "{\"total\":7,\"blocks\":[{\"hash\":\"last\"}]}", null)
                .queue(200, "[{\"Asset\":\"XE\",\"Amount\":1000,\"Source\":\"aa\",\"SendHash\":\"bb\"},{\"asset\":\"XE\",\"amount\":\"5\",\"source\":\"cc\",\"send_hash\":\"dd\"}]", null)
                .queue(200, "{\"pending\":[{\"Amount\":1,\"SendHash\":\"h\",\"Source\":\"s\"}]}", null)
                .queue(200, "{\"unexpected\":true}", null);
        XeApi api = api(f);
        XeApi.Balances b = api.getBalance("00ff");
        assertEquals(new BigInteger("1234567"), b.balance);
        assertEquals(new BigInteger("1234000"), b.spendable);
        XeApi.ChainTail t = api.getChainTail("00ff");
        assertEquals(7, t.total);
        assertEquals("last", t.frontier);
        assertEquals("GET https://ldn.test.network/api/accounts/00ff/chain?offset=6&limit=1", f.calls.get(2));
        List<XeApi.PendingSend> p = api.getPending("00ff");
        assertEquals(2, p.size());
        assertEquals("XE", p.get(0).asset);
        assertEquals(new BigInteger("1000"), p.get(0).amount);
        assertEquals("bb", p.get(0).sendHash);
        assertEquals("dd", p.get(1).sendHash);
        assertEquals(1, api.getPending("00ff").size());
        assertTrue(api.getPending("00ff").isEmpty());
    }

    @Test public void emptyChainAndNodeInfo() throws Exception {
        Fake f = new Fake().queue(200, "{\"total\":0,\"blocks\":[]}", null)
                .queue(200, "{\"network_id\":\"xe-test\",\"pow_difficulty\":\"0xfffff80000000000\"}", null)
                .queue(200, "{\"network_id\":\"xe-test\"}", null);
        XeApi api = api(f);
        assertEquals("0", api.getChainTail("00").frontier);
        JsonObject node = api.getNode();
        assertEquals("xe-test", api.networkId());
        assertEquals(new BigInteger("fffff80000000000", 16), api.powDifficulty(node));
        assertEquals(com.secretarrow.myxe.core.crypto.Pow.DEFAULT_POW_DIFFICULTY, api.powDifficulty(new JsonObject()));
    }

    @Test public void postBlockSurfacesRateLimitAndErrors() throws Exception {
        Fake f = new Fake().queue(429, "", "30");
        try {
            api(f).postBlock("/api/blocks/send", "{}");
            fail();
        } catch (RateLimitedException e) {
            assertEquals(30, e.retryAfterSeconds);
        }
        f.queue(400, "{\"error\":\"bad sig\"}", null);
        try {
            api(f).postBlock("/api/blocks/send", "{}");
            fail();
        } catch (ApiException e) {
            assertEquals("bad sig", e.getMessage());
        }
        f.queue(200, "{\"hash\":\"h\"}", null);
        assertEquals("h", api(f).postBlock("/api/blocks/receive", "{}").get("hash").getAsString());
    }

    @Test public void baseUrlTrailingSlashesAreStripped() {
        assertEquals("https://x.y", XeApi.stripTrailingSlash("https://x.y///"));
        assertEquals("", XeApi.stripTrailingSlash(null));
    }

    @Test public void userAgentOverloadsPlumbThroughToTheTransport() throws Exception {
        String ua = Ua.forWallet("00ff");
        Fake f = new Fake()
                .queue(200, "{\"balances\":{},\"spendable\":{}}", null)
                .queue(200, "{\"tx_hash\":\"t\"}", null)
                .queue(200, "{\"balances\":{},\"spendable\":{}}", null);
        XeApi api = api(f);
        api.getBalance("00ff", ua);
        api.requestFaucet("00ff", ua);
        assertEquals(java.util.Arrays.asList(ua, ua), f.userAgents);
        api.getBalance("00ff"); // single-arg methods delegate with null → instance default UA
        assertEquals(3, f.userAgents.size());
        assertNull(f.userAgents.get(2));
    }
}
