package com.secretarrow.myxe.core.net;

import java.io.IOException;

/** Minimal HTTP surface used by {@link XeApi}; implemented by {@link Http} (OkHttp) and fakes in tests. */
public interface Transport {
    Http.Result execute(String method, String url, String json) throws IOException;

    default Http.Result get(String url) throws IOException {
        return execute("GET", url, null);
    }

    default Http.Result post(String url, String json) throws IOException {
        return execute("POST", url, json);
    }
}
