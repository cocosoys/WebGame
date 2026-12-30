package com.github.cocosoys.mc.webgame.config;

import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * WebGame 的可维护配置（对应 config.yml）。
 *
 * <p>这里只保留管理员真正需要调整的运行参数。页面路径、WS 路径、回环地址、
 * 协议范围、数据后端、默认客户端、制品序号等都属于代码常量或由数据推导，
 * 不再进入 config.yml；玩家自选开关由管理员在这里控制。</p>
 */
public final class WebGameConfig {

    /** SOYS WebRegistry 对附属插件页面自动补充的固定前缀。 */
    public static final String WEB_PLUGIN_PREFIX = "/web/plugins/WebGame";
    /** 游戏页面固定挂载路径（相对 WEB_PLUGIN_PREFIX）。 */
    public static final String PAGE_PATH = "/eagler/";
    /** WebSocket 隧道固定入口路径。 */
    public static final String WS_PATH = "/eagler";
    /** 同机隧道的固定回环地址。 */
    public static final String LOOPBACK_HOST = "127.0.0.1";
    /** EaglerX 握手协议支持范围固定值（V3 与 V4 均支持）。 */
    public static final boolean ALLOW_EAGLER_V3 = true;
    public static final boolean ALLOW_EAGLER_V4 = true;
    /** 服务端 MC 协议版本固定范围（1.12.2 = 340）。 */
    public static final int MIN_MC_PROTOCOL = 340;
    public static final int MAX_MC_PROTOCOL = 340;

    private final JavaPlugin plugin;
    private final boolean autoJoinEnabled;
    private final String defaultUsername;
    private final String serverBrand;
    private final int maxConnectionsPerDevice;
    /** public-base 只告警一次：status 是轮询接口，坏值不能每 5 秒刷一条日志。 */
    private boolean publicBaseWarned;

    public WebGameConfig(JavaPlugin plugin) {
        this.plugin = plugin;
        FileConfiguration c = plugin.getConfig();
        this.autoJoinEnabled = c.getBoolean("auto-join.enabled", true);
        this.defaultUsername = c.getString("auto-join.default-username", "WebPlayer").trim();
        this.serverBrand = c.getString("tunnel.server-brand", "WebGame").trim();
        this.maxConnectionsPerDevice = Math.max(1, c.getInt("tunnel.max-connections-per-device", 2));
    }

    /**
     * 对外展示地址：优先 server.properties 的 server-ip；未配置或监听全部网卡时，
     * 自动挑本机一个非回环 IPv4（如 192.168.59.129），不再直接回退 127.0.0.1。
     *
     * <p>为什么不直接 127.0.0.1：绑定回调（云机 → {@code http://<本机>:<port>}）、
     * 进服目标（云机客户端该连哪个 host）和页面地址都取自这里；落成 127.0.0.1 时
     * 管理员首次绑定会"发出去了却回不来"，看起来像插件坏了。</p>
     */
    public String getPublicHost() {
        String ip = plugin.getServer().getIp();
        if (ip != null) {
            ip = ip.trim();
            if (!ip.isEmpty() && !"0.0.0.0".equals(ip) && !"::".equals(ip)) {
                return ip;
            }
        }
        String detected = detectLanIpv4();
        return detected.isEmpty() ? "127.0.0.1" : detected;
    }

