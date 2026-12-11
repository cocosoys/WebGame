package com.github.cocosoys.mc.webgame.web.cloud;

import com.github.cocosoys.mc.webgame.spring.entity.CloudClient;
import com.github.cocosoys.mc.webgame.spring.support.CloudTrustStore;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 直接向 cloud-stream 发管理控制指令（不经过 session-agent）。
 *
 * <p>契约沿用 cloud-session-agent 的 StreamControl：</p>
 * <ul>
 *   <li>{@code POST /api/v1/control/game/restart?token=<cloud-key>}</li>
 *   <li>{@code Authorization: Bearer <cloud-key>}</li>
 *   <li>body 固定 {@code {}}</li>
 * </ul>
 *
 * <p>TLS 策略与健康探针一致：优先使用 {@code cloud.probe.trust-store} 独立信任库，
 * 未配置时退回 JVM 默认信任库；只有 {@code cloud.probe.trust-all=true} 才跳过证书链
 * 与主机名校验。</p>
 */
public final class CloudControlClient {

    private static final Logger LOG = Logger.getLogger(CloudControlClient.class.getName());
    private static final Pattern OK_RE = Pattern.compile("\"ok\"\\s*:\\s*(true|false)");
    private static final Pattern ERROR_RE = Pattern.compile("\"error\"\\s*:\\s*\"([^\"]*)\"");
    private static final int TIMEOUT_MS = 15_000;

    private static final SSLSocketFactory TRUST_ALL = buildTrustAll();
    private static final HostnameVerifier TRUST_ALL_HOST = new HostnameVerifier() {
        @Override
        public boolean verify(String hostname, SSLSession session) {
            return true;
        }
    };

    private CloudControlClient() {
    }

    /** 一次控制指令结果。 */
    public static final class Result {
        public final boolean ok;
        public final int httpStatus;
        public final String error;
        /**
         * 原始响应正文。
         *
         * <p>以前这里只有 ok/error，因为控制指令的正文没什么可看的（{@code {"ok":true}}）。
         * 读配置是这棵树里第一个"正文才是结果"的调用：{@code ops/config} 返回 24 个键
         * 的生效值，吞掉正文就等于没做这个接口。调用方自己决定要不要解析。</p>
         */
        public final String body;

        Result(boolean ok, int httpStatus, String error) {
            this(ok, httpStatus, error, "");
        }

        Result(boolean ok, int httpStatus, String error, String body) {
            this.ok = ok;
            this.httpStatus = httpStatus;
            this.error = error == null ? "" : error;
            this.body = body == null ? "" : body;
        }
    }

    /** 重启云机上的游戏进程（由 cloud-stream 的 control 路由执行）。 */
    public static Result restart(CloudClient c, boolean trustAll) {
        return restart(c, trustAll, "", "", "");
    }

    /**
     * 重启云机上的游戏进程；支持 WebGame 的独立 cloud-stream 信任库。
     */
    public static Result restart(CloudClient c, boolean trustAll,
                                 String trustStorePath, String trustStorePassword, String trustStoreType) {
        if (c == null) {
            return new Result(false, 0, "云机记录为空");
        }
        String ip = c.getIp() == null ? "" : c.getIp().trim();
        int port = c.getPort();
        if (ip.isEmpty() || port <= 0 || port > 65535) {
            return new Result(false, 0, "云机未配置有效 ip/port");
        }
        String key = c.getCloudKey() == null ? "" : c.getCloudKey();
        if (key.isEmpty()) {
            return new Result(false, 0, "云机未登记共享密钥");
        }
        String base = (c.isTls() ? "https://" : "http://") + bracket(ip) + ":" + port;
        return control(base, "game/restart", "{}", key,
                trustAll, trustStorePath, trustStorePassword, trustStoreType);
    }

    /**
     * 发一条任意控制指令：{@code POST <base>/api/v1/control/<action>}。
     *
     * <p>绑定要用的就是这一条：{@code binding/request} 与 {@code binding/unbind}。
     * 前者发生在云机**还没有口令**的时候，所以 {@code key} 允许为空 —— 那是整条
     * 绑定链路的入口，不是遗漏的鉴权；服务端侧同样把这段门开在未绑定窗口里。
     * 后者是"解约走推"，云机此时有口令，必须带上。</p>
     *
     * @param base  {@code http(s)://host:port}，不带路径
     * @param key   {@code X-Cloud-Key} 等价物；空串 = 不带鉴权头
     */
    public static Result control(String base, String action, String json, String key,
                                 boolean trustAll,
                                 String trustStorePath, String trustStorePassword, String trustStoreType) {
        return exchange("POST", base, action, json, key, trustAll,
                trustStorePath, trustStorePassword, trustStoreType);
    }

    /**
     * 对一台已登记的云机发控制指令（地址与口令都从记录里取）。
     *
     * <p>存在的理由只有一个：把"怎么拼 base、口令从哪来"留在这一层。让每个调用方
     * 各自拼一遍 {@code https://ip:port}，迟早出现一处忘了 isTls、一处忘了 bracket。</p>
     */
    public static Result control(CloudClient c, String action, String json,
                                 boolean trustAll,
                                 String trustStorePath, String trustStorePassword, String trustStoreType) {
        String base = baseOf(c);
        if (base == null) {
            return new Result(false, 0, baseError(c));
        }
        String key = c.getCloudKey() == null ? "" : c.getCloudKey();
        return control(base, action, json, key, trustAll,
                trustStorePath, trustStorePassword, trustStoreType);
    }

