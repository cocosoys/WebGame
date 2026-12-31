package com.github.cocosoys.mc.webgame.spring.support;

import com.github.cocosoys.mc.webgame.cloud.CloudHttp;

import javax.net.ssl.HttpsURLConnection;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 云游戏客户端健康探针：{@code GET http(s)://<ip>:<port>/api/v1/health}。
 *
 * <p>协议依据（cloud-stream / stream-server）：HTTP 路由里 {@code Route::Health} 对应
 * {@code /api/v1/health}，载荷含 {@code ok / verdict / server{version,uptime_s,listen}}；
 * 若客户端配置了 {@code auth_token}，该端点要求凭证，头部形态为
 * {@code Authorization: Bearer <token>}（同一份 {@code auth_token} 即本插件记录里的
 * X-Cloud-Key）。</p>
 *
 * <p>刻意不引入 JSON 库：Spigot 运行时不保证 gson 在 WebGame 的编译类路径上，而这里
 * 只需读 5 个固定字段，用正则从自家服务端的固定输出里取值即可；解析失败不影响
 * “网络可达”这一结论（状态仍可判 online）。</p>
 */
public final class CloudClientProbe {

    /** 固定路径：cloud-stream 的健康端点。 */
    private static final String HEALTH_PATH = "/api/v1/health";

    /** P2：云机本地 outbox，服务端主动取走"启动报到"。 */
    private static final String OUTBOX_PATH = "/api/v1/report/outbox";

    private static final Pattern P_REPORT_REV = Pattern.compile("\"rev\"\\s*:\\s*(\\d+)");

    /**
     * TLS 应用（trust-all 的 SSLContext / HostnameVerifier、按设备证书 pin、独立信任库）统一在
     * {@link CloudTls#apply(HttpsURLConnection, CloudTlsConfig, String, String)}，本类不再自带一份。
     */

    private static final Pattern P_VERSION = Pattern.compile("\"version\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern P_UPTIME = Pattern.compile("\"uptime_s\"\\s*:\\s*(\\d+)");
    private static final Pattern P_LISTEN = Pattern.compile("\"listen\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern P_OK = Pattern.compile("\"ok\"\\s*:\\s*(true|false)");
    /** `paths` 整块（内部无嵌套对象），见 {@link #clientRootOf}。 */
    private static final Pattern P_PATHS = Pattern.compile("\"paths\"\\s*:\\s*\\{([^}]*)\\}");
    private static final Pattern P_PATHS_CLIENTS = Pattern.compile("\"clients\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");

    private CloudClientProbe() {
    }

    /**
     * 一次探测结果。
     *
     * <ul>
     *   <li>{@link #reachable}：TCP/HTTP 层是否连上（false=拒绝/超时/DNS 失败）；
     *   <li>{@link #authorized}：是否通过凭证（401/403 为 false，区别于不可达）；
     *   <li>{@link #version / #uptimeSeconds / #listen}：客户端自报信息（可能为空）。
     * </ul>
     */
    public static final class Result {

        public final boolean reachable;
        public final boolean authorized;
        public final int httpStatus;
        public final String version;
        public final long uptimeSeconds;
        public final String listen;
        public final long latencyMs;
        public final String error;
        /** 本次结果是不是走 HTTPS 拿到的。 */
        public final boolean tls;
        /**
         * 云机上 {@code resources\game\minecraft\clients} 的绝对路径（health.paths.clients）。
         * 旧版本默认 {@code games\clients} 已不再兼容（2026-12-31 统一资源目录）。
         *
         * <p>给管理员"手动把大包拷进云机"用：这个路径只有云机自己算得出来
         * （{@code game_root} 可能是绝对路径、相对 exe、或默认 exe 旁的 resources\game\minecraft），
         * 服务端不许猜。为空表示云机没报（旧版本）或解析失败 —— 此时前端只说
         * "自行投放"，不给路径。</p>
         */
        public final String clientRoot;

        Result(boolean reachable, boolean authorized, int httpStatus, String version,
               long uptimeSeconds, String listen, long latencyMs, String error) {
            this(reachable, authorized, httpStatus, version, uptimeSeconds, listen, latencyMs, error, false);
        }

        Result(boolean reachable, boolean authorized, int httpStatus, String version,
               long uptimeSeconds, String listen, long latencyMs, String error, boolean tls) {
            this(reachable, authorized, httpStatus, version, uptimeSeconds, listen, latencyMs, error, tls, "");
        }

        Result(boolean reachable, boolean authorized, int httpStatus, String version,
               long uptimeSeconds, String listen, long latencyMs, String error, boolean tls,
               String clientRoot) {
            this.reachable = reachable;
            this.authorized = authorized;
            this.httpStatus = httpStatus;
            this.version = version == null ? "" : version;
            this.uptimeSeconds = Math.max(0L, uptimeSeconds);
            this.listen = listen == null ? "" : listen;
            this.latencyMs = Math.max(0L, latencyMs);
            this.error = error == null ? "" : error;
            this.tls = tls;
            this.clientRoot = clientRoot == null ? "" : clientRoot;
        }
    }

    public static Result probe(String host, int port, String key, int timeoutMs) {
        return probe(host, port, key, timeoutMs, false, false);
    }

    public static Result probe(String host, int port, String key, int timeoutMs, boolean tls) {
        return probe(host, port, key, timeoutMs, tls, false);
    }

    /**
     * 探测一台设备。
     *
     * @param host      设备 IP 或主机名（IPv6 自动加方括号）
     * @param port      端口（同一端口先嗅探后握手，http/https 只是 scheme 不同）
     * @param key       共享密钥（空=不带凭证；空密钥只在客户端未配置 auth_token 时才会 200）
     * @param timeoutMs 连接/读取超时（毫秒）
     * @param tls       true = 走 HTTPS
     * @param trustAll  true = 跳过证书链与主机名校验（仅 {@code cloud.probe.trust-all=true}）
     */
    /**
     * 一次探测：不启用独立 truststore（沿用旧行为，由 JVM 默认信任库校验）。
     */
    public static Result probe(String host, int port, String key, int timeoutMs, boolean tls, boolean trustAll) {
        return probe(host, port, key, timeoutMs, tls, trustAll, "", "", "");
    }

    /**
     * 一次探测。
     *
     * @param trustStorePath     独立 truststore 绝对路径；空=沿用 JVM 默认信任库
     * @param trustStorePassword truststore 口令
     * @param trustStoreType     JKS / PKCS12
     */
    public static Result probe(String host, int port, String key, int timeoutMs, boolean tls, boolean trustAll,
                               String trustStorePath, String trustStorePassword, String trustStoreType) {
        return probe(host, port, key, timeoutMs, tls,
                new CloudTlsConfig(trustAll, trustStorePath, trustStorePassword, trustStoreType),
                "", "");
    }

    /**
     * 一次探测，带按设备证书 pin。
     *
     * @param pinnedCertPem 该设备上报时登记的证书 PEM；空=没有 pin，走旧信任库
     * @param pinnedSha256  该设备上报时登记的 DER SHA-256；空=从 PEM 现算
     */
    public static Result probe(String host, int port, String key, int timeoutMs, boolean tls, boolean trustAll,
                               String trustStorePath, String trustStorePassword, String trustStoreType,
                               String pinnedCertPem, String pinnedSha256) {
        return probe(host, port, key, timeoutMs, tls,
                new CloudTlsConfig(trustAll, trustStorePath, trustStorePassword, trustStoreType),
                pinnedCertPem, pinnedSha256);
    }

    /**
     * 一次探测（调用方直接传共享的 {@link CloudTlsConfig}）。
     *
     * @param tlsConfig 出站 TLS 策略（trust-all / 独立 truststore）；null 按默认策略处理
     */
    public static Result probe(String host, int port, String key, int timeoutMs, boolean tls,
                               CloudTlsConfig tlsConfig, String pinnedCertPem, String pinnedSha256) {
        long start = System.nanoTime();
        HttpURLConnection conn = null;
        try {
            URL url = new URL((tls ? "https://" : "http://") + CloudHttp.bracket(host) + ":" + port + HEALTH_PATH);
            conn = (HttpURLConnection) url.openConnection();
            if (tls && conn instanceof HttpsURLConnection) {
                CloudTls.apply((HttpsURLConnection) conn, tlsConfig, pinnedCertPem, pinnedSha256);
            }
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            // 禁止跟随重定向：避免管理员输入的地址把服务器带去任意目标（SSRF 收敛）。
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("Accept", "application/json");
            if (key != null && !key.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + key);
            }
            int code = conn.getResponseCode();
            long elapsed = (System.nanoTime() - start) / 1_000_000L;
            if (code == 401 || code == 403) {
                closeQuietly(conn);
                return new Result(true, false, code, "", 0, "", elapsed, "HTTP " + code, tls);
            }
            if (code != 200) {
                closeQuietly(conn);
                return new Result(true, true, code, "", 0, "", elapsed, "HTTP " + code, tls);
            }
            String body = CloudHttp.readAll(conn.getInputStream(), CloudHttp.DEFAULT_MAX_BYTES);
            long up = 0L;
            Matcher mu = P_UPTIME.matcher(body);
            if (mu.find()) {
                try {
                    up = Long.parseLong(mu.group(1));
                } catch (NumberFormatException ignored) {
                }
            }
            String version = firstGroup(P_VERSION, body);
            String listen = firstGroup(P_LISTEN, body);
            boolean okFlag = "true".equals(firstGroup(P_OK, body));
            String clientRoot = clientRootOf(body);
            return new Result(true, true, code, version, up, listen, elapsed,
                    okFlag ? "" : "health.ok=false", tls, clientRoot);
        } catch (Throwable t) {
            long elapsed = (System.nanoTime() - start) / 1_000_000L;
            closeQuietly(conn);
            return new Result(false, false, 0, "", 0, "", elapsed, CloudTls.errorSummary(t), tls);
        }
    }

    /**
     * P2：取走云机本地 outbox 里的「启动报到」（{@code GET /api/v1/report/outbox}）。
     *
     * <p>方向反转的落点：云机不再往服务器 POST（强制 HTTPS 的 1.20.1 环境会 426），
     * 改由服务端在自己这一侧、用<b>同一套 TLS 设置</b>（独立 truststore / 按设备
     * cert pin / 可选 trust-all）去取。因此公网部署时所有证书问题都留在服务器侧，
     * 云机出站零 TLS 依赖。</p>
     *
     * <p>响应契约：{@code {"rev":N,"report":{...}}}；{@code report} 为 {@code null}
     * 表示云机还没写过报到，本次不处理。</p>
     */
    public static final class Outbox {
        /** 200 且解析出 rev 才算取到（401/403/非 200 都返回 false，由调用方决定是否算健康失败）。 */
        public final boolean ok;
        /** 云机侧单调递增的版本号；只有比已处理的更大才需要重新登记。 */
        public final long rev;
        /** {@code report} 对象的原文 JSON（可能为空串）。 */
        public final String json;
        public final String error;

        Outbox(boolean ok, long rev, String json, String error) {
            this.ok = ok;
            this.rev = Math.max(0L, rev);
            this.json = json == null ? "" : json;
            this.error = error == null ? "" : error;
        }
    }

    /**
     * 取一次 outbox。参数与 {@link #probe} 完全对齐，便于复用同一份 TLS 配置。
     */
    public static Outbox fetchOutbox(String host, int port, String key, int timeoutMs, boolean tls, boolean trustAll,
                                     String trustStorePath, String trustStorePassword, String trustStoreType,
                                     String pinnedCertPem, String pinnedSha256) {
        return fetchOutbox(host, port, key, timeoutMs, tls,
                new CloudTlsConfig(trustAll, trustStorePath, trustStorePassword, trustStoreType),
                pinnedCertPem, pinnedSha256);
    }

    /** 取一次 outbox（调用方直接传共享的 {@link CloudTlsConfig}）。 */
    public static Outbox fetchOutbox(String host, int port, String key, int timeoutMs, boolean tls,
                                     CloudTlsConfig tlsConfig, String pinnedCertPem, String pinnedSha256) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL((tls ? "https://" : "http://") + CloudHttp.bracket(host) + ":" + port + OUTBOX_PATH);
            conn = (HttpURLConnection) url.openConnection();
            if (tls && conn instanceof HttpsURLConnection) {
                CloudTls.apply((HttpsURLConnection) conn, tlsConfig, pinnedCertPem, pinnedSha256);
            }
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("Accept", "application/json");
            if (key != null && !key.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + key);
            }
            int code = conn.getResponseCode();
            if (code != 200) {
                closeQuietly(conn);
                return new Outbox(false, 0, "", "HTTP " + code);
            }
            String body = CloudHttp.readAll(conn.getInputStream(), CloudHttp.DEFAULT_MAX_BYTES);
            String revText = firstGroup(P_REPORT_REV, body);
            long rev = 0L;
            if (!revText.isEmpty()) {
                try {
                    rev = Long.parseLong(revText);
                } catch (NumberFormatException ignored) {
                }
            }
            String report = reportSlice(body);
            closeQuietly(conn);
            return new Outbox(true, rev, report, "");
        } catch (Throwable t) {
            closeQuietly(conn);
            return new Outbox(false, 0, "", CloudTls.errorSummary(t));
        }
    }

    /**
     * 从 {@code {"rev":N,"report":{...}}} 里切出 {@code report} 对象原文。
     *
     * <p>刻意不做通用 JSON 解析：report 是扁平对象，切出子串交给
     * {@code DeviceReport} 的字段级读取即可；{@code null} 返回空串。</p>
     */
    private static String reportSlice(String body) {
        int key = body.indexOf("\"report\"");
        if (key < 0) {
            return "";
        }
        int start = body.indexOf('{', key + 8);
        if (start < 0) {
            return "";
        }
        int end = body.lastIndexOf('}');
        if (end <= start) {
            return "";
        }
        return body.substring(start, end).trim();
    }

    private static String firstGroup(Pattern p, String body) {
        return CloudHttp.firstGroup(p, body);
    }

    /**
     * 从 health 里抠出 {@code paths.clients}（#126）。
     *
     * <p>必须先切出 {@code "paths":{...}} 这一段再找 {@code "clients"}：顶层还有一个
     * 同名键 {@code "clients":{count,items}}（那是串流会话数），直接搜第一个
     * {@code "clients"} 会拿到对象而不是路径。paths 内部没有嵌套对象，所以按
     * {@code [^}]*} 切块是安全的；万一哪天 paths 里加了嵌套，这里只会取不到而不会
     * 取错（返回空串，前端就只说"自行投放"不给路径）。</p>
     */
    private static String clientRootOf(String body) {
        Matcher block = P_PATHS.matcher(body);
        if (!block.find()) {
            return "";
        }
        Matcher m = P_PATHS_CLIENTS.matcher(block.group(1));
        if (!m.find()) {
            return "";
        }
        // JSON 里的 Windows 路径是 `C:\\Program Files\\...`，这里还原成单反斜杠，
        // 否则前端会把它当"两个斜杠"展示，管理员照着抄会走空。
        return m.group(1).replace("\\\\", "\\").replace("\\\"", "\"").replace("\\/", "/");
    }

    private static void closeQuietly(HttpURLConnection conn) {
        try {
            if (conn != null) {
                conn.disconnect();
            }
        } catch (Throwable ignored) {
        }
    }
}
