package com.secretarrow.myxe.core.net;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.secretarrow.myxe.core.crypto.Pow;

import java.io.IOException;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

/**
 * Node + faucet REST client (port of the fetch helpers in send.js / xe-block.js / faucet.js).
 * Numbers that may exceed 2^53 are read through Gson's lazy number parsing, so uint64 values
 * (timestamps in ns, balances, nonces) keep full precision as BigInteger.
 */
public final class XeApi {
    public final Transport http;
    public final String baseUrl;
    public final String faucetUrl;
    public final String asset;

    public XeApi(Transport http, String baseUrl, String faucetUrl, String asset) {
        this.http = http;
        this.baseUrl = stripTrailingSlash(baseUrl);
        this.faucetUrl = faucetUrl;
        this.asset = asset == null || asset.isEmpty() ? "XE" : asset;
    }

    public static String stripTrailingSlash(String s) {
        String out = s == null ? "" : s.trim();
        while (out.endsWith("/")) out = out.substring(0, out.length() - 1);
        return out;
    }

    // ---- typed results ----

    public static final class Balances {
        public BigInteger balance = BigInteger.ZERO;   // raw ledger balance for the asset
        public BigInteger spendable = BigInteger.ZERO; // finalized/spendable for the asset
        public JsonObject raw;

        public static BigInteger get(JsonObject obj, String key) {
            if (obj == null) return BigInteger.ZERO;
            JsonElement el = obj.get(key);
            return toBigInteger(el);
        }
    }

    public static final class ChainTail {
        public long total;
        public String frontier = "0"; // "0" for an empty chain
    }

    public static final class PendingSend {
        public String asset;
        public BigInteger amount = BigInteger.ZERO;
        public String source;    // sender address
        public String sendHash;  // hash of the send block to receive
    }

    /** Lossless uint64/int reading: accepts JSON numbers or numeric strings. */
    public static BigInteger toBigInteger(JsonElement el) {
        if (el == null || el.isJsonNull()) return BigInteger.ZERO;
        if (el.isJsonPrimitive()) {
            String s = el.getAsString().trim();
            if (s.isEmpty()) return BigInteger.ZERO;
            try {
                return new BigInteger(s);
            } catch (NumberFormatException e) {
                try {
                    return BigInteger.valueOf((long) Double.parseDouble(s));
                } catch (NumberFormatException ignored) {
                    return BigInteger.ZERO;
                }
            }
        }
        return BigInteger.ZERO;
    }

    private JsonObject getJson(String path) throws IOException, ApiException {
        return getJson(path, null);
    }

    private JsonObject getJson(String path, String userAgent) throws IOException, ApiException {
        Http.Result r = http.get(path.startsWith("http") ? path : baseUrl + path, userAgent);
        if (!r.isOk()) {
            throw new ApiException(r.status, "GET " + path + ": HTTP " + r.status + errorSuffix(r.body));
        }
        return parseObject(r.body);
    }

    private static String errorSuffix(String body) {
        String err = errorOf(body);
        return err == null ? "" : " — " + err;
    }

    private static String errorOf(String body) {
        try {
            JsonElement el = JsonParser.parseString(body);
            if (el.isJsonObject()) {
                JsonElement e = el.getAsJsonObject().get("error");
                if (e != null && e.isJsonPrimitive()) return e.getAsString();
            }
        } catch (Exception ignored) {
            // body is not JSON
        }
        return null;
    }

    private static JsonObject parseObject(String body) throws ApiException {
        try {
            JsonElement el = JsonParser.parseString(body);
            if (el.isJsonObject()) return el.getAsJsonObject();
        } catch (Exception e) {
            throw new ApiException(200, "Invalid JSON response");
        }
        throw new ApiException(200, "Unexpected JSON response");
    }

    // ---- node ----

    public JsonObject getNode() throws IOException, ApiException {
        return getNode(null);
    }

