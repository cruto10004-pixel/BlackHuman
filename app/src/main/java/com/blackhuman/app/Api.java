package com.blackhuman.app;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

final class Api {
    static final class ApiException extends IOException {
        final int code;

        ApiException(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    /** body == null означает GET, иначе POST. */
    static JSONObject call(String server, String path, String token, JSONObject body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(server + path).openConnection();
        try {
            c.setConnectTimeout(5000);
            c.setReadTimeout(40000);
            if (token != null) c.setRequestProperty("Authorization", "Bearer " + token);
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream out = c.getOutputStream()) {
                    out.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            int code = c.getResponseCode();
            InputStream stream = code < 400 ? c.getInputStream() : c.getErrorStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            if (stream != null) {
                try (InputStream in = stream) {
                    byte[] chunk = new byte[4096];
                    for (int n; (n = in.read(chunk)) != -1; ) buf.write(chunk, 0, n);
                }
            }
            JSONObject json = new JSONObject(buf.toString("UTF-8"));
            if (code >= 400) throw new ApiException(code, json.optString("error", "ошибка " + code));
            return json;
        } finally {
            c.disconnect();
        }
    }
}
