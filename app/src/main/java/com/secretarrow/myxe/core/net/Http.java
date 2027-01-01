package com.secretarrow.myxe.core.net;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.Authenticator;
import okhttp3.Credentials;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.Route;

/**
 * Thin OkHttp wrapper with a fixed user agent, timeouts, and optional round-robin proxy rotation
 * (port of proxyUtil.js: one proxy per request, wrapping back to the first line).
 */
public final class Http implements Transport {
    public static final String DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36";
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");

    /** Parsed proxy line (http://user:pass@host:port, host:port, socks5://host:port). */
    public static final class ProxyLine {
        public final String raw;
        public final Proxy.Type type;
        public final String host;
        public final int port;
        public final String user;
        public final String password;

        ProxyLine(String raw, Proxy.Type type, String host, int port, String user, String password) {
            this.raw = raw;
            this.type = type;
            this.host = host;
            this.port = port;
            this.user = user;
            this.password = password;
        }

        /** Returns null when the line is blank or unparsable. */
        public static ProxyLine parse(String line) {
            if (line == null) return null;
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("#")) return null;
            Proxy.Type type = Proxy.Type.HTTP;
            String lower = s.toLowerCase(java.util.Locale.ROOT);
            if (lower.startsWith("socks5://") || lower.startsWith("socks://")) {
                type = Proxy.Type.SOCKS;
                s = s.substring(s.indexOf("://") + 3);
            } else if (lower.startsWith("http://") || lower.startsWith("https://")) {
                s = s.substring(s.indexOf("://") + 3);
            } else if (s.contains("://")) {
                return null;
            }
            String user = null;
            String password = null;
            int at = s.lastIndexOf('@');
            if (at >= 0) {
                String creds = s.substring(0, at);
                s = s.substring(at + 1);
                int colon = creds.indexOf(':');
                if (colon >= 0) {
                    user = urlDecode(creds.substring(0, colon));
                    password = urlDecode(creds.substring(colon + 1));
                } else {
                    user = urlDecode(creds);
                }
            }
            String host;
            int port;
            int colon = s.lastIndexOf(':');
            if (colon >= 0 && s.indexOf(']') < colon) {
                host = s.substring(0, colon).replace("[", "").replace("]", "");
                try { port = Integer.parseInt(s.substring(colon + 1).trim()); } catch (NumberFormatException e) { return null; }
            } else {
                host = s.replace("[", "").replace("]", "");
                port = type == Proxy.Type.SOCKS ? 1080 : 8080;
            }
            if (host.isEmpty()) return null;
            return new ProxyLine(line, type, host, port, user, password);
        }

        public Proxy toJavaProxy() {
            return new Proxy(type, new InetSocketAddress(host, port));
        }

        private static String urlDecode(String v) {
            try {
                return java.net.URLDecoder.decode(v.replace("+", "%2B"), "UTF-8");
            } catch (Exception e) {
                return v;
            }
        }

