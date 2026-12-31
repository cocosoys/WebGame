package com.github.cocosoys.mc.webgame.cloud;

import com.github.cocosoys.mc.webgame.spring.support.CloudTls;
import com.github.cocosoys.mc.webgame.spring.support.CloudTlsConfig;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;

/**
 * 默认控制面传输：与会话代理直连的 HTTP/1.1 客户端。
 *
 * <p>实现从 {@code CloudPlayService} 原样搬出（连接超时上限、读超时、{@code X-Cloud-Key}
 * 头、4xx 且响应体为空时抛异常），确保改造前后对代理的行为完全一致。</p>
 */
public final class HttpControlTransport implements ControlTransport {

    /** agent HTTPS 证书策略（cloud.probe.*）：统一由 WebGame 启动时灌入，不另起一套 trust-all。 */
    private static volatile CloudTlsConfig DEFAULT_TLS;

    public static void setDefaultTlsConfig(CloudTlsConfig cfg) {
        DEFAULT_TLS = cfg;
    }

    public static CloudTlsConfig defaultTlsConfig() {
        return DEFAULT_TLS;
    }

    private volatile CloudTlsConfig tlsConfig;

    public void setTlsConfig(CloudTlsConfig cfg) {
        this.tlsConfig = cfg;
    }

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
            if (conn instanceof HttpsURLConnection) {
                CloudTlsConfig cfg = tlsConfig != null ? tlsConfig : DEFAULT_TLS;
                CloudTls.apply((HttpsURLConnection) conn, cfg);
            }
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
            String text = CloudHttp.readAll(is, 0);
            if (code >= 400 && (text == null || text.isEmpty())) {
                throw new TransportException("HTTP " + code);
            }
            return text;
        } finally {
            conn.disconnect();
        }
    }

    /** 内部异常：只为了让 4xx 的响应带上状态码，不对外暴露。 */
    public static final class TransportException extends Exception {
        public TransportException(String message) {
            super(message);
        }
    }
}
