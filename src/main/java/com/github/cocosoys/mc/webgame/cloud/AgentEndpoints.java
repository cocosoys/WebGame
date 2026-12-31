package com.github.cocosoys.mc.webgame.cloud;

import com.github.cocosoys.mc.webgame.WebGame;
import com.github.cocosoys.mc.webgame.spring.entity.CloudClient;

import java.net.URLEncoder;
import java.util.Locale;

/**
 * 云机会话代理（agent）控制面地址解析。
 *
 * <p>以前 {@code CloudPlayService.controlEndpoint()} 与
 * {@code CloudRuntimeServiceImpl.endpointOf()} 各自硬拼 {@code http://host:8090}。
 * #16 之后 agent 可以在同一端口同时接受 HTTP/HTTPS，这里把协议、端口、公开地址
 * 收口到一处：</p>
 * <ul>
 *   <li>{@code cloud.session-agent-scheme}（全局）或 {@code cloud.session-agent-scheme.<clientId>}：
 *       {@code http}（默认，兼容旧设备）或 {@code https}；</li>
 *   <li>{@code cloud.session-agent-port}（默认 8090）及按设备覆盖
 *       {@code cloud.session-agent-port.<clientId>}（适配 GPU 云主机自定义暴露端口）；</li>
 *   <li>{@code cloud.session-agent-public-base} 及按设备覆盖：给维护页跳转用的公网地址。</li>
 * </ul>
 */
public final class AgentEndpoints {

    private AgentEndpoints() {
    }

    public static String scheme(WebGame plugin, CloudClient c) {
        String raw = null;
        try {
            if (plugin != null && plugin.getConfig() != null) {
                if (c != null && c.getId() != null) {
                    raw = plugin.getConfig().getString("cloud.session-agent-scheme." + c.getId());
                }
                if (raw == null || raw.trim().isEmpty()) {
                    raw = plugin.getConfig().getString("cloud.session-agent-scheme", "http");
                }
            }
        } catch (Throwable ignored) {
        }
        String s = raw == null ? "http" : raw.trim().toLowerCase(Locale.ROOT);
        return "https".equals(s) ? "https" : "http";
    }

    public static int port(WebGame plugin, CloudClient c) {
        int port = 8090;
        try {
            if (plugin != null && plugin.getConfig() != null) {
                if (c != null && c.getId() != null) {
                    int per = plugin.getConfig().getInt("cloud.session-agent-port." + c.getId(), -1);
                    if (per > 0) {
                        port = per;
                    } else {
                        port = plugin.getConfig().getInt("cloud.session-agent-port", 8090);
                    }
                } else {
                    port = plugin.getConfig().getInt("cloud.session-agent-port", 8090);
                }
            }
        } catch (Throwable ignored) {
        }
        if (port <= 0 || port > 65535) {
            port = 8090;
        }
        return port;
    }

    public static DeviceEndpoint control(WebGame plugin, CloudClient c) {
        String host = c == null || c.getIp() == null ? "" : c.getIp().trim();
        return DeviceEndpoint.parse(scheme(plugin, c), host, port(plugin, c), "", DeviceEndpoint.SOURCE_DERIVED);
    }

    /** 维护页直连地址；已绑定时带上 cloud_key（URL 编码，不写日志）。 */
    public static String adminUrl(WebGame plugin, CloudClient c) {
        if (c == null) {
            return "";
        }
        String host = c.getIp() == null ? "" : c.getIp().trim();
        String base = "";
        try {
            if (plugin != null && plugin.getConfig() != null) {
                if (c.getId() != null) {
                    base = plugin.getConfig().getString("cloud.session-agent-public-base." + c.getId(), "");
                }
                if (base == null || base.trim().isEmpty()) {
                    base = plugin.getConfig().getString("cloud.session-agent-public-base", "");
                }
            }
        } catch (Throwable ignored) {
        }
        if (base == null || base.trim().isEmpty()) {
            if (host.isEmpty()) {
                return "";
            }
            base = scheme(plugin, c) + "://" + CloudHttp.bracket(host) + ":" + port(plugin, c);
        }
        base = base.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String url = base + "/admin";
        String key = c.getCloudKey() == null ? "" : c.getCloudKey().trim();
        if (!key.isEmpty()) {
            try {
                url += "?token=" + URLEncoder.encode(key, "UTF-8");
            } catch (Exception ignored) {
            }
        }
        return url;
    }

    /** 日志里只显示 scheme://host:port，不带 token。 */
    public static String displayBase(WebGame plugin, CloudClient c) {
        if (c == null) {
            return "";
        }
        String host = c.getIp() == null ? "" : c.getIp().trim();
        return scheme(plugin, c) + "://" + CloudHttp.bracket(host) + ":" + port(plugin, c);
    }
}