    /**
     * 读一条**只读**控制端点：{@code GET <base>/api/v1/control/<action>}。
     *
     * <p>为什么是 GET 而不是照样 POST：cloud-stream 侧把 {@code ops/config} 与
     * {@code ops/upgrade} 定义成幂等读（其余 Control 动作仍是 POST-only），会用
     * {@code GET} 去探测是运维的本能；这里跟着对面那条线走，不自己发明一套。</p>
     */
    public static Result fetch(CloudClient c, String action, boolean trustAll,
                               String trustStorePath, String trustStorePassword, String trustStoreType) {
        String base = baseOf(c);
        if (base == null) {
            return new Result(false, 0, baseError(c));
        }
        String key = c.getCloudKey() == null ? "" : c.getCloudKey();
        return exchange("GET", base, action, "", key, trustAll,
                trustStorePath, trustStorePassword, trustStoreType);
    }

    /** {@code http(s)://host:port}，配置不全时返回 null（原因见 {@link #baseError}）。 */
    private static String baseOf(CloudClient c) {
        if (c == null) {
            return null;
        }
        String ip = c.getIp() == null ? "" : c.getIp().trim();
        int port = c.getPort();
        if (ip.isEmpty() || port <= 0 || port > 65535) {
            return null;
        }
        return (c.isTls() ? "https://" : "http://") + bracket(ip) + ":" + port;
    }

    private static String baseError(CloudClient c) {
        return c == null ? "云机记录为空" : "云机未配置有效 ip/port";
    }

    private static Result exchange(String method, String base, String action, String json, String key,
                                   boolean trustAll,
                                   String trustStorePath, String trustStorePassword, String trustStoreType) {
        if (base == null || base.trim().isEmpty()) {
            return new Result(false, 0, "地址为空");
        }
        String root = base.trim();
        while (root.endsWith("/")) {
            root = root.substring(0, root.length() - 1);
        }
        HttpURLConnection conn = null;
        try {
            String url = root + "/api/v1/control/" + action;
            conn = (HttpURLConnection) new URL(url).openConnection();
            if (conn instanceof HttpsURLConnection && trustAll) {
                HttpsURLConnection https = (HttpsURLConnection) conn;
                if (TRUST_ALL != null) {
                    https.setSSLSocketFactory(TRUST_ALL);
                }
                https.setHostnameVerifier(TRUST_ALL_HOST);
            } else if (conn instanceof HttpsURLConnection) {
                SSLSocketFactory factory = CloudTrustStore.factory(
                        trustStorePath, trustStorePassword, trustStoreType);
                if (factory != null) {
                    ((HttpsURLConnection) conn).setSSLSocketFactory(factory);
                    // 不覆盖主机名校验：证书 SAN 必须匹配云机地址。
                }
            }
            boolean get = "GET".equals(method);
            conn.setRequestMethod(get ? "GET" : "POST");
            conn.setConnectTimeout(5_000);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setInstanceFollowRedirects(false);
            if (key != null && !key.trim().isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + key.trim());
                conn.setRequestProperty("X-Cloud-Key", key.trim());
            }
            // GET 不能带输出流：`setDoOutput(true)` 会把方法悄悄改回 POST，
            // 而对面那条线是"GET 只读、POST 才写"。这是一个很容易只在真机上
            // 才暴露的坑（本地看着成功，实际动词已经变了）。
            if (!get) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                byte[] bytes = (json == null || json.isEmpty() ? "{}" : json)
                        .getBytes(StandardCharsets.UTF_8);
                conn.setRequestProperty("Content-Length", String.valueOf(bytes.length));
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(bytes);
                }
            }
            int code = conn.getResponseCode();
            String body = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            if (code < 200 || code >= 300) {
                return new Result(false, code, "HTTP " + code + (body.isEmpty() ? "" : "：" + body), body);
            }
            String err = group(ERROR_RE, body);
            String okFlag = group(OK_RE, body);
            if ("false".equals(okFlag)) {
                return new Result(false, code, err.isEmpty() ? "控制端返回 ok=false" : err, body);
            }
            if (!err.isEmpty()) {
                return new Result(false, code, err, body);
            }
            return new Result(true, code, "", body);
        } catch (Throwable t) {
            String msg = t.getClass().getSimpleName();
            if (t.getMessage() != null && !t.getMessage().isEmpty()) {
                msg += ": " + t.getMessage();
            }
            if (msg.contains("PKIX") || msg.toLowerCase(java.util.Locale.ROOT).contains("certificate")) {
                msg = "TLS 证书校验失败：" + msg;
            }
            LOG.log(Level.FINE, "云机控制指令失败: " + msg);
            return new Result(false, 0, msg);
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) {
            return "";
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream is = in) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 64 * 1024) {
                    break;
                }
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String group(Pattern p, String body) {
        Matcher m = p.matcher(body == null ? "" : body);
        return m.find() ? m.group(1) : "";
    }

    private static String bracket(String host) {
        if (host.startsWith("[") || host.indexOf(':') < 0) {
            return host;
        }
        return "[" + host + "]";
    }

    private static SSLSocketFactory buildTrustAll() {
        try {
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{new X509TrustManager() {
                @Override
                public void checkClientTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public void checkServerTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            }}, new SecureRandom());
            return ctx.getSocketFactory();
        } catch (Throwable t) {
            return null;
        }
    }
}
