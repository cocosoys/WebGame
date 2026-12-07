package com.github.cocosoys.mc.webgame.shttp;

import com.github.cocosoys.mc.soyshttpovermc.api.SoysExpansion;
import com.github.cocosoys.mc.webgame.WebGame;
import com.github.cocosoys.mc.webgame.spring.controller.WebGamePlayStatsController;

import java.util.ArrayList;
import java.util.List;

/**
 * WebGame 的 SOYSHTTPOverMC 模块扩展：仅负责页面托管（{@code resourceRoot = "dist"}）。
 *
 * <p>页面统一挂在 {@code /web/plugins/WebGame}：jar 内 {@code dist/} 来自前端构建产物
 * （{@code web/dist}），包含 ERP 子应用与构建期静态化的 Eaglercraft 页面。
 * ERP 管理面端点由 {@link WebGameErpExpansion} 单独注册（仅当服务器装有 MCERP 时），
 * 其 {@code resourceRoot()} 返回 null，避免重复登记页面。</p>
 */
public class WebGameExpansion extends SoysExpansion {

    private final WebGame plugin;

    public WebGameExpansion(WebGame plugin) {
        this.plugin = plugin;
    }

    @Override
    public String getIdentifier() {
        return "WebGame";
    }

    @Override
    public String getAuthor() {
        return "cocosoys";
    }

    @Override
    public String getVersion() {
        return plugin.getDescription().getVersion();
    }

    /** 自包含前端 dist：磁盘优先（plugins/WebGame/dist），否则读 jar 内 dist。 */
    @Override
    protected String resourceRoot() {
        return "dist";
    }

    @Override
    protected List<Object> buildControllers() {
        List<Object> controllers = new ArrayList<>();
        // 玩家入口统计与 ERP 无关：即使没装 MCERP，入口页也要能拉到表内实时数量
        controllers.add(new WebGamePlayStatsController(plugin));

        // 上报端点与 ERP 无关：即使服务器没装 MCERP，云游戏客户端也要能上报
        if (plugin.getCloudClientService() == null || plugin.getCloudPlayService() == null) {
            return controllers;
        }
        controllers.add(
                new com.github.cocosoys.mc.webgame.spring.controller.WebGameCloudReportController(
                        plugin, plugin.getCloudClientService()));
        // 玩家"点一下就能玩"的会话端点（入口页/包装页都打这里）
        controllers.add(
                new com.github.cocosoys.mc.webgame.spring.controller.WebGameCloudSessionController(
                        plugin.getCloudPlayService()));
        // 绑定三端点：云机认领地址 → 服务端记账 → 按白名单下发配置。
        // 与上报同源（匿名 + X-Cloud-Key），所以和数据目录一样要求先就绪。
        if (plugin.getDataStore() != null) {
            controllers.add(
                    new com.github.cocosoys.mc.webgame.spring.controller.WebGameCloudBindingController(
                            new com.github.cocosoys.mc.webgame.spring.impl.CloudBindingServiceImpl(plugin)));
        }
        return controllers;
    }
}
