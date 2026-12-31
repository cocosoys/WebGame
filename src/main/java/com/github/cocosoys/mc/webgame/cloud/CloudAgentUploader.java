package com.github.cocosoys.mc.webgame.cloud;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;

/**
 * 把本机制品文件通过 8090 控制通道流式推送到云机 agent。
 *
 * <p>使用固定 {@code Content-Length} 与流式写模式：无论 zip 是 100MB 还是 200MB，
 * 服务端都只按 64KB 缓冲边读边写，不在内存中组装整包。云机 agent 的
 * {@code /runtime/upload}、{@code /client/upload} 会边收边写 {@code .part}
 * 并校验 SHA-256，校验通过后才返回 202。</p>
 */
public final class CloudAgentUploader {

    private static final int BUFFER = 64 * 1024;
    private static final int RESPONSE_MAX_BYTES = 1024 * 1024;

    private CloudAgentUploader() {
    }

    public interface ProgressListener {
        void onProgress(long sent, long total, long speedBps);

        /** 请求体已全部写出，接下来等待云机校验并响应。 */
        default void onUploaded(long total) {
        }
    }

    /**
     * 流式上传一个文件到 agent 指定路径（含 query）。
     *
     * @return agent 的原始 JSON 响应（HTTP 2xx 且 {@code ok=true}）
     */
    public static String uploadFile(DeviceEndpoint endpoint, String pathAndQuery, File file,
                                    String key, long readTimeoutMs, ProgressListener listener) throws Exception {
        if (file == null || !file.isFile()) {
            throw new IOException("待上传文件不存在" + (file == null ? "" : "：" + file.getAbsolutePath()));
        }
        long length = file.length();
        if (length <= 0) {
            throw new IOException("待上传文件为空：" + file.getName());
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(endpoint.resolve(pathAndQuery)).openConnection();
        try {
            if (conn instanceof javax.net.ssl.HttpsURLConnection) {
                com.github.cocosoys.mc.webgame.spring.support.CloudTls.apply(
                        (javax.net.ssl.HttpsURLConnection) conn,
                        HttpControlTransport.defaultTlsConfig());
            }
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setUseCaches(false);
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout((int) Math.min(Integer.MAX_VALUE, Math.max(15_000L, readTimeoutMs)));
            conn.setRequestProperty("X-Cloud-Key", key == null ? "" : key);
            conn.setRequestProperty("Content-Type", "application/octet-stream");
            // 固定长度流式写：JVM 不会把整个请求体缓存在堆里，服务端能明确看到总字节数。
            conn.setFixedLengthStreamingMode(length);

            IOException writeError = null;
            try (OutputStream os = conn.getOutputStream(); FileInputStream in = new FileInputStream(file)) {
                byte[] buf = new byte[BUFFER];
                long sent = 0;
                long speed = 0;
                long tick = System.currentTimeMillis();
                long lastTick = tick;
                long lastBytes = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    os.write(buf, 0, n);
                    sent += n;
                    long now = System.currentTimeMillis();
                    if (now - tick >= 250 || sent >= length) {
                        long dt = Math.max(1L, now - lastTick);
                        speed = (sent - lastBytes) * 1000L / dt;
                        if (listener != null) {
                            listener.onProgress(sent, length, speed);
                        }
                        tick = now;
                        lastTick = now;
                        lastBytes = sent;
                    }
                }
                os.flush();
            } catch (IOException e) {
                // 云机可能在收包前就回 409/400 并关闭连接；先尝试把它的错误响应读出来。
                writeError = e;
            }
            if (writeError == null && listener != null) {
                listener.onUploaded(length);
            }

            int code;
            String text;
            try {
                code = conn.getResponseCode();
                InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
                text = CloudHttp.readAll(is, RESPONSE_MAX_BYTES);
            } catch (IOException responseError) {
                if (writeError != null) {
                    throw new IOException("上传中断：" + writeError.getMessage(), writeError);
                }
                throw responseError;
            }

            if (code >= 400) {
                throw new IOException("云机拒绝接收（HTTP " + code + "）：" + agentError(text));
            }
            if (writeError != null) {
                throw new IOException("上传中断：" + writeError.getMessage(), writeError);
            }
            Map<String, Object> m = Json.parseObject(text);
            if (m != null && Boolean.FALSE.equals(m.get("ok"))) {
                throw new IOException("云机未接受上传：" + agentError(text));
            }
            return text;
        } finally {
            conn.disconnect();
        }
    }

    /** 从 agent JSON 响应里取 error 字段；解析失败就回显截断原文。 */
    public static String agentError(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "代理无响应";
        }
        Map<String, Object> m = Json.parseObject(raw);
        if (m != null && m.get("error") != null) {
            return String.valueOf(m.get("error"));
        }
        String s = raw.trim();
        return s.length() > 300 ? s.substring(0, 300) : s;
    }
}