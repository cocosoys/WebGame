package com.github.cocosoys.mc.webgame.spring.impl;

import com.github.cocosoys.mc.soyshttpovermc.util.AjaxResult;
import com.github.cocosoys.mc.webgame.WebGame;
import com.github.cocosoys.mc.webgame.config.WebGameConfig;
import com.github.cocosoys.mc.webgame.spring.entity.vo.WebGameStatusVo;
import com.github.cocosoys.mc.webgame.spring.service.WebGameStatusService;
import com.github.cocosoys.mc.webgame.web.ws.WsFrameHandler;
import com.github.cocosoys.mc.webgame.web.ws.WsGateway;
import org.bukkit.Bukkit;

import java.util.List;

/**
 * 运行状态实现：全部取自运行期对象（插件实例 + 网关 + Bukkit），不读数据库。
 */
public class WebGameStatusServiceImpl implements WebGameStatusService {

    private final WebGame plugin;

    public WebGameStatusServiceImpl(WebGame plugin) {
        this.plugin = plugin;
    }

    @Override
    public AjaxResult overview() {
        try {
            WebGameStatusVo vo = new WebGameStatusVo();
            WebGameConfig cfg = plugin.getWebGameConfig();
            WsGateway gateway = plugin.getWsGateway();
            int serverPort = plugin.getServer().getPort();

            vo.setEnabled(plugin.isEnabled());
            vo.setUptimeSeconds(plugin.getUptimeSeconds());
            vo.setPluginVersion(plugin.getDescription().getVersion());
            vo.setServerPort(serverPort);
            applyPublicAddress(vo, cfg, serverPort);
            vo.setPageUrl(cfg.getPublicPageUrl(serverPort));
            vo.setOnlinePlayers(com.github.cocosoys.mc.webgame.util.OnlinePlayers.get().size());

            if (gateway != null) {
                vo.setWsPath(gateway.getWsPath());
                vo.setMaxConnectionsPerDevice(gateway.getMaxConnectionsPerDevice());
                List<WsFrameHandler> sessions = gateway.snapshotSessions();
                vo.setSessionCount(sessions.size());
                int playing = 0;
                for (WsFrameHandler h : sessions) {
                    if (h.isPlaying()) {
                        playing++;
                    }
                }
                vo.setPlayingCount(playing);
            } else {
                vo.setWsPath(cfg.getWsPath());
                vo.setMaxConnectionsPerDevice(cfg.getMaxConnectionsPerDevice());
            }
            vo.setWsUrl(cfg.getPublicWsUrl(serverPort));
            return AjaxResult.success(vo);
        } catch (Throwable t) {
            return AjaxResult.error("运行状态查询失败：" + t.getMessage());
        }
    }

    /**
     * 填对外地址：优先 {@code tunnel.public-base}，留空回退 {@code server-ip:server-port}。
     *
     * <p>ERP 的"复制给玩家"框直接读这两个字段，所以必须和 wsUrl 同源，不能一半用基址、
     * 一半用 server-ip——否则反代/公网部署下会出现"URL 对了、旁边那行还是 127.0.0.1"。</p>
     */
    private static void applyPublicAddress(WebGameStatusVo vo, WebGameConfig cfg, int serverPort) {
        String origin = cfg.getPublicOrigin(serverPort);
        String host = cfg.getPublicHost();
        int port = cfg.getPublicPort(serverPort);
        try {
            java.net.URI u = new java.net.URI(origin);
            if (u.getHost() != null && !u.getHost().isEmpty()) {
                host = u.getHost();
                if (u.getPort() > 0) {
                    port = u.getPort();
                } else {
                    port = "https".equalsIgnoreCase(u.getScheme()) ? 443 : 80;
                }
            }
        } catch (Throwable ignored) {
            // origin 已由 WebGameConfig 校验过，这里失败就保留 server-ip 口径
        }
        vo.setPublicHost(host);
        vo.setPublicPort(port);
    }
}
