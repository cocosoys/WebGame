package com.github.cocosoys.mc.webgame;

import com.github.cocosoys.mc.soyshttpovermc.api.event.SoysReadyEvent;
import com.github.cocosoys.mc.webgame.config.WebGameConfig;
import com.github.cocosoys.mc.webgame.data.WebGameDataBootstrap;
import com.github.cocosoys.mc.webgame.data.WebGameDataStore;
import com.github.cocosoys.mc.webgame.spring.impl.WebGameClientServiceImpl;
import com.github.cocosoys.mc.webgame.spring.impl.ClientPackageServiceImpl;
import com.github.cocosoys.mc.webgame.spring.impl.CloudClientServiceImpl;
import com.github.cocosoys.mc.webgame.spring.impl.CloudDisplayServiceImpl;
import com.github.cocosoys.mc.webgame.spring.impl.CloudRuntimeServiceImpl;
import com.github.cocosoys.mc.webgame.spring.service.WebGameClientService;
import com.github.cocosoys.mc.webgame.spring.service.CloudClientService;
import com.github.cocosoys.mc.webgame.spring.service.ClientPackageService;
import com.github.cocosoys.mc.webgame.spring.service.CloudDisplayService;
import com.github.cocosoys.mc.webgame.spring.service.CloudRuntimeService;
import com.github.cocosoys.mc.webgame.shttp.WebGameClientPages;
import com.github.cocosoys.mc.webgame.shttp.CloudClientPages;
import com.github.cocosoys.mc.webgame.shttp.GameHubPages;
import com.github.cocosoys.mc.webgame.shttp.PlayerNamePage;
import com.github.cocosoys.mc.webgame.shttp.WebGameErpExpansion;
import com.github.cocosoys.mc.webgame.shttp.WebGameExpansion;
import com.github.cocosoys.mc.webgame.web.cloud.CloudPlayService;
import com.github.cocosoys.mc.webgame.web.ws.WsGateway;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;

/**
 * WebGame 主类。
 *
 * <p>页面托管 + 地址注入已改为构建期静态化：Eaglercraft HTML/JS 作为普通静态资源打进
 * 插件 {@code dist/}，由 {@link WebGameExpansion} 登记到 {@code /web/plugins/WebGame}
 * （页面内用 {@code location.host} 现场计算 WS 地址），运行时不再拷贝/改写文件。</p>
 *
 * <p>M2：同端口 WS 隧道（WebGame 自装嗅探器首包分流 → 101 升级 → EaglerX 握手 → MC 回环登录）。</p>
 *
 * <p>M3：云游戏（cloud-stream）接入——页面托管、<b>按会话开闸</b>的同端口转播、
 * 会话代理编排（槽位/阶段/进服判定/看门狗）与 ERP 管理面。云游戏能力<b>就在本插件内</b>，
 * 串流本体在 {@code cloud-stream}，两边通过 {@code /cloud/*} 端点与 8090 会话代理对接。</p>
 */
public final class WebGame extends JavaPlugin implements Listener {

    private WebGameConfig webGameConfig;
    /** 数据层：YAML 或 MySQL，所有实体读写都从这里走。 */
    private WebGameDataStore dataStore;
    private WsGateway wsGateway;

    /** 页面托管扩展（/web/plugins/WebGame；网关未就绪时为 null）。 */
    private WebGameExpansion pageExpansion;

    /** MCERP 管理面扩展（ERP 菜单 + /erp/* 端点；未装 MCERP 时为 null）。 */
    private WebGameErpExpansion erpExpansion;

    /** 客户端版本服务（eagler-clients 引用表）；WS 准入与会话归属都依赖它。 */
    private WebGameClientService clientService;

    /** 客户端版本页面热登记器（/eagler/ 选择页 + /eagler/&lt;id&gt;/）。 */
    private WebGameClientPages clientPages;

    /** 云游戏客户端服务（cloud-clients.yml；不涉及上传与 WS 协议）。 */
    private CloudClientService cloudClientService;

    /** 统一客户端制品库（Eagler 包 + 云游戏包）。 */
    private ClientPackageService clientPackageService;

    /** 云游戏显示参数（cloud-display.yml：全局默认 + 每台云机覆盖）。 */
    private CloudDisplayService cloudDisplayService;

    /** 云游戏运行参数（cloud-runtime.yml：Java/堆内存/启动参数等，服务端权威）。 */
    private CloudRuntimeService cloudRuntimeService;

