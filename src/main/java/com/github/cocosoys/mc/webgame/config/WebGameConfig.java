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

    public WebGameConfig(JavaPlugin plugin) {
        this.plugin = plugin;
        FileConfiguration c = plugin.getConfig();
        this.autoJoinEnabled = c.getBoolean("auto-join.enabled", true);
        this.defaultUsername = c.getString("auto-join.default-username", "WebPlayer").trim();
        this.serverBrand = c.getString("tunnel.server-brand", "WebGame").trim();
        this.maxConnectionsPerDevice = Math.max(1, c.getInt("tunnel.max-connections-per-device", 2));
    }

    /** 对外展示地址：优先 server-ip；未配置或监听全部网卡时回退 127.0.0.1。 */
    public String getPublicHost() {
        String ip = plugin.getServer().getIp();
        if (ip == null || ip.trim().isEmpty() || "0.0.0.0".equals(ip.trim())) {
            return "127.0.0.1";
        }
        return ip.trim();
    }

    /** 对外端口固定跟随 server.properties 的 server-port。 */
    public int getPublicPort(int serverPort) {
        return serverPort;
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