        @Override public String toString() {
            String scheme = type == Proxy.Type.SOCKS ? "socks5://" : "http://";
            String creds = user == null ? "" : user + ":***@";
            return scheme + creds + host + ":" + port;
        }
    }

    /** HTTP result with status, body text and selected headers. */
    public static final class Result {
        public final int status;
        public final String body;
        public final String retryAfter;
        public final long durationMs;

        Result(int status, String body, String retryAfter, long durationMs) {
            this.status = status;
            this.body = body;
            this.retryAfter = retryAfter;
            this.durationMs = durationMs;
        }

        public boolean isOk() {
            return status >= 200 && status < 300;
        }
    }

    public interface Listener {
        /** Called after every request with method, url, status and duration (for the logs). */
        void onRequest(String method, String url, int status, long durationMs, String error);
    }

    private final String userAgent;
    private final List<OkHttpClient> clients = new ArrayList<>();
    private int next = 0;
    private volatile Listener listener;

    private Http(String userAgent, long timeoutMs, List<ProxyLine> proxies) {
        this.userAgent = userAgent;
        if (proxies.isEmpty()) {
            clients.add(builder(timeoutMs).build());
        } else {
            for (ProxyLine p : proxies) clients.add(builder(timeoutMs).proxy(p.toJavaProxy()).build());
        }
    }

    private OkHttpClient.Builder builder(long timeoutMs) {
        return new OkHttpClient.Builder()
                .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .callTimeout(timeoutMs * 2 + 5000, TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(true)
                .followRedirects(true);
    }

    /** Builds a client with proxy authentication and rotation support. */
    public static Http create(String userAgent, long timeoutMs, List<String> proxyLines) {
        List<ProxyLine> proxies = new ArrayList<>();
        if (proxyLines != null) {
            for (String line : proxyLines) {
                ProxyLine p = ProxyLine.parse(line);
                if (p != null) proxies.add(p);
            }
        }
        Http http = new Http(userAgent == null || userAgent.trim().isEmpty() ? DEFAULT_USER_AGENT : userAgent.trim(), timeoutMs, proxies);
        http.installProxyAuth(proxies);
        return http;
    }

    private void installProxyAuth(List<ProxyLine> proxies) {
        for (int i = 0; i < proxies.size(); i++) {
            ProxyLine p = proxies.get(i);
            if (p.user == null) continue;
            String credential = Credentials.basic(p.user, p.password == null ? "" : p.password);
            Authenticator authenticator = new Authenticator() {
                @Override public Request authenticate(Route route, Response response) {
                    if (response.request().header("Proxy-Authorization") != null) return null; // give up after one try
                    return response.request().newBuilder().header("Proxy-Authorization", credential).build();
                }
            };
            clients.set(i, clients.get(i).newBuilder().proxyAuthenticator(authenticator).build());
        }
    }

    public boolean hasProxies() {
        return clients.size() > 1;
    }

    public int proxyCount() {
        return clients.size();
    }

    private OkHttpClient nextClient() {
        if (clients.size() == 1) return clients.get(0);
        int idx;
        synchronized (this) {
            idx = next % clients.size();
            next++;
        }
        return clients.get(idx);
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    public Result get(String url) throws IOException {
        return execute("GET", url, null);
    }

    public Result post(String url, String json) throws IOException {
        return execute("POST", url, json);
    }

    /** Per-request user agent; null/blank falls back to this client's instance default. */
    @Override
    public Result get(String url, String userAgent) throws IOException {
        return execute("GET", url, null, userAgent);
    }

    /** Per-request user agent; null/blank falls back to this client's instance default. */
    @Override
    public Result post(String url, String json, String userAgent) throws IOException {
        return execute("POST", url, json, userAgent);
    }

    public Result execute(String method, String url, String json) throws IOException {
        return execute(method, url, json, null);
    }

    private Result execute(String method, String url, String json, String userAgent) throws IOException {
        String ua = userAgent == null || userAgent.trim().isEmpty() ? this.userAgent : userAgent.trim();
        Request.Builder rb = new Request.Builder().url(url).header("User-Agent", ua).header("Accept", "application/json");
        if (json == null) {
            rb.method(method, null);
        } else {
            rb.method(method, RequestBody.create(json, JSON));
        }
        long start = System.nanoTime();
        Listener l = listener;
        try (Response response = nextClient().newCall(rb.build()).execute()) {
            String body = response.body() == null ? "" : response.body().string();
            long ms = (System.nanoTime() - start) / 1_000_000L;
            if (l != null) l.onRequest(method, url, response.code(), ms, null);
            return new Result(response.code(), body, response.header("Retry-After"), ms);
        } catch (IOException e) {
            long ms = (System.nanoTime() - start) / 1_000_000L;
            if (l != null) l.onRequest(method, url, 0, ms, e.getMessage());
            throw e;
        }
    }

    /** Basic auth header helper for proxies needing pre-emptive credentials (unused by default). */
    @SuppressWarnings("unused")
    private static String basic(String user, String pass) {
        return Base64.getEncoder().encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8));
    }
}