    /** 云机制品下发任务（cloud-deploy-tasks.yml：服务端权威进度）。 */
    private com.github.cocosoys.mc.webgame.web.cloud.CloudDeployTaskService cloudDeployTaskService;

    /** 方案 B 临时下载链接（内存 token 表 + 受保护流式下载路由）。 */
    private com.github.cocosoys.mc.webgame.web.cloud.CloudArtifactTokenService cloudArtifactTokenService;

    /** 云游戏客户端页面热登记器（/cloud/ 选择页 + /cloud/&lt;id&gt;/）。 */
    private CloudClientPages cloudClientPages;
    /** 玩家统一入口页（/play/）：先选云游戏还是 eagler，再进各自选择页。 */
    private GameHubPages gameHubPages;
    /** 独立的游戏名称输入页（/play/name/）：选完客户端后统一在这里填名字。 */
    private PlayerNamePage playerNamePage;

    /** 云游戏"点击即玩"会话服务（槽位占用 + 代理调用 + 看门狗）。 */
    private CloudPlayService cloudPlayService;

    /** 启动对齐只做一次（SOYS 重试注册会反复走 registerPageExpansion）。 */
    private boolean reconciled;

    /** 插件启用时刻（毫秒），用于 status 端点的 uptimeSeconds。 */
    private long enabledAt;

