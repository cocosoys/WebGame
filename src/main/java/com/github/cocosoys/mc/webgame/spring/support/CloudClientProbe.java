package com.github.cocosoys.mc.webgame.spring.support;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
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
     * 显式放行的信任策略（仅当 {@code cloud.probe.trust-all=true} 时使用）。
     *
     * <p>默认<b>不</b>放行：优先使用 {@code cloud.probe.trust-store} 指定的独立信任库
     * （未配置时退回 JVM 默认信任库），证书链与主机名照常校验。全部放行意味着任何能劫持
     * 内网流量的人都可以伪造一台"健康"的云机（探针只读版本号，不校验身份），所以它必须
     * 是显式开关，而不是默认行为。</p>
     */
    private static final SSLSocketFactory TRUST_ALL = buildTrustAll();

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
         * 云机上 {@code games\clients} 的绝对路径（health.paths.clients）。
         *
         * <p>给管理员"手动把大包拷进云机"用：这个路径只有云机自己算得出来
         * （{@code game_root} 可能是绝对路径、相对 exe、或默认 exe 旁的 games\），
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
        return probe(host, port, key, timeoutMs, tls, trustAll,
                trustStorePath, trustStorePassword, trustStoreType, "", "");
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
        long start = System.nanoTime();
        HttpURLConnection conn = null;
        try {
            URL url = new URL((tls ? "https://" : "http://") + bracket(host) + ":" + port + HEALTH_PATH);
            conn = (HttpURLConnection) url.openConnection();
            if (tls && conn instanceof HttpsURLConnection) {
                HttpsURLConnection https = (HttpsURLConnection) conn;
                boolean pinned = false;
                if (pinnedCertPem != null && !pinnedCertPem.trim().isEmpty()) {
                    SSLSocketFactory factory = CloudPinnedCert.factory(pinnedCertPem, pinnedSha256);
                    if (factory != null) {
                        String pin = CloudPinnedCert.normalizePin(pinnedSha256);
                        if (pin.isEmpty()) {
                            pin = CloudPinnedCert.sha256(pinnedCertPem);
                        }
                        https.setSSLSocketFactory(factory);
                        https.setHostnameVerifier(CloudPinnedCert.hostnameVerifier(pin));
                        pinned = true;
                    }
                }
                if (!pinned && trustAll) {
                    if (TRUST_ALL != null) {
                        https.setSSLSocketFactory(TRUST_ALL);
                    }
                    // 自签证书的 CN/SAN 未必等于管理员填的那个字符串（DNS 名/别名都常见）。
                    https.setHostnameVerifier(new javax.net.ssl.HostnameVerifier() {
                        @Override
                        public boolean verify(String hostname, javax.net.ssl.SSLSession session) {
                            return true;
                        }
                    });
                } else if (!pinned) {
                    SSLSocketFactory factory = CloudTrustStore.factory(
                            trustStorePath, trustStorePassword, trustStoreType);
                    if (factory != null) {
                        https.setSSLSocketFactory(factory);
                        // 不覆盖 HostnameVerifier：证书 SAN 仍必须匹配 ip/域名。
                    }
                }
                // trust-all=false 且未配置独立 truststore：不覆盖任何 SSL 设置 —— 交给 JVM 信任库。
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
            String body = readAll(conn.getInputStream());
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
            String msg = t.getClass().getSimpleName();
            if (t.getMessage() != null && !t.getMessage().isEmpty()) {
                msg = msg + ": " + t.getMessage();
            }
            // 证书问题与"网络不通"必须能分辨：前者要检查 pin/信任库，后者查网线/防火墙
            if (msg.toLowerCase(java.util.Locale.ROOT).contains("pinned certificate")) {
                msg = "TLS 证书 pin 不匹配：" + msg;
            } else if (t instanceof javax.net.ssl.SSLHandshakeException
                    || t instanceof java.security.cert.CertificateException
                    || msg.contains("PKIX")
                    || msg.toLowerCase(java.util.Locale.ROOT).contains("certificate")) {
                msg = "TLS 证书校验失败：" + msg;
            }
            closeQuietly(conn);
            return new Result(false, false, 0, "", 0, "", elapsed, msg, tls);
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
        HttpURLConnection conn = null;
        try {
            URL url = new URL((tls ? "https://" : "http://") + bracket(host) + ":" + port + OUTBOX_PATH);
            conn = (HttpURLConnection) url.openConnection();
            if (tls && conn instanceof HttpsURLConnection) {
                HttpsURLConnection https = (HttpsURLConnection) conn;
                applyTls(https, trustAll, trustStorePath, trustStorePassword, trustStoreType,
                        pinnedCertPem, pinnedSha256);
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
            String body = readAll(conn.getInputStream());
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
            String msg = t.getClass().getSimpleName();
            if (t.getMessage() != null && !t.getMessage().isEmpty()) {
                msg = msg + ": " + t.getMessage();
            }
            closeQuietly(conn);
            return new Outbox(false, 0, "", msg);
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

    /**
     * probe 与 outbox 共用的 TLS 落地：pin > trust-all > 独立/默认 truststore。
     *
     * <p>{@code throws Exception} 是透传 {@code CloudTrustStore.factory} 的声明；
     * 两个调用方都在自己的 {@code try/catch Throwable} 内，异常会落进同一条
     * “网络/证书失败”路径。</p>
     */
    private static void applyTls(HttpsURLConnection https, boolean trustAll,
                                 String trustStorePath, String trustStorePassword, String trustStoreType,
                                 String pinnedCertPem, String pinnedSha256) throws Exception {
        boolean pinned = false;
        if (pinnedCertPem != null && !pinnedCertPem.trim().isEmpty()) {
            SSLSocketFactory factory = CloudPinnedCert.factory(pinnedCertPem, pinnedSha256);
            if (factory != null) {
                String pin = CloudPinnedCert.normalizePin(pinnedSha256);
                if (pin.isEmpty()) {
                    pin = CloudPinnedCert.sha256(pinnedCertPem);
                }
                https.setSSLSocketFactory(factory);
                https.setHostnameVerifier(CloudPinnedCert.hostnameVerifier(pin));
                pinned = true;
            }
        }
        if (!pinned && trustAll) {
            if (TRUST_ALL != null) {
                https.setSSLSocketFactory(TRUST_ALL);
            }
            https.setHostnameVerifier(new javax.net.ssl.HostnameVerifier() {
                @Override
                public boolean verify(String hostname, javax.net.ssl.SSLSession session) {
                    return true;
                }
            });
        } else if (!pinned) {
            SSLSocketFactory factory = CloudTrustStore.factory(
                    trustStorePath, trustStorePassword, trustStoreType);
            if (factory != null) {
                https.setSSLSocketFactory(factory);
            }
        }
    }

    /** 全放行的信任库；初始化失败返回 null（此时 HTTPS 探测会退化为握手失败，不会静默 200）。 */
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

    private static String firstGroup(Pattern p, String body) {
        Matcher m = p.matcher(body);
        return m.find() ? m.group(1) : "";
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

    /** IPv6 字面量必须加方括号才能拼进 URL。 */
    private static String bracket(String host) {
        String h = host == null ? "" : host.trim();
        if (h.isEmpty()) {
            return "";
        }
        if (h.startsWith("[") || h.indexOf(':') < 0) {
            return h;
        }
        return "[" + h + "]";
    }

    private static String readAll(InputStream in) throws IOExceptionWrapper {
        StringBuilder sb = new StringBuilder(4096);
        try (InputStream is = in;
             BufferedReader reader = new BufferedReader(
                     new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
                if (sb.length() > 64 * 1024) {
                    break; // 自家端点不会这么大；防御性截断
                }
            }
        } catch (Throwable t) {
            throw new IOExceptionWrapper(t);
        }
        return sb.toString();
    }

    private static void closeQuietly(HttpURLConnection conn) {
        try {
            if (conn != null) {
                conn.disconnect();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 受检异常包装：readAll 只在本类内部用，避免为它写一整套 throws 声明。 */
    static final class IOExceptionWrapper extends Exception {
        IOExceptionWrapper(Throwable cause) {
            super(cause);
        }
    }
}