    public JsonObject getNode(String userAgent) throws IOException, ApiException {
        return getJson("/api/node", userAgent);
    }

    public String networkId() throws IOException, ApiException {
        JsonObject node = getNode();
        JsonElement id = node.get("network_id");
        if (id == null || id.isJsonNull() || id.getAsString().isEmpty()) {
            throw new ApiException(200, "could not read network_id from /api/node");
        }
        return id.getAsString();
    }

    /** Advertised PoW difficulty (hex string), falling back to the mirrored default. */
    public BigInteger powDifficulty(JsonObject node) {
        String hex = str(node, "pow_difficulty");
        if (hex != null && hex.matches("(?i)[0-9a-f]{1,16}")) {
            return new BigInteger(hex, 16);
        }
        return Pow.DEFAULT_POW_DIFFICULTY;
    }

    // ---- accounts ----

    public Balances getBalance(String address) throws IOException, ApiException {
        return getBalance(address, null);
    }

    public Balances getBalance(String address, String userAgent) throws IOException, ApiException {
        JsonObject j = getJson("/api/accounts/" + address + "/balance", userAgent);
        Balances b = new Balances();
        b.raw = j;
        JsonObject balances = getObject(j, "balances");
        JsonObject spendable = getObject(j, "spendable");
        b.balance = Balances.get(balances, asset);
        b.spendable = Balances.get(spendable, asset);
        return b;
    }

    public ChainTail getChainTail(String address) throws IOException, ApiException {
        return getChainTail(address, null);
    }

    public ChainTail getChainTail(String address, String userAgent) throws IOException, ApiException {
        String base = "/api/accounts/" + address + "/chain";
        JsonObject data = getJson(base + "?limit=1", userAgent);
        long total = 0;
        JsonElement t = data.get("total");
        if (t != null && t.isJsonPrimitive()) {
            try { total = t.getAsLong(); } catch (Exception ignored) { total = 0; }
        }
        if (total > 1) data = getJson(base + "?offset=" + (total - 1) + "&limit=1", userAgent);
        ChainTail tail = new ChainTail();
        tail.total = total;
        JsonArray blocks = getArray(data, "blocks");
        if (blocks != null && blocks.size() > 0) {
            JsonObject last = blocks.get(blocks.size() - 1).getAsJsonObject();
            String hash = str(last, "hash");
            if (hash == null || hash.isEmpty()) hash = str(last, "Hash");
            tail.frontier = hash == null || hash.isEmpty() ? "0" : hash;
        }
        return tail;
    }

    public List<PendingSend> getPending(String address) throws IOException, ApiException {
        return getPending(address, null);
    }

    public List<PendingSend> getPending(String address, String userAgent) throws IOException, ApiException {
        String path = "/api/pending/" + address;
        Http.Result r = http.get(baseUrl + path, userAgent);
        if (!r.isOk()) throw new ApiException(r.status, "GET " + path + ": HTTP " + r.status + errorSuffix(r.body));
        JsonElement el;
        try {
            el = JsonParser.parseString(r.body);
        } catch (Exception e) {
            throw new ApiException(200, "Invalid JSON from " + path);
        }
        JsonArray arr = null;
        if (el.isJsonArray()) arr = el.getAsJsonArray();
        else if (el.isJsonObject() && getArray(el.getAsJsonObject(), "pending") != null) {
            arr = getArray(el.getAsJsonObject(), "pending");
        }
        List<PendingSend> out = new ArrayList<>();
        if (arr == null) return out;
        for (JsonElement item : arr) {
            if (!item.isJsonObject()) continue;
            JsonObject o = item.getAsJsonObject();
            PendingSend p = new PendingSend();
            p.asset = firstNonNull(str(o, "Asset"), str(o, "asset"));
            if (p.asset == null) p.asset = asset;
            p.amount = toBigInteger(firstNonNull(o.get("Amount"), o.get("amount")));
            p.source = firstNonNull(str(o, "Source"), str(o, "source"));
            p.sendHash = firstNonNull(str(o, "SendHash"), str(o, "send_hash"));
            out.add(p);
        }
        return out;
    }