    @Override
    public void onEnable() {
        enabledAt = System.currentTimeMillis();
        saveDefaultConfig();
        webGameConfig = new WebGameConfig(this);

        if (!Bukkit.getPluginManager().isPluginEnabled("SOYSHTTPOverMC")) {
            getLogger().severe("SOYSHTTPOverMC 未加载，WebGame 无法工作，已禁用自身。");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        // 数据层必须在 client/cloud service 构造前完成：它们构造时就会 load()
        try {
            dataStore = WebGameDataBootstrap.initialize(this);
        } catch (Throwable t) {
            getLogger().severe("WebGame 数据初始化失败：" + t.getMessage());
            t.printStackTrace();
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        try {
            int serverPort = getServer().getPort();
            wsGateway = new WsGateway(this,
                    webGameConfig.getWsPath(),
                    webGameConfig.getLoopbackHost(),
                    webGameConfig.getLoopbackPort(serverPort),
                    webGameConfig.isAllowV3(),
                    webGameConfig.isAllowV4(),
                    webGameConfig.getMinMcProtocol(),
                    webGameConfig.getMaxMcProtocol(),
                    webGameConfig.getServerBrand(),
                    webGameConfig.getServerVersion(),
                    webGameConfig.getMaxConnectionsPerDevice());
            wsGateway.install();
        } catch (Throwable t) {
            getLogger().severe("WebGame WS 隧道初始化失败：");
            t.printStackTrace();
        }

        // 云机 agent HTTPS 的证书策略统一复用 cloud.probe.*（CloudTlsConfig），
        // 避免 HttpControlTransport / CloudAgentUploader 各写一套 trust-all。
        try {
            com.github.cocosoys.mc.webgame.cloud.HttpControlTransport.setDefaultTlsConfig(
                    com.github.cocosoys.mc.webgame.spring.support.CloudTlsConfig.from(this));
        } catch (Throwable t) {
            getLogger().warning("初始化云机 agent TLS 策略失败：" + t.getMessage());
        }

        // 统一制品库必须先于设备表构造：云设备与 Eagler 条目都要按 packageId 解析版本信息
        try {
            clientPackageService = new ClientPackageServiceImpl(this);
            cloudClientService = new CloudClientServiceImpl(this, clientPackageService);
            // 显示参数没有依赖，单独初始化；读失败只会退化成出厂默认，不阻断启服
            cloudDisplayService = new CloudDisplayServiceImpl(this);
            cloudDeployTaskService = new com.github.cocosoys.mc.webgame.web.cloud.CloudDeployTaskService(this);
            cloudArtifactTokenService = new com.github.cocosoys.mc.webgame.web.cloud.CloudArtifactTokenService(this);
            cloudDeployTaskService.setTerminalListener(taskId -> {
                if (cloudArtifactTokenService != null) {
                    cloudArtifactTokenService.revokeTask(taskId);
                }
            });
            cloudRuntimeService = new CloudRuntimeServiceImpl(this);
        } catch (Throwable t) {
            getLogger().severe("WebGame 客户端制品库初始化失败：");
            t.printStackTrace();
        }

        // 客户端版本：读取 eagler-clients 引用表，并把准入判定挂到 WS 网关
        try {
            clientService = new WebGameClientServiceImpl(this);
            clientPages = new WebGameClientPages(this, clientService);
            if (wsGateway != null) {
                wsGateway.setBuiltinClientId(clientService.builtinId());
                wsGateway.setClientGate(new WsGateway.ClientGate() {
                    @Override
                    public String admit(String clientId) {
                        return clientService.admit(clientId);
                    }

                    @Override
                    public boolean isKnownReference(String clientId) {
                        return clientService.isKnownRef(clientId);
                    }
                });
            }
        } catch (Throwable t) {
            getLogger().severe("WebGame 客户端版本初始化失败：");
            t.printStackTrace();
        }

        try {
            cloudPlayService = new CloudPlayService(this, cloudClientService, clientPackageService);
            cloudClientPages = new CloudClientPages(this, cloudClientService, cloudPlayService);
            // 玩家统一入口：先选方式（云游戏 / eagler），再进各自二级选择页
            gameHubPages = new GameHubPages(this);
            playerNamePage = new PlayerNamePage(this);
            // 90s 心跳：启动后立刻校准一轮，之后定时探测（离线阈值见 config.cloud.ttl-seconds）
            cloudClientService.startHeartbeat();
            // 会话看门狗：玩家在 MC 里退出后，会话必须被判定结束，否则桌面会解锁在玩家眼前
            cloudPlayService.startWatchdog();
            // 直链发布源：带 latest.json 的制品定期检查新版本（不自动打断会话）
            if (clientPackageService != null) {
                clientPackageService.startFeedWatcher();
            }
            // 启动对齐：云主机上可能还跑着上一轮的会话，等页面托管就绪后对一次账
            scheduleReconcile(1);
            // 客户端品牌只做审计：1.12.2 的 Player API 没有 getClientBrandName()，
            // 只能靠 MC|Brand 入站通道；注册失败不影响任何判定。
            try {
                getServer().getMessenger().registerIncomingPluginChannel(this, "MC|Brand",
                        (channel, player, message) -> {
                            if (cloudPlayService == null || player == null || message == null) {
                                return;
                            }
                            cloudPlayService.noteBrand(player.getName(),
                                    new String(message, java.nio.charset.StandardCharsets.UTF_8));
                        });
            } catch (Throwable t) {
                getLogger().warning("MC|Brand 审计通道注册失败（品牌不参与判定，可忽略）：" + t.getMessage());
            }
        } catch (Throwable t) {
            getLogger().severe("WebGame 云游戏客户端初始化失败：");
            t.printStackTrace();
        }

        // 管理指令：/webgame cloud status|refresh|key
        org.bukkit.command.PluginCommand webgameCommand = getCommand("webgame");
        if (webgameCommand != null) {
            com.github.cocosoys.mc.webgame.command.WebGameCommand executor =
                    new com.github.cocosoys.mc.webgame.command.WebGameCommand(this);
            webgameCommand.setExecutor(executor);
            webgameCommand.setTabCompleter(executor);
        } else {
            getLogger().warning("plugin.yml 缺少 webgame 指令声明，/webgame cloud 不可用");
        }

        // 主类自身作为监听器：承接 SoysReadyEvent，网关稍后就绪时补挂扩展
        Bukkit.getPluginManager().registerEvents(this, this);
        syncSoysModules();

        File legacyDist = new File(getDataFolder(), "dist");
        if (legacyDist.isDirectory()) {
            getLogger().warning("检测到旧版运行时页面目录 " + legacyDist.getPath()
                    + "（运行时改写产物）。页面托管磁盘优先，会覆盖 jar 内新前端；请删除该目录后重启。");
        }

        int port = getServer().getPort();
        getLogger().info("WebGame 已启用：页面 " + webGameConfig.getPublicPageUrl(port)
                + " | 隧道 " + webGameConfig.getPublicWsUrl(port));
        if (webGameConfig.getPublicBase().isEmpty()) {
            // 空值是合法状态（内网/直连）：回退 server-ip，未填 server-ip 时自动探测内网 IPv4，
            // 都取不到才落 127.0.0.1。这里把实际选中的地址打出来，现场一眼能看出对不对。
            getLogger().info("未配置 tunnel.public-base：对外地址按 server-ip 回退（未填 server-ip 时"
                    + "自动探测本机内网 IPv4，实际对外主机：" + webGameConfig.getPublicHost()
                    + "；反代、CDN 或云沙箱部署请填一行 public-base，如 https://game.example.com）。");
        }
    }

    @Override
    public void onDisable() {
        try {
            getServer().getMessenger().unregisterIncomingPluginChannel(this, "MC|Brand");
        } catch (Throwable ignored) {
        }
        if (cloudPlayService != null) {
            cloudPlayService.stopWatchdog();
        }
        if (cloudArtifactTokenService != null) {
            cloudArtifactTokenService.shutdown();
            cloudArtifactTokenService = null;
        }
        if (cloudClientService != null) {
            cloudClientService.stopHeartbeat();
        }
        if (clientPages != null) {
            clientPages.unpublish();
        }
        if (cloudClientPages != null) {
            cloudClientPages.unpublish();
        }
        if (gameHubPages != null) {
            gameHubPages.unpublish();
        }
        if (playerNamePage != null) {
            playerNamePage.unpublish();
        }
        if (erpExpansion != null) {
            erpExpansion.unregister();
            erpExpansion = null;
        }
        if (pageExpansion != null) {
            pageExpansion.unregister();
            pageExpansion = null;
        }
        if (wsGateway != null) {
            try {
                wsGateway.uninstall();
            } catch (Throwable ignored) {
            }
            wsGateway = null;
        }
    }

    // ===== SOYS / MCERP 模块装配 =====

    /**
     * 同步 SOYS 侧模块注册状态（幂等，可重复调用；由启用与 SoysReady 共用）。
     *
     * <ul>
     *   <li>{@link WebGameExpansion}：托管前端 {@code dist}（{@code /web/plugins/WebGame}）；</li>
     *   <li>{@link WebGameErpExpansion}：装有 MCERP 时注册菜单「网页游戏」+ {@code /erp/*} 端点。</li>
     * </ul>
     */
    private void syncSoysModules() {
        if (!Bukkit.getPluginManager().isPluginEnabled("SOYSHTTPOverMC")) {
            getLogger().warning("未检测到 SOYSHTTPOverMC，页面托管与 ERP 管理面未挂载。");
            return;
        }
        registerPageExpansion();
        registerErpExpansion();
    }

    /** 注册页面托管扩展（已注册则跳过）。 */
    private void registerPageExpansion() {
        if (pageExpansion != null) {
            return;
        }
        WebGameExpansion expansion = new WebGameExpansion(this);
        if (expansion.register()) {
            pageExpansion = expansion;
            // 页面扩展就绪后才能拿到 WebPageApi：登记版本目录与选择页
            if (clientPages != null) {
                clientPages.attach(expansion.getApi());
                if (clientService != null) {
                    clientService.publishPages();
                }
            }
            if (cloudClientPages != null) {
                cloudClientPages.attach(expansion.getApi());
                if (cloudClientService != null) {
                    cloudClientService.publishPages();
                }
            }
            if (cloudArtifactTokenService != null) {
                cloudArtifactTokenService.attach(expansion.getApi().getWebPage());
            }
            if (gameHubPages != null) {
                gameHubPages.attach(expansion.getApi());
                gameHubPages.publish();
            }
            if (playerNamePage != null) {
                playerNamePage.attach(expansion.getApi());
                playerNamePage.publish();
            }
            getLogger().info("前端页面托管已挂载：" + WebGameConfig.WEB_PLUGIN_PREFIX + "/");
        } else {
            getLogger().warning("页面托管注册失败（网关未就绪或 identifier 冲突），将由 SoysReadyEvent 重试。");
        }
    }

    /**
     * 注册 MCERP 管理面扩展（已注册则跳过）。
     *
     * <p>MCERP 在 plugin.yml 里是 {@code softdepend}：没装它时本插件照常提供页面托管、云游戏会话端点，
     * 只是没有「网页游戏」这棵 ERP 菜单树。所以这里必须先看插件在不在，再做装配——
     * {@code WebGameErpExpansion} 直接 import 了 MCERP 的菜单类，缺插件时"先构造再判断"会死在
     * {@code NoClassDefFoundError}，连累整个 onEnable。</p>
     */
    private void registerErpExpansion() {
        if (erpExpansion != null) {
            return;
        }
        if (!getServer().getPluginManager().isPluginEnabled("MCERP")) {
            getLogger().info("未检测到 MCERP：跳过 ERP 菜单装配；页面（/cloud/*）与会话端点仍然可用。");
            return;
        }
        try {
            WebGameErpExpansion expansion = new WebGameErpExpansion(this);
            if (expansion.register()) {
                erpExpansion = expansion;
                getLogger().info("MCERP 管理面已接入：菜单「网页游戏」+ /api/plugins/WebGame/erp/*。");
            } else {
                getLogger().warning("MCERP 管理面注册失败（网关/ERP 未就绪或 identifier 冲突），"
                        + "可由 /mcerp reload 或 /soyshttp reload 兜底重试。");
            }
        } catch (Throwable t) {
            // 装的是不兼容的 MCERP（缺类/签名变了）：退化成"无菜单"，但不要炸掉启动
            getLogger().warning("MCERP 管理面装配失败，已跳过（页面与会话端点不受影响）：" + t);
        }
    }

    /** SOYS 网关就绪事件：解决「本插件先于 SOYS 加载」时的延迟注册。 */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onSoysReady(SoysReadyEvent event) {
        syncSoysModules();
    }

    /**
     * 启动对齐：等页面托管就绪（否则开闸没有落点），再读各云主机代理的 /health，
     * 把"机器上还跑着、但内存里没记录"的会话恢复回来。最多重试 10 次（每 5 秒一次）。
     */
    private void scheduleReconcile(int tries) {
        getServer().getScheduler().runTaskLaterAsynchronously(this, () -> {
            if (cloudPlayService == null) {
                return;
            }
            if (cloudClientPages == null || !cloudClientPages.isAttached()) {
                if (tries < 10) {
                    scheduleReconcile(tries + 1);
                }
                return;
            }
            if (reconciled) {
                return;
            }
            reconciled = true;
            try {
                cloudPlayService.reconcileFromAgents();
            } catch (Throwable t) {
                getLogger().warning("云会话启动对齐失败：" + t);
            }
        }, 100L);
    }

    /**
     * 云游戏进服判定入口：这里只把事件递给会话服务，判定规则（来源 IP 必须是该会话
     * 那台云机的地址、回环永不判云）全部收在 {@link CloudPlayService} 里，避免两处口径漂移。
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onCloudPlayerJoin(PlayerJoinEvent event) {
        CloudPlayService svc = cloudPlayService;
        Player p = event == null ? null : event.getPlayer();
        if (svc == null || p == null) {
            return;
        }
        svc.onPlayerJoin(p.getName(), addressOf(p), svc.brandOf(p.getName()));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onCloudPlayerQuit(PlayerQuitEvent event) {
        CloudPlayService svc = cloudPlayService;
        Player p = event == null ? null : event.getPlayer();
        if (svc == null || p == null) {
            return;
        }
        svc.onPlayerQuit(p.getName(), addressOf(p));
    }

    /** 玩家来源地址（IPv4/IPv6 字符串）；拿不到就返回空串，判定时按"非云机"处理。 */
    private static String addressOf(Player p) {
        try {
            if (p.getAddress() != null && p.getAddress().getAddress() != null) {
                return p.getAddress().getAddress().getHostAddress();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    // ===== getters =====

    public WebGameConfig getWebGameConfig() {
        return webGameConfig;
    }

    public WebGameDataStore getDataStore() {
        return dataStore;
    }

    public WsGateway getWsGateway() {
        return wsGateway;
    }

    public WebGameClientService getClientService() {
        return clientService;
    }

    public WebGameClientPages getClientPages() {
        return clientPages;
    }

    public CloudClientService getCloudClientService() {
        return cloudClientService;
    }

    public ClientPackageService getClientPackageService() {
        return clientPackageService;
    }

    public CloudDisplayService getCloudDisplayService() {
        return cloudDisplayService;
    }

    public CloudRuntimeService getCloudRuntimeService() {
        return cloudRuntimeService;
    }

    public com.github.cocosoys.mc.webgame.web.cloud.CloudDeployTaskService getCloudDeployTaskService() {
        return cloudDeployTaskService;
    }

    public com.github.cocosoys.mc.webgame.web.cloud.CloudArtifactTokenService getCloudArtifactTokenService() {
        return cloudArtifactTokenService;
    }

    /** 兼容旧调用名。 */
    public ClientPackageService getCloudClientPackageService() {
        return clientPackageService;
    }

    public CloudClientPages getCloudClientPages() {
        return cloudClientPages;
    }

    public GameHubPages getGameHubPages() {
        return gameHubPages;
    }

    public CloudPlayService getCloudPlayService() {
        return cloudPlayService;
    }

    /** 已运行秒数。 */
    public long getUptimeSeconds() {
        return enabledAt <= 0 ? 0 : Math.max(0, (System.currentTimeMillis() - enabledAt) / 1000L);
    }
}