    /**
     * 探测本机可供局域网访问的 IPv4：
     * 1) 先让系统按路由挑主出口源地址（UDP connect 只选路不发包，最接近"别人从外面怎么找我"）；
     * 2) 取不到就枚举网卡，优先私有地址（site-local），排除回环/链路本地/未启用网卡；
     * 3) 都没有才返回空串，由调用方回退 127.0.0.1。
     */
    static String detectLanIpv4() {
        try (java.net.DatagramSocket sock = new java.net.DatagramSocket()) {
            sock.connect(java.net.InetAddress.getByAddress(
                    new byte[]{10, (byte) 255, (byte) 255, (byte) 255}), 1);
            java.net.InetAddress local = sock.getLocalAddress();
            if (local instanceof java.net.Inet4Address
                    && !local.isLoopbackAddress() && !local.isAnyLocalAddress()
                    && !local.isLinkLocalAddress()) {
                return local.getHostAddress();
            }
        } catch (Throwable ignored) {
            // 无路由/无网络：走网卡枚举
        }
        String other = "";
        try {
            java.util.Enumeration<java.net.NetworkInterface> nics =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (nics != null && nics.hasMoreElements()) {
                java.net.NetworkInterface nic = nics.nextElement();
                try {
                    if (!nic.isUp() || nic.isLoopback()) {
                        continue;
                    }
                } catch (Throwable ignored) {
                    continue;
                }
                java.util.Enumeration<java.net.InetAddress> addrs = nic.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    java.net.InetAddress addr = addrs.nextElement();
                    if (!(addr instanceof java.net.Inet4Address)
                            || addr.isLoopbackAddress() || addr.isAnyLocalAddress()
                            || addr.isLinkLocalAddress()) {
                        continue;
                    }
                    if (addr.isSiteLocalAddress()) {
                        return addr.getHostAddress();
                    }
                    if (other.isEmpty()) {
                        other = addr.getHostAddress();
                    }
                }
            }
        } catch (Throwable ignored) {
            // 网卡枚举失败：回退 127.0.0.1
        }
        return other;
    }

    /** 对外端口固定跟随 server.properties 的 server-port。 */
    public int getPublicPort(int serverPort) {
        return serverPort;
    }

    /**
     * {@code tunnel.public-base}（可选）：对外访问基址，形如
     * {@code https://game.example.com}、{@code https://25574-xxxx.e2b.app}。
     *
     * <p>用于"对外域名与内网监听不一致"的场景（反代、CDN、云沙箱）。留空即回退
     * {@code server-ip:server-port}；server-ip 未填（监听全部网卡）时自动探测本机
     * 内网 IPv4（见 {@link #getPublicHost()}），都取不到才兜底 127.0.0.1——
     * 所以直连/内网机器不用填任何东西。</p>
     */
    public String getPublicBase() {
        String raw = plugin.getConfig().getString("tunnel.public-base", "");
        return raw == null ? "" : raw.trim();
    }

    /**
     * 对外 origin：{@code scheme://host[:port]}。
     *
     * <p>只用于"告诉玩家和管理端的地址"。它<b>不参与</b>后端连接、回环连接与监听绑定，
     * 填错也不会把服务端流量引向内网；最坏情况只是页面上贴出的地址不可达。</p>
     */
    public String getPublicOrigin(int serverPort) {
        String raw = getPublicBase();
        String fallbackScheme = soysHttpsRequired() ? "https" : "http";
        String fallback = fallbackScheme + "://" + getPublicHost() + ":" + serverPort;
        if (raw.isEmpty()) {
            return fallback;
        }
        java.net.URI uri;
        try {
            uri = new java.net.URI(raw);
        } catch (Throwable t) {
            warnPublicBase(raw, "不是合法的 URI（" + t.getMessage() + "）", fallback);
            return fallback;
        }
        String scheme = uri.getScheme();
        if (scheme == null
                || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            warnPublicBase(raw, "scheme 必须是 http 或 https", fallback);
            return fallback;
        }
        String host = uri.getHost();
        if (host == null || host.isEmpty()) {
            warnPublicBase(raw, "缺少主机名", fallback);
            return fallback;
        }
        String lower = scheme.toLowerCase(java.util.Locale.ROOT);
        boolean tls = "https".equals(lower);
        int port = uri.getPort();
        if (port <= 0) {
            port = tls ? 443 : 80;
        }
        String path = uri.getPath();
        if (path != null && !path.isEmpty() && !"/".equals(path)) {
            // 页面与 WS 路径都是绝对路径：带前缀会拼出 /xxx/web/plugins/... 这种不存在的地址
            warnPublicBase(raw, "路径部分被忽略（页面与 WS 路径固定为绝对路径）", null);
        }
        boolean defaultPort = (tls && port == 443) || (!tls && port == 80);
        return lower + "://" + host + (defaultPort ? "" : ":" + port);
    }

    /**
     * 未填 {@code tunnel.public-base} 时，对外协议跟随 SOYS 网关的 TLS 策略：
     * 同端口 TLS（{@code gateway/https.yml} enabled）且强制 HTTPS（{@code gateway/policies/tls.yml}
     * enabled）开启时，明文 HTTP 会被网关回 426 Upgrade Required，这里必须回退到 https，
     * 否则绑定回调与配置拉取都会撞 426（云机 {@code binding.rs} 据此走 TLS 客户端）。
     */
    private boolean soysHttpsRequired() {
        try {
            java.io.File dataFolder = plugin.getDataFolder();
            if (dataFolder == null || dataFolder.getParentFile() == null) {
                return false;
            }
            java.io.File gateway = new java.io.File(dataFolder.getParentFile(), "SOYSHTTPOverMC/gateway");
            return yamlEnabled(new java.io.File(gateway, "https.yml"))
                    && yamlEnabled(new java.io.File(gateway, "policies/tls.yml"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 读取网关 yml 顶层 enabled 布尔值；文件缺失或解析失败一律按 false。 */
    private static boolean yamlEnabled(java.io.File file) {
        if (file == null || !file.isFile()) {
            return false;
        }
        try {
            for (String line : java.nio.file.Files.readAllLines(
                    file.toPath(), java.nio.charset.StandardCharsets.UTF_8)) {
                String s = line.trim();
                if (s.isEmpty() || s.startsWith("#")) {
                    continue;
                }
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("^enabled\\s*:\\s*([^#\\s]+)")
                        .matcher(s);
                if (m.find()) {
                    return "true".equalsIgnoreCase(m.group(1));
                }
            }
        } catch (Throwable ignored) {
            // 读不到按未启用处理
        }
        return false;
    }

    /** 对外 WS 地址：scheme 随 public-base 走（https→wss），留空则沿用 http→ws。 */
    public String getPublicWsUrl(int serverPort) {
        String origin = getPublicOrigin(serverPort);
        String ws = origin.startsWith("https://")
                ? "wss://" + origin.substring("https://".length())
                : "ws://" + origin.substring("http://".length());
        return ws + WS_PATH;
    }

    /** 对外游戏页地址（绝对 URL，供 ERP 直接复制给玩家）。 */
    public String getPublicPageUrl(int serverPort) {
        return getPublicOrigin(serverPort) + WEB_PLUGIN_PREFIX + PAGE_PATH;
    }

    /** public-base 有问题只告警一次，并把"回退到了什么"写进日志，便于现场判断。 */
    private void warnPublicBase(String raw, String reason, String fallback) {
        if (publicBaseWarned) {
            return;
        }
        publicBaseWarned = true;
        plugin.getLogger().warning("tunnel.public-base 无效（" + raw + "）：" + reason
                + (fallback == null ? "" : "，对外地址已回退 " + fallback)
                + "；页面内部仍按访问域名自适应，进服不受影响。");
    }

    public String getWsPath() {
        return WS_PATH;
    }

    /** 游戏页面挂载路径，固定 /eagler/。 */
    public String getPagePath() {
        return PAGE_PATH;
    }

    /** 完整访问 URL（如 /web/plugins/WebGame/eagler/）。 */
    public String getPageFullUrl() {
        return WEB_PLUGIN_PREFIX + PAGE_PATH;
    }

    public boolean isAutoJoinEnabled() {
        return autoJoinEnabled;
    }

    public String getDefaultUsername() {
        return defaultUsername.isEmpty() ? "WebPlayer" : defaultUsername;
    }

    public String getLoopbackHost() {
        return LOOPBACK_HOST;
    }

    /** 回环端口固定跟随 server-port。 */
    public int getLoopbackPort(int serverPort) {
        return serverPort;
    }

    public boolean isAllowV3() {
        return ALLOW_EAGLER_V3;
    }

    public boolean isAllowV4() {
        return ALLOW_EAGLER_V4;
    }

    public int getMinMcProtocol() {
        return MIN_MC_PROTOCOL;
    }

    public int getMaxMcProtocol() {
        return MAX_MC_PROTOCOL;
    }

    public String getServerBrand() {
        return serverBrand.isEmpty() ? "WebGame" : serverBrand;
    }

    /** SERVER_VERSION 帧中的版本直接取插件自身版本，不再单独配置。 */
    public String getServerVersion() {
        String version = plugin.getDescription() == null ? "" : plugin.getDescription().getVersion();
        return version == null || version.trim().isEmpty() ? "1.0.0" : version.trim();
    }

    /** 同一设备（按来源 IP）最多同时进入游戏的浏览器会话数，默认 2。 */
    public int getMaxConnectionsPerDevice() {
        return maxConnectionsPerDevice;
    }

    /** 是否允许玩家在 /eagler/ 选择页自行选择客户端版本。 */
    public boolean isEaglerAllowPlayerSelect() {
        return plugin.getConfig().getBoolean("eagler.allow-player-select", true);
    }

    /**
     * 已退役但仍可能被书签、旧页面、浏览器缓存访问的版本路径。
     *
     * <p>这些路径统一登记成「跳转到当前版本」的过渡页，而不是 404：客户端页面
     * 一旦 404，玩家看到的是 {@code Handshake timed out}，根本不知道是版本没了。</p>
     */
    public java.util.List<String> getLegacyVersionPaths() {
        java.util.List<String> configured =
                plugin.getConfig().getStringList("eagler.legacy-version-paths");
        java.util.List<String> out = new java.util.ArrayList<>();
        java.util.List<String> source = configured == null || configured.isEmpty()
                ? DEFAULT_LEGACY_VERSION_PATHS : configured;
        for (String s : source) {
            if (s == null) {
                continue;
            }
            String n = s.trim();
            // 只接受单段路径，避免手工配置写出 /eagler/a/b 这种会顶掉别的东西的条目
            if (!n.isEmpty() && n.indexOf('/') < 0 && !out.contains(n)) {
                out.add(n);
            }
        }
        return out;
    }

    /** 默认的退役版本路径（Eagler 常见历史版本号）。 */
    private static final java.util.List<String> DEFAULT_LEGACY_VERSION_PATHS =
            java.util.Collections.unmodifiableList(java.util.Arrays.asList(
                    "1.12.2", "1.12.1", "1.12", "1.11.2", "1.10.2", "1.9.4",
                    "1.8.9", "1.8.8", "1.8", "1.7.10", "1.5.2", "1.16.5", "latest"));

    /** 是否允许 ERP 在下发本地制品前弹窗选择下发方式（方案 A 推送 / 方案 B 临时下载链接）。默认关闭。 */
    public boolean isCloudDeployAllowSelectMethod() {
        return plugin.getConfig().getBoolean("cloud.deploy.allow-select-method", false);
    }

    /** 方案 B 临时下载链接有效期（秒），默认 900，限制在 30–3600。 */
    public int getCloudDeployTempUrlTtlSeconds() {
        int n = plugin.getConfig().getInt("cloud.deploy.temp-url-ttl-seconds", 900);
        return Math.max(30, Math.min(3600, n));
    }

    /** 是否允许玩家在 /cloud/ 选择页自行选择云游戏设备。 */
    public boolean isCloudAllowPlayerSelect() {
        return plugin.getConfig().getBoolean("cloud.allow-player-select", true);
    }

    /** 写回 eagler.allow-player-select；ERP 保存后立即生效，并在 config.yml 持久化。 */
    public void setEaglerAllowPlayerSelect(boolean allow) {
        plugin.getConfig().set("eagler.allow-player-select", allow);
        plugin.saveConfig();
    }

    /** 写回 cloud.allow-player-select；ERP 保存后立即生效，并在 config.yml 持久化。 */
    public void setCloudAllowPlayerSelect(boolean allow) {
        plugin.getConfig().set("cloud.allow-player-select", allow);
        plugin.saveConfig();
    }
}
