package com.secretarrow.myxe;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** Loads vectors.json (generated from the original JS implementation via scripts/gen_vectors.mjs). */
public final class Vectors {
    private static JsonObject cached;

    public static synchronized JsonObject get() {
        if (cached == null) {
            try (InputStream in = Vectors.class.getResourceAsStream("/vectors.json")) {
                if (in == null) throw new IllegalStateException("vectors.json missing from test resources");
                cached = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
        return cached;
    }
}