    // ---- faucet ----

    /** POSTs {"address"} to the faucet; throws RateLimitedException on 429, ApiException on other errors. */
    public JsonObject requestFaucet(String address) throws IOException, ApiException {
        return requestFaucet(address, null);
    }

    /** Same as {@link #requestFaucet(String)} with the wallet's user agent (per-wallet UA rotation). */
    public JsonObject requestFaucet(String address, String userAgent) throws IOException, ApiException {
        JsonObject body = new JsonObject();
        body.addProperty("address", address);
        Http.Result r = http.post(faucetUrl, body.toString(), userAgent);
        if (r.status == 429) {
            long retry = 0;
            if (r.retryAfter != null) {
                try { retry = Long.parseLong(r.retryAfter.trim()); } catch (NumberFormatException ignored) { retry = 0; }
            }
            if (retry <= 0) {
                try {
                    JsonElement el = JsonParser.parseString(r.body);
                    if (el.isJsonObject()) {
                        JsonElement rsec = el.getAsJsonObject().get("retry_after_seconds");
                        if (rsec != null && rsec.isJsonPrimitive()) retry = (long) rsec.getAsDouble();
                    }
                } catch (Exception ignored) {
                    // no retry hint
                }
            }
            String msg = "rate limited (429)";
            if (retry > 0) msg += " — try again in " + RateLimitedException.formatRetry(retry) + " (" + retry + "s)";
            // Include the server's own error text so callers can classify the limit kind
            // (per-address vs per-IP) from the message.
            String bodyErr = errorOf(r.body);
            if (bodyErr != null && !bodyErr.isEmpty()) msg += " — " + bodyErr;
            throw new RateLimitedException(retry > 0 ? retry : 0, msg);
        }
        if (!r.isOk()) {
            String err = errorOf(r.body);
            throw new ApiException(r.status, "HTTP " + r.status + (err != null ? " — " + err : ""));
        }
        return parseObject(r.body);
    }

    // ---- blocks ----

    public JsonObject postBlock(String path, String bodyJson) throws IOException, ApiException {
        return postBlock(path, bodyJson, null);
    }

    public JsonObject postBlock(String path, String bodyJson, String userAgent) throws IOException, ApiException {
        Http.Result r = http.post(baseUrl + path, bodyJson, userAgent);
        if (r.status == 429) {
            long retry = 0;
            if (r.retryAfter != null) {
                try { retry = Long.parseLong(r.retryAfter.trim()); } catch (NumberFormatException ignored) { retry = 0; }
            }
            throw new RateLimitedException(retry, "rate limited (429)" + (retry > 0 ? " — retry after " + retry + "s" : ""));
        }
        if (!r.isOk()) {
            String err = errorOf(r.body);
            throw new ApiException(r.status, err != null ? err : "submit failed (HTTP " + r.status + ")");
        }
        return parseObject(r.body);
    }

    // ---- helpers ----

    private static String str(JsonObject o, String key) {
        if (o == null) return null;
        JsonElement el = o.get(key);
        if (el == null || el.isJsonNull()) return null;
        return el.isJsonPrimitive() ? el.getAsString() : el.toString();
    }

    public static JsonObject getObject(JsonObject o, String key) {
        if (o == null) return null;
        JsonElement el = o.get(key);
        return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
    }

    public static JsonArray getArray(JsonObject o, String key) {
        if (o == null) return null;
        JsonElement el = o.get(key);
        return el != null && el.isJsonArray() ? el.getAsJsonArray() : null;
    }

    private static String firstNonNull(String a, String b) {
        return a != null ? a : b;
    }

    private static JsonElement firstNonNull(JsonElement a, JsonElement b) {
        return a != null && !a.isJsonNull() ? a : b;
    }
}
