package com.github.cocosoys.mc.webgame.cloud;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * 默认控制面传输：与会话代理直连的 HTTP/1.1 客户端。
 *
 * <p>实现从 {@code CloudPlayService} 原样搬出（连接超时上限、读超时、{@code X-Cloud-Key}
 * 头、4xx 且响应体为空时抛异常），确保改造前后对代理的行为完全一致。</p>
 */
public final class HttpControlTransport implements ControlTransport {

    @Override
    public String prepare(DeviceEndpoint endpoint, String key, String body, long timeoutMs) throws Exception {
        return request(endpoint, "/session/prepare", "POST", body, key, timeoutMs);
    }

    @Override
    public String end(DeviceEndpoint endpoint, String key, long timeoutMs) throws Exception {
        return request(endpoint, "/session/end", "POST", "{}", key, timeoutMs);
    }

    @Override
    public String status(DeviceEndpoint endpoint, String key, long timeoutMs) throws Exception {
        return request(endpoint, "/session/status", "GET", null, key, timeoutMs);
    }

    @Override
    public String request(DeviceEndpoint endpoint, String pathAndQuery, String method, String body,
                          String key, long timeoutMs) throws Exception {
        String url = endpoint.resolve(pathAndQuery);
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setRequestMethod(method);
            conn.setConnectTimeout((int) Math.min(timeoutMs, 15_000L));
            conn.setReadTimeout((int) timeoutMs);
            conn.setRequestProperty("X-Cloud-Key", key == null ? "" : key);
            if (body != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                conn.setRequestProperty("Content-Length", String.valueOf(bytes.length));
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(bytes);
                }
            }
            int code = conn.getResponseCode();
            InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String text = readAll(is);
            if (code >= 400 && (text == null || text.isEmpty())) {
                throw new TransportException("HTTP " + code);
            }
            return text;
        } finally {
            conn.disconnect();
        }
    }

    private static String readAll(InputStream is) throws Exception {
        if (is == null) {
            return "";
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        is.close();
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    /** 内部异常：只为了让 4xx 的响应带上状态码，不对外暴露。 */
    public static final class TransportException extends Exception {
        public TransportException(String message) {
            super(message);
        }
    }
}
