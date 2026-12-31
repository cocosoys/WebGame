package com.github.cocosoys.mc.webgame.web.cloud;

import com.github.cocosoys.mc.soyshttpovermc.util.AjaxResult;
import com.github.cocosoys.mc.webgame.WebGame;
import com.github.cocosoys.mc.webgame.cloud.CloudAgentUploader;
import com.github.cocosoys.mc.webgame.config.WebGameConfig;
import com.github.cocosoys.mc.webgame.spring.entity.CloudClient;
import com.github.cocosoys.mc.webgame.spring.entity.ClientPackage;
import com.github.cocosoys.mc.webgame.spring.entity.CloudDeployTask;
import com.github.cocosoys.mc.webgame.spring.service.CloudClientService;
import com.github.cocosoys.mc.webgame.spring.service.ClientPackageService;
import com.github.cocosoys.mc.webgame.spring.support.CloudTlsConfig;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.logging.Level;
import java.util.logging.Logger;

import static com.github.cocosoys.mc.webgame.cloud.CloudHttp.firstGroup;

/**
 * 云游戏“点击即玩”会话服务：一台云主机同一时刻只服务一个玩家（capacity = 1）。
 *
 * <p>职责边界：本类只管会话（占位、释放、看门狗）与"跟云主机上的会话代理说话"，
 * 不碰页面渲染逻辑（页面在 {@code CloudClientPages}）。代理的契约只有三条：
 * {@code /session/prepare}、{@code /session/end}、{@code /session/status}。</p>
 *
 * <p><b>为什么看门狗必须存在</b>：玩家在 MC 里退出后，stream-server 会 stop 游戏并
 * 自动解除桌面锁，但浏览器还连着——只有把会话判死、页面跳回选择页，才不会把
 * 一台已解锁的 Windows 桌面留在玩家面前。</p>
 */
public final class CloudPlayService {

    private static final Logger LOG = Logger.getLogger(CloudPlayService.class.getName());

    private static final Pattern PLAYER_RE = Pattern.compile("^[A-Za-z0-9_]{3,16}$");
    private static final Pattern STATE_RE = Pattern.compile("\"state\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern OK_RE = Pattern.compile("\"ok\"\\s*:\\s*(true|false)");
    private static final Pattern ENDED_RE = Pattern.compile("\"ended\"\\s*:\\s*(true|false)");
    private static final Pattern ERROR_RE = Pattern.compile("\"error\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern SESSION_RE = Pattern.compile("\"session\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern PLAYER_RE_JSON = Pattern.compile("\"player\"\\s*:\\s*\"([^\"]*)\"");
    /**
     * 云机自述「正在重启」：由 cloud-stream 的 {@code runtime/restarting.txt} 派生，
     * agent 在 {@code /session/status} 里原样透传（字段名 camelCase）。
     */
    private static final Pattern RESTARTING_RE = Pattern.compile("\"restarting\"\\s*:\\s*(true|false)");
    private static final Pattern RESTARTING_SINCE_RE = Pattern.compile("\"restartingSince\"\\s*:\\s*(\\d+)");
    /**
     * 「正在重启」标记的最长有效期（秒），与 cloud-stream 的 {@code RESTARTING_TTL_SECS}
     * 保持一致。旗子立在一次失败的重启上时，过了这个时间就不再相信它。
     */
    private static final long RESTART_MARKER_MAX_SECONDS = 600;

    private static final long AGENT_TIMEOUT_MS = 20_000L;
    private static final long STATUS_MIN_INTERVAL_MS = 2_000L;

    private final WebGame plugin;
    /** 设备目录（窄接口）：会话服务只需要“按 id 找 / 列全部 / 回写期望包”。 */
    private final com.github.cocosoys.mc.webgame.cloud.DeviceDirectory directory;
    private final ClientPackageService packages;
    /** 进服判据；默认实现是“来源 IP == 云机 IP”，与改造前逐字等价。 */
    private final com.github.cocosoys.mc.webgame.cloud.JoinVerifier joinVerifier;
    /** 控制面传输；默认 HTTP 直连，与改造前逐字等价。 */
    private final com.github.cocosoys.mc.webgame.cloud.ControlTransport transport;
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    /** clientId → sessionId（槽位占用表，一台机器一个槽）。 */
    private final Map<String, String> slots = new ConcurrentHashMap<>();
    /** clientId → 更新开始时间：包更新是几十秒到几分钟的事，绝不阻塞玩家那次请求。 */
    private final Map<String, Long> updatingClients = new ConcurrentHashMap<>();
    /** clientId → 最近一次更新失败原因（失败后要停下，不然每次点击都重下一遍 200MB）。 */
    private final Map<String, String> updateErrors = new ConcurrentHashMap<>();
    /** clientId → 最近一次被池挑中/起会话的时刻（"最久未用"策略用）。 */
    private final Map<String, Long> lastUsed = new ConcurrentHashMap<>();
    /** clientId → 远端 /session/end 未确认的原因；存在时禁止删除/重启，直到再次确认成功。 */
    private final Map<String, String> unconfirmedEnds = new ConcurrentHashMap<>();
    /** clientId 级互斥：强制结束与重启不能并发落到同一台云机。 */
    private final java.util.Set<String> adminOps = java.util.Collections.newSetFromMap(
            new ConcurrentHashMap<String, Boolean>());
    /** 玩家名 → 最近一次上报的 MC|Brand（只用于日志审计，不参与判定）。 */
    private final Map<String, String> brands = new ConcurrentHashMap<>();
    /**
     * 「唯一入口」入场票据：ticket → 签发时刻。
     *
     * <p>价值不在"防伪造"（票据随页面下发，本身就是页面能力），而在于
     * <b>把"选哪台机器"从浏览器手里收回服务端</b>：页面只带票据，不暴露任何客户端的
     * cloud-key；服务层按序挑一台在线空闲的机器，用该机器自己的密钥去调代理。</p>
     */
    private final Map<String, Long> entryTickets = new ConcurrentHashMap<>();
    /** 票据有效期（毫秒）：页面从加载到点"进入"通常几秒，留 3 分钟足够重试。 */
    private static final long ENTRY_TICKET_TTL_MS = 180_000L;
    private volatile BukkitTask watchdog;
    /** 主线程巡检：玩家名在本服上线 = "连服务器"阶段真的过了。 */
    private volatile BukkitTask stageTask;

    /** 一次包更新最多等多久（毫秒）；按"最后一次有进展"计时，不是从开始算。 */
    private static final long UPDATE_MAX_MS = 15 * 60 * 1000L;

    /** 云机每 5 秒推送一次进度；超过这个时长没新数据就由服务端主动拉一次。 */
    private static final long PROGRESS_STALE_MS = 15_000L;

    /**
     * 一台云机的包更新进度（内存态，不落盘）。
     *
     * <p>状态由云机 agent 驱动：{@code queued → downloading → verifying → extracting
     * → swapping → done|failed}；ERP 只读这里，不参与判定。</p>
     */
    public static final class UpdateProgress {
        public volatile String state = "queued";
        public volatile String version = "";
        public volatile long bytes;
        public volatile long total;
        public volatile int percent;
        public volatile long speedBps;
        public volatile int etaSec;
        public volatile long startedAt;
        public volatile long updatedAt;
        public volatile long finishedAt;
        public volatile String error = "";
        /** 当前阶段说明（上传/校验/解压/切换目录）。 */
        public volatile String detail = "";
        /** 只保留直链的 host，不带 query，避免带签名参数落进 VO/日志。 */
        public volatile String urlHost = "";
    }

    /** clientId → 更新进度；ERP 列表与刷新按钮都读它。 */
    private final Map<String, UpdateProgress> progressByClient = new ConcurrentHashMap<>();
    /** clientId → 这次下发使用的制品 id（下载完成后按它回填 sha256）。 */
    private final Map<String, String> progressPackages = new ConcurrentHashMap<>();
    private volatile BukkitTask progressTask;

    public CloudPlayService(WebGame plugin, CloudClientService clients, ClientPackageService packages) {
        this(plugin, clients, packages,
                new com.github.cocosoys.mc.webgame.cloud.IpMatchJoinVerifier(),
                new com.github.cocosoys.mc.webgame.cloud.HttpControlTransport());
    }

    public CloudPlayService(WebGame plugin,
                            com.github.cocosoys.mc.webgame.cloud.DeviceDirectory directory,
                            ClientPackageService packages,
                            com.github.cocosoys.mc.webgame.cloud.JoinVerifier joinVerifier,
                            com.github.cocosoys.mc.webgame.cloud.ControlTransport transport) {
        this.plugin = plugin;
        this.directory = directory;
        this.packages = packages;
        this.joinVerifier = joinVerifier == null
                ? new com.github.cocosoys.mc.webgame.cloud.IpMatchJoinVerifier() : joinVerifier;
        this.transport = transport == null
                ? new com.github.cocosoys.mc.webgame.cloud.HttpControlTransport() : transport;
    }

    // ===== 对外 =====

    /** 开始一次会话：校验玩家名 → 找槽位 → 让代理准备客户端并启动游戏。 */
    public AjaxResult start(String clientId, String player, String token) {
        return start(clientId, player, token, "", "");
    }

    /**
     * 开始一次会话（带门牌别名）。
     *
     * @param alias 玩家进来的门牌（{@code /cloud/<alias>}）；空串表示走内部命名空间路径
     */
    public AjaxResult start(String clientId, String player, String token, String alias) {
        return start(clientId, player, token, alias, "");
    }

    /**
     * 开始一次会话（门牌别名 + 池）。
     *
     * @param alias 玩家进来的门牌（{@code /cloud/<alias>}）；空串 = 内部命名空间路径
     * @param pool  池名（{@code /cloud/pool/<池>}）；非空时忽略 clientId，由服务端挑一台空闲机器
     */
    public AjaxResult start(String clientId, String player, String token, String alias, String pool) {
        return start(clientId, player, token, alias, pool, "");
    }

    /**
     * 开始一次会话（门牌别名 + 池 + 唯一入口票据）。
     *
     * @param alias  玩家进来的门牌（{@code /cloud/<alias>}）；空串 = 内部命名空间路径
     * @param pool   池名（{@code /cloud/pool/<池>}）；非空时忽略 clientId，由服务端挑一台空闲机器
     * @param ticket 唯一入口票据（{@code /cloud/auto/} 下发）；非空时忽略 clientId/alias/pool，
     *               由服务端在"在线 + 空闲"的机器里按排序挑一台，并用该机自己的密钥调代理
     */
    public AjaxResult start(String clientId, String player, String token, String alias, String pool,
                            String ticket) {
        return start(clientId, player, token, alias, pool, ticket, "");
    }

    /**
     * 开始一次会话（带上"点开这台机器的人"的 IP）。
     *
     * @param ownerIp 浏览器请求的源地址（SOYS {@code ApiRequestContext.getIp()}）。只用于
     *                审计/会话监控展示，不参与任何鉴权或进服判定；空串表示没拿到上下文
     */
    public AjaxResult start(String clientId, String player, String token, String alias, String pool,
                            String ticket, String ownerIp) {
        String name = player == null ? "" : player.trim();
        if (!PLAYER_RE.matcher(name).matches()) {
            return AjaxResult.error("游戏名称不合法：3–16 位字母/数字/下划线");
        }
        String tk = ticket == null ? "" : ticket.trim();
        boolean byTicket = !tk.isEmpty();
        if (byTicket) {
            if (!validEntryTicket(tk)) {
                return AjaxResult.error("入场票据已过期，请刷新入口页重试");
            }
            CloudClient picked = pickAuto();
            if (picked == null) {
                return AjaxResult.error("当前没有在线且空闲的云主机，请稍后再试");
            }
            // 票据模式下"客户端"由服务端决定：下游所有校验以挑中的机器为准
            clientId = picked.getId();
            token = picked.getCloudKey();
            alias = "";
            pool = "";
        }
        String key = token == null ? "" : token.trim();
        if (key.isEmpty()) {
            return AjaxResult.error("令牌不正确");
        }
        String wantPool = pool == null ? "" : com.github.cocosoys.mc.webgame.shttp.CloudClientPages
                .normalizeAlias(pool);
        boolean byPool = !wantPool.isEmpty();
        // 别名校验：门牌必须真的属于这台机器，否则玩家能借 A 的名字进 B 的机器
        String gate = com.github.cocosoys.mc.webgame.shttp.CloudClientPages.normalizeAlias(alias);

        CloudClient c;
        if (byPool) {
            if (!gate.isEmpty()) {
                return AjaxResult.error("池入口不能同时指定门牌");
            }
            Pick pick = pickPool(wantPool, key);
            if (pick.client == null) {
                return AjaxResult.error(pick.reason);
            }
            c = pick.client;
        } else {
            c = findClient(clientId);
            if (c == null && !gate.isEmpty() && plugin.getCloudClientPages() != null) {
                // 玩家是从 /cloud/<门牌> 点进来的：clientId 为空时用门牌反查机器
                c = plugin.getCloudClientPages().resolveAlias(gate);
            }
            if (c == null) {
                return AjaxResult.error("云游戏客户端不存在");
            }
            if (!c.isEnabled() || c.isMissing()) {
                return AjaxResult.error("该云游戏客户端当前不可用");
            }
            if (!CloudClient.isUrl(c.getPath())) {
                return AjaxResult.error("该客户端不是云游戏设备（本地页面不起会话）");
            }
            if (!key.equals(c.getCloudKey())) {
                return AjaxResult.error("令牌不正确");
            }
            if (!gate.isEmpty()) {
                CloudClient owner = plugin.getCloudClientPages() == null
                        ? null : plugin.getCloudClientPages().resolveAlias(gate);
                if (owner == null) {
                    return AjaxResult.error("入口 /cloud/" + gate + " 不存在");
                }
                if (!owner.getId().equals(c.getId())) {
                    return AjaxResult.error("入口 /cloud/" + gate + " 与客户端不匹配");
                }
            }
        }
        // 公共兜底：池挑出来的机器也要再验一次（可能在挑选与起会话之间被管理员关了）
        if (!c.isEnabled() || c.isMissing()) {
            return AjaxResult.error("该云游戏客户端当前不可用");
        }
        if (!CloudClient.isUrl(c.getPath())) {
            return AjaxResult.error("该客户端不是云游戏设备（本地页面不起会话）");
        }
        if (!key.equals(c.getCloudKey())) {
            return AjaxResult.error("令牌不正确");
        }
        if (c.getIp().isEmpty() || c.getPort() <= 0) {
            return AjaxResult.error("该客户端尚未上报设备地址");
        }
        // 直播同端口转播的 TLS：SOYSHTTPOverMC 1.5.1 起按 UpstreamTarget.insecureTls
        // 在单条上游连接上放宽校验（仅内网自签目标），这里不再需要预写 truststore 或改 JVM 默认工厂。

        String busySession = slots.get(c.getId());
        if (busySession != null) {
            return AjaxResult.error("云游戏机占用中（会话 " + busySession + "），请稍后再试");
        }

        // 客户端包版本：只在"真的不一样"时才动文件，而且更新走后台，不占用玩家的这次请求
        String versionCheck = ensureClientVersion(c);
        if ("updating".equals(versionCheck)) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("updating", true);
            data.put("retrySeconds", 20);
            data.put("clientId", c.getId());
            return AjaxResult.success("正在更新云游戏客户端，完成后会自动继续", data);
        }
        if (versionCheck.startsWith("err:")) {
            return AjaxResult.error(versionCheck.substring(4));
        }

        String sessionId = "s-" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        // 先占位再准备：两个请求同时进来时，第二个必须在准备之前就被拒掉
        slots.put(c.getId(), sessionId);
        Session s = new Session();
        s.sessionId = sessionId;
        s.clientId = c.getId();
        s.player = name;
        s.token = key;
        s.control = controlEndpoint(c);
        s.state = Session.STATE_PREPARING;
        s.stage = Session.STAGE_WORKSPACE;
        s.pool = wantPool;
        s.liveSeg = randomSeg();
        s.ownerIp = ownerIp == null ? "" : ownerIp.trim();
        s.createdAt = System.currentTimeMillis();
        s.lastHeartbeatAt = s.createdAt;
        sessions.put(sessionId, s);
        lastUsed.put(c.getId(), s.createdAt);

        try {
            // 客户端版本是唯一的更新触发器：代理只在"我这儿版本/sha 不对"时才去下载解包，
            // 从不主动更新（包由 WebGame 托管，地址、sha256、解包目录一并下发）
            String wantVersion = "";
            String pkgUrl = "";
            String pkgSha = "";
            String pkgTarget = "";
            ClientPackage pkg = desiredPackage(c);
            if (pkg != null && pkg.isEnabled()) {
                String url = packages.urlOf(pkg);
                if (!url.isEmpty() || localPackageFile(pkg) != null) {
                    wantVersion = pkg.getVersion();
                    pkgUrl = url;
                    pkgSha = pkg.getSha256();
                    pkgTarget = pkg.getTargetDir();
                }
            }
            String gameTarget = joinTarget();
            String mcVerForRuntime = !pkgTarget.isEmpty() ? pkgTarget
                    : (c.getMcVersion() != null && !c.getMcVersion().isEmpty() ? c.getMcVersion() : c.getVersion());
            s.mcVersion = mcVerForRuntime == null ? "" : mcVerForRuntime;
            String rtJson = runtimeJson(c.getId(), s.mcVersion, gameTarget);
            String body = new com.github.cocosoys.mc.webgame.cloud.dto.SessionPrepareRequest(
                    sessionId, name, wantVersion, pkgUrl, pkgSha, pkgTarget,
                    gameTarget, displayJson(c.getId()), rtJson).toJson();
            String resp = transport.prepare(s.control, key, body, 120_000);
            if (!ok(resp)) {
                slots.remove(c.getId(), sessionId);
                sessions.remove(sessionId);
                if (resp != null && resp.contains("\"needRedeploy\":true")) {
                    // 代理拒绝在 prepare 里同步下 200MB：把它转成后台下发，人先看到"正在更新"
                    ClientPackage needPkg = desiredPackage(c);
                    if (needPkg != null && needPkg.isEnabled()) {
                        if (localPackageFile(needPkg) != null) {
                            String pushErr = startPushUpdateLocal(c, needPkg);
                            if (pushErr == null) {
                                return AjaxResult.error("客户端正在更新，请稍后重试（进度可在 ERP 云客户端页查看）");
                            }
                            LOG.warning("客户端 " + c.getId() + " 自动推送准备失败：" + pushErr);
                        } else {
                            String needUrl = packages.urlOf(needPkg);
                            if (!needUrl.isEmpty()) {
                                startAsyncUpdate(c, needPkg.getId(), needPkg.getVersion(), needUrl,
                                        needPkg.getSha256(), needPkg.getTargetDir());
                                return AjaxResult.error("客户端正在更新，请稍后重试（进度可在 ERP 云客户端页查看）");
                            }
                        }
                    }
                }
                AjaxResult javaMissing = javaMissingResult(resp);
                if (javaMissing != null) {
                    return javaMissing;
                }
                return AjaxResult.error("会话准备失败：" + prepareErrorOf(resp));
            }
            // 校验 agent 回执：旧版 agent 会静默忽略 javaMajor/heapMb/jvmArgs/gameArgs 等字段，
            // 没有 runtimeApplied 回执必须明确报错，不能让管理员误以为参数已生效。
            java.util.Map<String, Object> ack = com.github.cocosoys.mc.webgame.cloud.Json.parseObject(resp);
            if (ack == null || !Boolean.TRUE.equals(ack.get("runtimeApplied"))) {
                slots.remove(c.getId(), sessionId);
                sessions.remove(sessionId);
                return AjaxResult.error("云机会话代理未应用服务端下发的运行参数（缺少 runtimeApplied 回执），请先升级云机 cloud-session-agent");
            }
            int expectedJava = majorFromRuntimeFragment(rtJson);
            if (expectedJava > 0) {
                Object jObj = ack.get("java");
                int actualMajor = (jObj instanceof java.util.Map
                        && ((java.util.Map<?, ?>) jObj).get("major") instanceof Number)
                        ? ((Number) ((java.util.Map<?, ?>) jObj).get("major")).intValue() : -1;
                if (actualMajor != expectedJava) {
                    slots.remove(c.getId(), sessionId);
                    sessions.remove(sessionId);
                    return AjaxResult.error("云机实际生效 Java 主版本（" + actualMajor + "）与 ERP 指定（Java "
                            + expectedJava + "）不一致，已中止会话");
                }
            }
            s.state = Session.STATE_RUNNING;
            s.gameState = "running";
            // 刚发出 game/start 就按"在跑"记一次：否则第一批 refresh 拿到的 stopped
            // （进程还没起来）会落进重启宽限之外，被当成玩家退出。
            s.lastGameUpAt = System.currentTimeMillis();
            // prepare 返回 = 工作区已分配、game/start 已发出；下一步等进程真的起来
            s.stage = Session.STAGE_JVM;
            s.lastPollAt = System.currentTimeMillis();
            // 启动兜底从 game/start 已发出开始计时：即使代理一直报 unknown，
            // 也不能让会话无限期占着机器（后来真的 running 时不会再覆盖它）
            s.armAt = s.lastPollAt;
            // 开闸：只注册本会话专属的随机前缀；开不出来就别把玩家放进包装页
            // 关闭同端口转播时没有 upstream 可开，直接使用设备的绝对直播地址。
            boolean relay = true;
            try {
                relay = plugin.getConfig().getBoolean("cloud.same-port-relay", true);
            } catch (Throwable ignored) {
            }
            boolean opened = true;
            if (relay) {
                try {
                    opened = plugin.getCloudClientPages() != null
                            && plugin.getCloudClientPages().openLive(c.getId(), s.liveSeg);
                } catch (Throwable t) {
                    LOG.log(Level.WARNING, "开闸失败 " + s.sessionId + ": " + t);
                    opened = false;
                }
            }
            if (!opened) {
                finish(s, "live-gate-failed");
                return AjaxResult.error("直播通道不可用（同端口转播未启用，检查 cloud.same-port-relay）");
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("sessionId", sessionId);
            data.put("clientId", c.getId());
            data.put("clientName", c.getName());
            data.put("player", name);
            data.put("pool", wantPool);
            // 用户 IP：谁在浏览器这边点开的这台机器（不是云机地址）
            data.put("ownerIp", s.getOwnerIp());
            // 唯一入口的包装页停在 /cloud/auto/play/ 上；池入口停在池名上
            data.put("playUrl", byTicket
                    ? autoPlayUrl(sessionId)
                    : (byPool ? poolPlayUrl(wantPool, sessionId) : playUrl(c.getId(), sessionId, gate)));
            data.put("liveUrl", liveUrlOf(s));
            return AjaxResult.success("云游戏会话已开始", data);
        } catch (Throwable t) {
            slots.remove(c.getId(), sessionId);
            sessions.remove(sessionId);
            LOG.log(Level.WARNING, "会话准备失败 " + sessionId + ": " + t);
            return AjaxResult.error("会话准备失败：" + t.getMessage());
        }
    }

    /**
     * 客户端包版本闸门。
     *
     * <p>返回三种结果：{@code "ok"}（版本一致或该功能关闭）、{@code "updating"}（后台正在下载/解包）、
     * {@code "err:原因"}（做不到，必须告诉玩家）。注意：<b>更新不能同步阻塞玩家的请求</b>——
     * SOYS 的 HTTP 管线撑不住几十秒不响应的请求（实测 30 秒级会被直接断掉），
     * 所以这里只负责"发起"，下载放在后台任务里跑。</p>
     */
    private String ensureClientVersion(CloudClient c) {
        ClientPackage pkg = desiredPackage(c);
        if (pkg == null || !pkg.isEnabled()) {
            return "ok"; // 设备没有期望包 = 不自动更新，只允许管理员手动下发
        }
        String want = pkg.getVersion();
        if (want == null || want.trim().isEmpty()) {
            return "ok";
        }
        String url = packages.urlOf(pkg);
        File localFile = localPackageFile(pkg);
        Long started = updatingClients.get(c.getId());
        if (started != null) {
            // 超时按"最后一次进展"算：209MB 在慢链路上要几十分钟，按开始时间算会误判
            UpdateProgress pr = progressByClient.get(c.getId());
            long lastProgress = pr == null ? started : pr.updatedAt;
            if (System.currentTimeMillis() - lastProgress < UPDATE_MAX_MS) {
                return "updating";
            }
            updatingClients.remove(c.getId());
            progressByClient.remove(c.getId());
        }
        String err = updateErrors.get(c.getId());
        if (err != null) {
            return "err:" + err;
        }
        String local = verifyClientState(c, want, pkg.getSha256());
        if (local == null) {
            // 代理没回话：不拦人，进到 prepare 才知道真相；真有问题那里会报
            return "ok";
        }
        String expected = pkg.hasSha() ? want + "|" + pkg.getSha256().toLowerCase() : want;
        if (local.equalsIgnoreCase(expected)) {
            return "ok";
        }
        if (localFile != null) {
            String pushErr = startPushUpdateLocal(c, pkg);
            if (pushErr != null) {
                return "err:" + pushErr;
            }
            return "updating";
        }
        if (url.isEmpty()) {
            return "err:客户端版本/sha 不符（期望 " + want + "，实际 " + local
                    + "），且该制品没有可用的本地文件或直链地址";
        }
        startAsyncUpdate(c, pkg.getId(), want, url, pkg.getSha256(), pkg.getTargetDir());
        return "updating";
    }

    /** 客户端真实版本的缓存：clientId → {version, atMillis}。ERP 列表会周期性刷新。 */
    private final java.util.Map<String, String[]> clientVersionCache = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 云机<b>实际</b>装着的客户端版本，给 ERP 列表的"版本一致性"列用。
     *
     * <p>为什么要缓存 120 秒：这个值只能问云机（{@code /client/verify}），而 ERP
     * 的云客户端列表是轮询刷新的 —— 每行每次刷新都打一次 agent，机器一多就是
     * 一串 8 秒超时的探测，列表也会被拖慢。120 秒对"版本一致性"这个用途足够。</p>
     *
     * <p>返回空串表示"没探到"，<b>不是</b>"版本不对"。调用方必须把两者分开：
     * 云机离线时判成"版本不一致"会制造假告警（这正是本次修的那条）。</p>
     */
    public String clientVersionOf(CloudClient c, String expected) {
        if (c == null || c.getId() == null || c.getId().isEmpty()) {
            return "";
        }
        String id = c.getId();
        long now = System.currentTimeMillis();
        String[] hit = clientVersionCache.get(id);
        if (hit != null) {
            long age = now - Long.parseLong(hit[1]);
            if (age >= 0 && age < 120_000L) {
                return hit[0];
            }
        }
        String raw = verifyClientState(c, expected == null ? "" : expected, "");
        // verifyClientState 在 sha 为空时只回版本号；带 "|" 的分支留给别的调用点。
        String v = raw == null ? "" : raw.split("\\|")[0];
        clientVersionCache.put(id, new String[]{v, Long.toString(now)});
        return v;
    }

    /** 更新/绑定等动作改动了云机上的客户端，缓存要立刻作废，否则列表还显示旧版本。 */
    public void invalidateClientVersion(String clientId) {
        if (clientId != null) {
            clientVersionCache.remove(clientId);
        }
    }

    /** 读代理的本地版本 + sha；请求失败返回 null（与"版本是空串"区分开）。 */
    private String verifyClientState(CloudClient c, String want, String sha) {
        try {
            String q = "/client/verify?version=" + URLEncoder.encode(want, "UTF-8");
            if (sha != null && !sha.isEmpty()) {
                q += "&sha256=" + URLEncoder.encode(sha, "UTF-8");
            }
            String resp = transport.request(controlEndpoint(c), q, "GET", null, c.getCloudKey(), 8_000L);
            Matcher m = Pattern.compile("\"version\"\\s*:\\s*\"([^\"]*)\"").matcher(resp);
            String localVersion = m.find() ? m.group(1) : null;
            if (localVersion == null) {
                return null;
            }
            Matcher sm = Pattern.compile("\"sha256\"\\s*:\\s*\"([^\"]*)\"").matcher(resp);
            String localSha = sm.find() ? sm.group(1) : "";
            // 期望 sha 为空（直链首次未回填）时只比版本号，否则 "版本|" 永远不等于 "版本|本地sha"
            if (sha == null || sha.trim().isEmpty()) {
                return localVersion;
            }
            return localVersion + "|" + localSha;
        } catch (Throwable t) {
            LOG.log(Level.FINE, "版本校验失败 " + c.getId() + ": " + t.getMessage());
            return null;
        }
    }

    /** 后台更新：只负责"提交给云机"，进度由云机推送或服务端补拉，不在这条线程里等下载。 */
    private void startAsyncUpdate(CloudClient c, String packageId, String want, String url, String sha,
                                  String targetDir) {
        final String clientId = c.getId();
        UpdateProgress pr = new UpdateProgress();
        pr.state = "queued";
        pr.version = want;
        pr.urlHost = hostOf(url);
        pr.startedAt = pr.updatedAt = System.currentTimeMillis();
        progressByClient.put(clientId, pr);
        // 记住这次用的是哪个制品：下载完成后要按它回填 sha256
        progressPackages.put(clientId, packageId == null ? "" : packageId);
        updatingClients.put(clientId, pr.startedAt);
        updateErrors.remove(clientId);

        final String token = c.getCloudKey();
        final com.github.cocosoys.mc.webgame.cloud.DeviceEndpoint control = controlEndpoint(c);
        final String body = "{\"url\":\"" + com.github.cocosoys.mc.webgame.cloud.Json.escape(url)
                + "\",\"sha256\":\"" + com.github.cocosoys.mc.webgame.cloud.Json.escape(sha)
                + "\",\"version\":\"" + com.github.cocosoys.mc.webgame.cloud.Json.escape(want)
                + "\",\"targetDir\":\"" + com.github.cocosoys.mc.webgame.cloud.Json.escape(targetDir)
                // 云机自己不知道数字 id，下发时带上，进度推送才能落到对的那一行
                + "\",\"clientId\":\"" + com.github.cocosoys.mc.webgame.cloud.Json.escape(clientId) + "\"}";
        LOG.info("客户端 " + clientId + " 开始下发 " + want + "：" + url);
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            boolean supportsProgress = false;
            try {
                // 老 agent 没有这个端点，会在下载完成后才回 200：那种情况只能按旧语义长等
                String probe = transport.request(control, "/client/redeploy-status", "GET", null, token, 8_000L);
                supportsProgress = ok(probe) || probe.contains("\"state\"");
            } catch (Throwable ignored) {
                supportsProgress = false;
            }
            try {
                String resp = transport.request(control, "/client/redeploy", "POST", body, token,
                        supportsProgress ? 8_000L : 900_000L);
                if (!ok(resp)) {
                    throw new RuntimeException(errorOf(resp));
                }
                if (!supportsProgress) {
                    // 老 agent：响应即下载解包完成
                    markDone(clientId, "", "");
                    return;
                }
                UpdateProgress cur = progressByClient.get(clientId);
                if (cur != null && "queued".equals(cur.state)) {
                    cur.state = "accepted";
                    cur.updatedAt = System.currentTimeMillis();
                }
                LOG.info("客户端 " + clientId + " 云机已受理下发，等待进度上报");
            } catch (Throwable t) {
                String msg = "客户端包更新失败：" + t.getMessage();
                UpdateProgress cur = progressByClient.get(clientId);
                if (cur != null) {
                    cur.state = "failed";
                    cur.error = msg;
                    cur.finishedAt = cur.updatedAt = System.currentTimeMillis();
                }
                updateErrors.put(clientId, msg);
                updatingClients.remove(clientId);
                progressPackages.remove(clientId);
                LOG.log(Level.WARNING, "客户端 " + clientId + " " + msg);
            }
        });
    }

    private CloudDeployTaskService taskService() {
        return plugin.getCloudDeployTaskService();
    }

    /** 本地上传的云客户端包文件；外部直链或文件缺失返回 null。 */
    private File localPackageFile(ClientPackage pkg) {
        if (pkg == null || pkg.isExternal()) {
            return null;
        }
        String rel = pkg.getFile();
        if (rel == null || rel.trim().isEmpty()) {
            return null;
        }
        File f = new File(new File(plugin.getDataFolder(), "packages"), rel.trim());
        return f.isFile() ? f : null;
    }

    private static String normalizeDeployMode(String mode) {
        String s = mode == null ? "" : mode.trim().toLowerCase();
        if ("temp-url".equals(s) || "temp_url".equals(s) || "tempurl".equals(s) || "url".equals(s)) {
            return CloudDeployTask.MODE_TEMP_URL;
        }
        return CloudDeployTask.MODE_PUSH;
    }

    /**
     * 方案 B 客户端下发：签发临时下载链接，交给云机 agent 后台拉取安装（不挂静态资源）。
     *
     * @return null 表示已受理；否则返回可直接展示的错误原因
     */
    private String startTempUrlUpdateLocal(CloudClient c, ClientPackage pkg) {
        File file = localPackageFile(pkg);
        if (file == null) {
            return "本机制品文件不存在：" + (pkg == null ? "" : pkg.getFile());
        }
        String sha = pkg.getSha256() == null ? "" : pkg.getSha256().trim().toLowerCase();
        if (!sha.matches("[0-9a-f]{64}")) {
            return "该客户端制品缺少有效的 sha256 指纹，请重新上传或补充指纹后再下发";
        }
        String want = pkg.getVersion() == null ? "" : pkg.getVersion().trim();
        if (want.isEmpty()) {
            return "客户端包没有版本号，无法比对";
        }
        CloudDeployTaskService tasks = taskService();
        if (tasks == null) {
            return "服务端下发任务服务未就绪，请查看服务端日志";
        }
        CloudArtifactTokenService tokenSvc = plugin.getCloudArtifactTokenService();
        if (tokenSvc == null) {
            return "临时下载链接服务未就绪，请查看服务端日志";
        }
        String clientId = c.getId();
        CloudDeployTask active = tasks.active(clientId, CloudDeployTask.KIND_CLIENT);
        if (active != null) {
            return "该云机已有客户端下发任务进行中（任务 #" + active.getId() + "）";
        }
        long now = System.currentTimeMillis();
        UpdateProgress pr = new UpdateProgress();
        pr.state = CloudDeployTask.STATE_QUEUED;
        pr.version = want;
        pr.urlHost = "临时下载链接";
        pr.detail = "正在签发临时下载链接";
        pr.startedAt = pr.updatedAt = now;
        progressByClient.put(clientId, pr);
        progressPackages.put(clientId, pkg.getId());
        updatingClients.put(clientId, now);
        updateErrors.remove(clientId);

        CloudDeployTask task;
        try {
            task = tasks.create(clientId, CloudDeployTask.KIND_CLIENT, pkg, file,
                    want, 0, pkg.getTargetDir(), c.getIp(), CloudDeployTask.MODE_TEMP_URL);
        } catch (Throwable t) {
            updatingClients.remove(clientId);
            progressByClient.remove(clientId);
            progressPackages.remove(clientId);
            return "创建客户端下发任务失败：" + t.getMessage();
        }
        String taskId = String.valueOf(task.getId());
        CloudArtifactTokenService.Grant grant;
        try {
            grant = tokenSvc.issue(taskId, clientId, CloudDeployTask.KIND_CLIENT, file, sha, file.getName());
        } catch (Throwable t) {
            updatingClients.remove(clientId);
            failClientUpdate(clientId, taskId, "签发临时下载链接失败：" + t.getMessage());
            return "签发临时下载链接失败：" + t.getMessage();
        }
        String json = "{\"url\":\"" + com.github.cocosoys.mc.webgame.cloud.Json.escapeFull(grant.url) + "\""
                + ",\"sha256\":\"" + com.github.cocosoys.mc.webgame.cloud.Json.escapeFull(sha) + "\""
                + ",\"version\":\"" + com.github.cocosoys.mc.webgame.cloud.Json.escapeFull(want) + "\""
                + ",\"targetDir\":\"" + com.github.cocosoys.mc.webgame.cloud.Json.escapeFull(
                        pkg.getTargetDir() == null ? "" : pkg.getTargetDir()) + "\""
                + ",\"clientId\":\"" + com.github.cocosoys.mc.webgame.cloud.Json.escapeFull(clientId) + "\""
                + ",\"taskId\":\"" + com.github.cocosoys.mc.webgame.cloud.Json.escapeFull(taskId) + "\"}";
        try {
            String resp = transport.request(controlEndpoint(c), "/client/redeploy", "POST", json, c.getCloudKey(), 8_000L);
            if (!ok(resp)) {
                String agentErr = field(resp, "error");
                tokenSvc.revokeTask(taskId);
                String msg = "云机未接受临时下载任务："
                        + (agentErr.isEmpty() ? "agent 返回失败" : agentErr);
                failClientUpdate(clientId, taskId, msg);
                return msg;
            }
            tasks.markState(taskId, CloudDeployTask.STATE_QUEUED,
                    "已下发临时下载链接（有效期 " + grant.ttlSeconds + " 秒），等待云机拉取");
            UpdateProgress cur = progressByClient.computeIfAbsent(clientId, k -> new UpdateProgress());
            cur.state = CloudDeployTask.STATE_QUEUED;
            cur.version = want;
            cur.urlHost = "临时下载链接";
            cur.detail = "已下发临时下载链接，等待云机拉取";
            cur.updatedAt = System.currentTimeMillis();
            LOG.info("客户端 " + clientId + " 创建临时下载任务 #" + taskId + "：" + want
                    + "（" + file.length() + " 字节，有效期 " + grant.ttlSeconds + " 秒）");
            return null;
        } catch (Throwable t) {
            tokenSvc.revokeTask(taskId);
            String msg = "云机未接受临时下载任务：" + t.getMessage();
            failClientUpdate(clientId, taskId, msg);
            return msg;
        }
    }

    /**
     * 本地上传的云客户端包：不挂静态 URL，服务端后台把文件经 8090 流式推给云机 agent。
     *
     * @return null 表示任务已创建；否则返回可直接展示的错误原因
     */
    private String startPushUpdateLocal(CloudClient c, ClientPackage pkg) {
        File file = localPackageFile(pkg);
        if (file == null) {
            return "本机制品文件不存在：" + (pkg == null ? "" : pkg.getFile());
        }
        String sha = pkg.getSha256() == null ? "" : pkg.getSha256().trim().toLowerCase();
        if (!sha.matches("[0-9a-f]{64}")) {
            return "该客户端制品缺少有效的 sha256 指纹，请重新上传或补充指纹后再下发";
        }
        String want = pkg.getVersion() == null ? "" : pkg.getVersion().trim();
        if (want.isEmpty()) {
            return "客户端包没有版本号，无法比对";
        }
        CloudDeployTaskService tasks = taskService();
        if (tasks == null) {
            return "服务端下发任务服务未就绪，请查看服务端日志";
        }
        String clientId = c.getId();
        CloudDeployTask active = tasks.active(clientId, CloudDeployTask.KIND_CLIENT);
        if (active != null) {
            return "该云机已有客户端下发任务进行中（任务 #" + active.getId() + "）";
        }
        long now = System.currentTimeMillis();
        UpdateProgress pr = new UpdateProgress();
        pr.state = CloudDeployTask.STATE_QUEUED;
        pr.version = want;
        pr.urlHost = "主动推送";
        pr.detail = "任务已创建";
        pr.startedAt = pr.updatedAt = now;
        progressByClient.put(clientId, pr);
        progressPackages.put(clientId, pkg.getId());
        updatingClients.put(clientId, now);
        updateErrors.remove(clientId);

        CloudDeployTask task;
        try {
            task = tasks.create(clientId, CloudDeployTask.KIND_CLIENT, pkg, file,
                    want, 0, pkg.getTargetDir(), c.getIp());
        } catch (Throwable t) {
            updatingClients.remove(clientId);
            progressByClient.remove(clientId);
            progressPackages.remove(clientId);
            return "创建客户端下发任务失败：" + t.getMessage();
        }
        final String taskId = String.valueOf(task.getId());
        LOG.info("客户端 " + clientId + " 创建本地下发任务 #" + taskId + "：" + want + "（" + file.length() + " 字节）");
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, new Runnable() {
            @Override
            public void run() {
                pushClientToAgent(c, pkg, file, sha, want, taskId);
            }
        });
        return null;
    }

    private void pushClientToAgent(final CloudClient c, final ClientPackage pkg, final File file,
                                   final String sha, final String want, final String taskId) {
        final String clientId = c.getId();
        final CloudDeployTaskService tasks = taskService();
        if (tasks == null) {
            return;
        }
        final long total = file.length();
        final com.github.cocosoys.mc.webgame.cloud.DeviceEndpoint control = controlEndpoint(c);
        tasks.markState(taskId, CloudDeployTask.STATE_UPLOADING, "正在上传到云机 agent");
        syncLocalProgress(clientId, want, CloudDeployTask.STATE_UPLOADING, "正在上传到云机 agent",
                0, total, 0, 0);
        tasks.progress(taskId, 0, total, 0);
        try {
            String q = "/client/upload?version=" + URLEncoder.encode(want, "UTF-8")
                    + "&targetDir=" + URLEncoder.encode(pkg.getTargetDir() == null ? "" : pkg.getTargetDir(), "UTF-8")
                    + "&sha256=" + sha
                    + "&clientId=" + URLEncoder.encode(clientId, "UTF-8");
            String resp = CloudAgentUploader.uploadFile(control, q, file, c.getCloudKey(), 180_000L,
                    new CloudAgentUploader.ProgressListener() {
                        @Override
                        public void onProgress(long sent, long len, long speedBps) {
                            tasks.progress(taskId, sent, len, speedBps);
                            long eta = speedBps > 0 && len > sent
                                    ? Math.min(Integer.MAX_VALUE, (len - sent) / speedBps) : 0;
                            syncLocalProgress(clientId, want, CloudDeployTask.STATE_UPLOADING,
                                    "正在上传到云机 agent", sent, len, speedBps, (int) eta);
                        }

                        @Override
                        public void onUploaded(long ignored) {
                            tasks.markState(taskId, CloudDeployTask.STATE_VERIFYING,
                                    "文件已发送完毕，等待云机校验 SHA-256");
                            syncLocalProgress(clientId, want, CloudDeployTask.STATE_VERIFYING,
                                    "文件已发送完毕，等待云机校验 SHA-256", total, total, 0, 0);
                        }
                    });
            Map<String, Object> m = com.github.cocosoys.mc.webgame.cloud.Json.parseObject(resp);
            if (m == null || !Boolean.TRUE.equals(m.get("ok"))) {
                throw new java.io.IOException("云机未接受上传：" + CloudAgentUploader.agentError(resp));
            }
            tasks.markAgentReceived(taskId);
            syncLocalProgress(clientId, want, CloudDeployTask.STATE_INSTALLING,
                    "云机已收齐并校验，正在解压安装", total, total, 0, 0);
            waitClientInstall(c, control, want, taskId);
        } catch (Throwable t) {
            failClientUpdate(clientId, taskId, "客户端包更新失败：" + t.getMessage());
        }
    }

    /** 轮询云机安装进度并同步到服务端任务；前端只读服务端进度。 */
    private void waitClientInstall(CloudClient c, com.github.cocosoys.mc.webgame.cloud.DeviceEndpoint control,
                                   String version, String taskId) {
        final String clientId = c.getId();
        final CloudDeployTaskService tasks = taskService();
        if (tasks == null) {
            return;
        }
        long deadline = System.currentTimeMillis() + 20L * 60 * 1000;
        int pollFails = 0;
        while (System.currentTimeMillis() < deadline) {
            try {
                String resp = transport.request(control, "/client/redeploy-status", "GET", null,
                        c.getCloudKey(), 8_000L);
                if (ok(resp)) {
                    pollFails = 0;
                    String st = field(resp, "state");
                    String err = field(resp, "error");
                    if ("done".equals(st)) {
                        tasks.markDone(taskId);
                        markDone(clientId, "", version);
                        return;
                    }
                    if ("failed".equals(st)) {
                        failClientUpdate(clientId, taskId,
                                err.isEmpty() ? "云机安装客户端失败" : "云机安装失败：" + err);
                        return;
                    }
                    if ("idle".equals(st) || st.isEmpty()) {
                        failClientUpdate(clientId, taskId,
                                "云机 agent 任务已中断（状态：" + (st.isEmpty() ? "unknown" : st) + "），请重新下发");
                        return;
                    }
                    String detail = "extracting".equals(st) ? "云机正在解压客户端压缩包"
                            : ("swapping".equals(st) ? "云机正在切换客户端目录"
                            : ("verifying".equals(st) ? "云机正在校验客户端文件"
                            : "云机已接收，等待安装"));
                    tasks.markInstallingDetail(taskId, detail);
                    UpdateProgress pr = progressByClient.computeIfAbsent(clientId, k -> new UpdateProgress());
                    pr.state = CloudDeployTask.STATE_INSTALLING;
                    pr.version = version;
                    pr.detail = detail;
                    pr.percent = 100;
                    pr.speedBps = 0;
                    pr.etaSec = 0;
                    pr.updatedAt = System.currentTimeMillis();
                    if (pr.startedAt == 0) {
                        pr.startedAt = pr.updatedAt;
                    }
                }
            } catch (Throwable t) {
                pollFails++;
                if (pollFails >= 30) {
                    failClientUpdate(clientId, taskId, "云机已接收文件，但连续无法读取安装进度：" + t.getMessage());
                    return;
                }
            }
            try {
                Thread.sleep(1000L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                failClientUpdate(clientId, taskId, "服务端线程被中断，请重新下发");
                return;
            }
        }
        failClientUpdate(clientId, taskId, "云机安装客户端超时（20 分钟），请查看云机 agent 日志");
    }

    private void syncLocalProgress(String clientId, String version, String state, String detail,
                                   long bytes, long total, long speedBps, int etaSec) {
        long now = System.currentTimeMillis();
        UpdateProgress pr = progressByClient.computeIfAbsent(clientId, k -> new UpdateProgress());
        pr.state = state;
        pr.version = version;
        pr.detail = detail == null ? "" : detail;
        pr.bytes = bytes;
        pr.total = total;
        pr.percent = total > 0 ? (int) Math.min(100, bytes * 100 / total) : 0;
        pr.speedBps = speedBps;
        pr.etaSec = etaSec;
        pr.error = "";
        pr.updatedAt = now;
        if (pr.startedAt == 0) {
            pr.startedAt = now;
        }
        if (!"done".equals(state) && !"failed".equals(state)) {
            updatingClients.put(clientId, pr.startedAt);
        }
    }

    private void failClientUpdate(String clientId, String taskId, String msg) {
        String message = msg == null || msg.trim().isEmpty() ? "客户端包更新失败" : msg.trim();
        CloudDeployTaskService tasks = taskService();
        if (tasks != null && taskId != null) {
            tasks.markFailed(taskId, message);
        }
        long now = System.currentTimeMillis();
        UpdateProgress cur = progressByClient.computeIfAbsent(clientId, k -> new UpdateProgress());
        cur.state = "failed";
        cur.error = message;
        cur.detail = "下发失败";
        cur.speedBps = 0;
        cur.etaSec = 0;
        cur.finishedAt = cur.updatedAt = now;
        if (cur.startedAt == 0) {
            cur.startedAt = now;
        }
        updateErrors.put(clientId, message);
        updatingClients.remove(clientId);
        progressPackages.remove(clientId);
        LOG.log(Level.WARNING, "客户端 " + clientId + " " + message);
    }

    private UpdateProgress fromTask(CloudDeployTask t) {
        UpdateProgress pr = new UpdateProgress();
        pr.state = t.getState();
        pr.version = t.getVersion();
        pr.bytes = t.getBytes();
        pr.total = t.getTotal();
        pr.percent = t.getPercent();
        pr.speedBps = t.getSpeedBps();
        pr.etaSec = t.getEtaSec();
        pr.error = t.getError();
        pr.detail = t.getDetail();
        pr.urlHost = CloudDeployTask.MODE_TEMP_URL.equals(t.getMode()) ? "临时下载链接" : "主动推送";
        long now = System.currentTimeMillis();
        pr.startedAt = now;
        pr.updatedAt = now;
        if (t.isTerminal()) {
            pr.finishedAt = now;
            if (CloudDeployTask.STATE_FAILED.equals(t.getState()) && !t.getError().isEmpty()) {
                updateErrors.put(t.getClientId(), t.getError());
            }
        }
        return pr;
    }

    /**
     * 云机推送 / 服务端拉取到的进度。
     *
     * <p>JSON 由 agent 生成，字段固定：{@code state/bytes/total/percent/speedBps/etaSec/
     * version/error/sha256}。这里只做白名单式读取，不把整个 body 透传出去。</p>
     */
    public AjaxResult onRemoteProgress(String clientId, String cloudKey, String json) {
        CloudClient c = findClient(clientId);
        if (c == null) {
            return AjaxResult.error("云游戏客户端不存在: " + clientId);
        }
        if (cloudKey == null || cloudKey.trim().isEmpty() || !cloudKey.trim().equals(c.getCloudKey())) {
            return AjaxResult.error("密钥不匹配");
        }
        applyProgress(clientId, json);
        Map<String, Object> data = progressData(clientId);
        // 顺带把推送间隔下发回去：云机每 N 秒推一次这个 N 永远以服务器配置为准
        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("progressIntervalSec", updateIntervalSeconds());
        settings.put("idleReportIntervalSec", idleReportIntervalSeconds());
        data.put("settings", settings);
        return AjaxResult.success("已记录进度", data);
    }

    private int updateIntervalSeconds() {
        try {
            return Math.max(1, Math.min(300,
                    plugin.getConfig().getInt("cloud.update.progress-interval-seconds", 5)));
        } catch (Throwable ignored) {
            return 5;
        }
    }

    private int idleReportIntervalSeconds() {
        try {
            return Math.max(5, Math.min(3600,
                    plugin.getConfig().getInt("cloud.update.idle-report-interval-seconds", 60)));
        } catch (Throwable ignored) {
            return 60;
        }
    }

    /** 刷新进度：本地上传的制品读服务端任务；外链旧流程才直接问云机。 */
    public AjaxResult pullProgress(String clientId) {
        CloudClient c = findClient(clientId);
        if (c == null) {
            return AjaxResult.error("云游戏客户端不存在: " + clientId);
        }
        if (!CloudClient.isUrl(c.getPath())) {
            return AjaxResult.error("本地页面条目没有客户端包");
        }
        CloudDeployTaskService tasks = taskService();
        CloudDeployTask latest = tasks == null ? null : tasks.latest(c.getId(), CloudDeployTask.KIND_CLIENT);
        if (latest != null) {
            // 方案 B：agent 回调之外再做一次兜底轮询；进度/终态仍以 agent 回报为准
            if (!latest.isTerminal() && CloudDeployTask.MODE_TEMP_URL.equals(latest.getMode())
                    && !c.getIp().isEmpty() && c.getPort() > 0 && !c.getCloudKey().isEmpty()) {
                try {
                    String resp = transport.request(controlEndpoint(c), "/client/redeploy-status", "GET", null,
                            c.getCloudKey(), 8_000L);
                    applyProgress(clientId, resp);
                    CloudDeployTask fresh = tasks.find(String.valueOf(latest.getId()));
                    if (fresh != null) latest = fresh;
                } catch (Throwable t) {
                    LOG.log(Level.FINE, "兜底读取云机客户端进度失败 " + clientId + ": " + t.getMessage());
                }
            }
            UpdateProgress pr = fromTask(latest);
            progressByClient.put(c.getId(), pr);
            if (!latest.isTerminal()) {
                updatingClients.put(c.getId(), pr.startedAt);
            }
            return AjaxResult.success("已刷新进度", progressData(c.getId()));
        }
        if (c.getIp().isEmpty() || c.getPort() <= 0 || c.getCloudKey().isEmpty()) {
            return AjaxResult.error("该机器尚未上报设备地址/密钥");
        }
        try {
            String resp = transport.request(controlEndpoint(c), "/client/redeploy-status", "GET", null,
                    c.getCloudKey(), 8_000L);
            applyProgress(clientId, resp);
            return AjaxResult.success("已刷新进度", progressData(clientId));
        } catch (Throwable t) {
            return AjaxResult.error("读取云机进度失败：" + t.getMessage());
        }
    }

    /** ERP 列表用：拿一台机器当前的进度快照（没有则返回 null）。 */
    public UpdateProgress progressOf(String clientId) {
        if (clientId == null) {
            return null;
        }
        UpdateProgress pr = progressByClient.get(clientId);
        if (pr != null) {
            return pr;
        }
        CloudDeployTaskService tasks = taskService();
        CloudDeployTask t = tasks == null ? null : tasks.latest(clientId, CloudDeployTask.KIND_CLIENT);
        return t == null ? null : fromTask(t);
    }

    private void applyProgress(String clientId, String json) {
        String state = field(json, "state");
        if (state.isEmpty()) {
            return;
        }
        UpdateProgress pr = progressByClient.computeIfAbsent(clientId, k -> new UpdateProgress());
        if (isTerminal(pr.state) && ("queued".equals(state) || "accepted".equals(state)
                || "uploading".equals(state) || "verifying".equals(state) || "installing".equals(state))) {
            // 云机开了新任务：重置这一次的进度
            pr = new UpdateProgress();
            progressByClient.put(clientId, pr);
        }
        long now = System.currentTimeMillis();
        pr.state = state;
        pr.bytes = longField(json, "bytes");
        pr.total = longField(json, "total");
        pr.percent = intField(json, "percent");
        pr.speedBps = longField(json, "speedBps");
        pr.etaSec = intField(json, "etaSec");
        pr.error = field(json, "error");
        String version = field(json, "version");
        if (!version.isEmpty()) {
            pr.version = version;
        }
        pr.updatedAt = now;
        if (pr.startedAt == 0) {
            pr.startedAt = now;
        }
        if ("done".equals(state)) {
            markDone(clientId, field(json, "sha256"), version);
        } else if ("failed".equals(state)) {
            pr.finishedAt = now;
            updatingClients.remove(clientId);
            progressPackages.remove(clientId);
            if (!pr.error.isEmpty()) {
                updateErrors.put(clientId, pr.error);
            }
        } else {
            updatingClients.put(clientId, pr.startedAt);
        }
        // 云机主动回报进度时同步服务端下发任务（方案 B 拉取与推送安装阶段都靠它推进）
        CloudDeployTaskService tasks = taskService();
        CloudDeployTask active = tasks == null ? null : tasks.active(clientId, CloudDeployTask.KIND_CLIENT);
        if (active != null) {
            tasks.remoteProgress(String.valueOf(active.getId()), state, pr.bytes, pr.total,
                    pr.percent, pr.speedBps, pr.error);
        }
    }

    private void markDone(String clientId, String sha, String version) {
        long now = System.currentTimeMillis();
        UpdateProgress pr = progressByClient.computeIfAbsent(clientId, k -> new UpdateProgress());
        pr.state = "done";
        pr.percent = 100;
        pr.updatedAt = now;
        pr.finishedAt = now;
        if (!version.isEmpty()) {
            pr.version = version;
        }
        updatingClients.remove(clientId);
        updateErrors.remove(clientId);
        // 客户端刚换了版本，列表里的"版本一致性"缓存立刻作废，否则 120 秒内还显示旧的。
        clientVersionCache.remove(clientId);
        // 直链首次下载成功：把云机算出来的 sha256 回填到制品，之后就有了"digest"
        String packageId = progressPackages.remove(clientId);
        if (sha != null && !sha.trim().isEmpty() && packageId != null && !packageId.isEmpty()) {
            try {
                ClientPackage p = packages.find(packageId);
                if (p != null && p.isLink() && p.getSha256().isEmpty()) {
                    packages.backfillSha(packageId, sha, pr.total);
                }
            } catch (Throwable t) {
                LOG.log(Level.FINE, "回填 sha256 失败 " + clientId + ": " + t.getMessage());
            }
        }
        LOG.info("客户端 " + clientId + " 更新完成（version=" + pr.version + "）");
    }

    private Map<String, Object> progressData(String clientId) {
        Map<String, Object> data = new LinkedHashMap<>();
        UpdateProgress pr = progressByClient.get(clientId);
        if (pr == null) {
            data.put("state", "idle");
            return data;
        }
        data.put("state", pr.state);
        data.put("version", pr.version);
        data.put("bytes", pr.bytes);
        data.put("total", pr.total);
        data.put("percent", pr.percent);
        data.put("speedBps", pr.speedBps);
        data.put("etaSec", pr.etaSec);
        data.put("error", pr.error);
        data.put("detail", pr.detail);
        data.put("startedAt", pr.startedAt);
        data.put("updatedAt", pr.updatedAt);
        data.put("finishedAt", pr.finishedAt);
        data.put("urlHost", pr.urlHost);
        return data;
    }

    private static String hostOf(String url) {
        try {
            String host = new URL(url).getHost();
            return host == null ? "" : host;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String field(String json, String name) {
        if (json == null) {
            return "";
        }
        Matcher m = Pattern.compile("\"" + Pattern.quote(name) + "\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
        return m.find() ? m.group(1) : "";
    }

    private static long longField(String json, String name) {
        if (json == null) {
            return 0;
        }
        Matcher m = Pattern.compile("\"" + Pattern.quote(name) + "\"\\s*:\\s*(\\d+)").matcher(json);
        return m.find() ? Long.parseLong(m.group(1)) : 0;
    }

    private static int intField(String json, String name) {
        long v = longField(json, name);
        return (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, v));
    }

    /** 当前该客户端是否正在更新（ERP/状态展示可用）。 */
    public boolean isUpdating(String clientId) {
        return updatingClients.containsKey(clientId);
    }

    /** 最近一次更新失败原因（空 = 没有失败记录）。 */
    public String updateErrorOf(String clientId) {
        String err = clientId == null ? null : updateErrors.get(clientId);
        return err == null ? "" : err;
    }

    /**
     * ERP「下发更新」：不等会话、立刻把版本号推给指定机器。
     *
     * <p>与玩家点击触发的更新是同一条链路（verify → 下载 → sha256 → 解包 → 换目录），
     * 区别只在于发起者。三件事必须在这里挡住：机器正被占用（换目录会把正在跑的游戏拽掉）、
     * 已经在更新、以及没配包地址。</p>
     */
    public AjaxResult pushUpdate(String clientId) {
        return AjaxResult.error("请选择要下发的客户端包");
    }

    public AjaxResult pushUpdate(String clientId, String packageId) {
        return pushUpdate(clientId, packageId, CloudDeployTask.MODE_PUSH);
    }

    public AjaxResult pushUpdate(String clientId, String packageId, String mode) {
        String deployMode = normalizeDeployMode(mode);
        CloudClient c = findClient(clientId);
        if (c == null) {
            return AjaxResult.error("云游戏客户端不存在: " + clientId);
        }
        if (!CloudClient.isUrl(c.getPath())) {
            return AjaxResult.error("本地页面条目没有客户端包，不需要下发更新");
        }
        if (c.getIp().isEmpty() || c.getPort() <= 0 || c.getCloudKey().isEmpty()) {
            return AjaxResult.error("该机器尚未上报设备地址/密钥，无法下发");
        }
        if (isBusy(clientId)) {
            return AjaxResult.error("该机器正被会话占用，请先结束会话再下发更新");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        if (updatingClients.containsKey(clientId)) {
            data.put("updating", true);
            return AjaxResult.success("该机器正在更新中，请稍候", data);
        }
        ClientPackage pkg = packageId == null || packageId.trim().isEmpty()
                ? null : (packages == null ? null : packages.find(packageId.trim()));
        if (pkg == null || !pkg.isCloud() || !pkg.isEnabled()) {
            return AjaxResult.error("请选择可用的云游戏客户端包（客户端管理 → 客户端库）");
        }
        String want = pkg.getVersion();
        String url = packages.urlOf(pkg);
        File local = localPackageFile(pkg);
        if (want.isEmpty()) {
            return AjaxResult.error("客户端包没有版本号，无法比对");
        }
        if (local == null && url.isEmpty()) {
            return AjaxResult.error("该制品没有可用的本地文件或直链地址");
        }
        // 手动下发是"我就是要现在更新"：先清掉上次的失败记录，否则 ensureClientVersion 会一直拦着
        updateErrors.remove(clientId);
        data.put("updating", true);
        data.put("version", want);
        data.put("packageId", pkg.getId());
        if (local != null) {
            String err = CloudDeployTask.MODE_TEMP_URL.equals(deployMode)
                    ? startTempUrlUpdateLocal(c, pkg)
                    : startPushUpdateLocal(c, pkg);
            if (err != null) {
                return AjaxResult.error(err);
            }
            directory.setPackageReference(clientId, pkg.getId());
            CloudDeployTask latest = taskService() == null ? null
                    : taskService().latest(clientId, CloudDeployTask.KIND_CLIENT);
            String taskId = latest == null || latest.getId() == null ? "" : String.valueOf(latest.getId());
            data.put("mode", deployMode);
            data.put("taskId", taskId);
            if (latest != null) {
                data.put("task", CloudDeployTaskService.toMap(latest));
                data.put("progress", CloudDeployTaskService.toProgressMap(latest));
            }
            if (CloudDeployTask.MODE_TEMP_URL.equals(deployMode)) {
                return AjaxResult.success("已创建临时下载任务" + (taskId.isEmpty() ? "" : "（任务 #" + taskId + "）")
                        + "，云机正在后台拉取版本 " + want + " 并安装", data);
            }
            return AjaxResult.success("已创建下发任务" + (taskId.isEmpty() ? "" : "（任务 #" + taskId + "）")
                    + "，正在上传版本 " + want + " 到 " + c.getName(), data);
        }
        startAsyncUpdate(c, pkg.getId(), want, url, pkg.getSha256(), pkg.getTargetDir());
        directory.setPackageReference(clientId, pkg.getId());
        data.put("mode", "pull");
        data.put("url", url);
        return AjaxResult.success("已开始向 " + c.getName() + " 下发版本 " + want, data);
    }

    /** 会话状态：浏览器侧的包装页靠它决定"什么时候跳回选择页"。 */
    public AjaxResult status(String sessionId) {
        Session s = sessionId == null ? null : sessions.get(sessionId);
        if (s == null) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("state", "ended");
            data.put("reason", "not-found");
            return AjaxResult.success("会话不存在", data);
        }
        refresh(s, false);
        return statusData(s, "ok");
    }

    /** 会话状态载荷（状态/心跳共用一个形状，页面只写一套解析）。 */
    private AjaxResult statusData(Session s, String msg) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("state", s.state);
        data.put("gameState", s.gameState);
        data.put("player", s.player);
        data.put("clientId", s.clientId);
        data.put("pool", s.pool);
        data.put("stage", s.stage);
        data.put("stageIndex", stageIndex(s.stage));
        // 进服判定的结果：页面靠 joined + revealInMs 决定什么时候揭遮罩，
        // joinIp/joinBrand 只是给玩家和管理员看的审计信息，不参与判定。
        data.put("joined", s.joined);
        data.put("joinIp", s.joinIp);
        data.put("joinBrand", s.joinBrand);
        // 首连失败自动重试的次数：>0 且 joined=false 时，页面要重新盖上遮罩显示"正在重试"。
        // 只下发次数，不下发时刻 —— 页面不需要知道"什么时候重试的"，只需要知道"正在重试"。
        data.put("joinRetry", s.joinRetry);
        // 「保存并重启当前会话」序号与提示：序号递增触发玩家页重新盖遮罩；
        // restartNotice 在玩家重新进服（markJoined）后由服务端清空，页面据此知道可以揭开。
        data.put("restartSeq", s.restartSeq);
        data.put("restartNotice", (s.restartNotice != null && System.currentTimeMillis() < s.restartNoticeUntil)
                ? s.restartNotice : "");
        // 用户 IP（浏览器源地址），与会话监控同一口径
        data.put("ownerIp", s.getOwnerIp());
        data.put("minHoldSeconds", minHoldSeconds());
        long hold = minHoldSeconds() * 1000L;
        data.put("revealInMs", s.joined
                ? Math.max(0L, s.joinedAt + hold - System.currentTimeMillis())
                : -1L);
        // 画面地址只给"正在跑"的会话：页面拿到后才设 iframe src（地址含会话专属随机段，
        // 令牌在片段里；拿不到就保持空白，不会退化成任何人都能打开的固定地址）
        if (Session.STATE_RUNNING.equals(s.state)) {
            data.put("liveUrl", liveUrlOf(s));
        }
        return AjaxResult.success(msg, data);
    }

    /** 阶段序号：1 工作区 / 2 JVM / 3 连服 / 4 画面（页面用它画四步清单）。 */
    private static int stageIndex(String stage) {
        if (Session.STAGE_WORKSPACE.equals(stage)) {
            return 1;
        }
        if (Session.STAGE_JVM.equals(stage)) {
            return 2;
        }
        if (Session.STAGE_JOIN.equals(stage)) {
            return 3;
        }
        if (Session.STAGE_SCREEN.equals(stage)) {
            return 4;
        }
        return 0;
    }

    /** 主动结束会话（玩家点“结束”或看门狗判定游戏已退出）。 */
    public AjaxResult end(String sessionId) {
        Session s = sessionId == null ? null : sessions.get(sessionId);
        if (s == null) {
            return AjaxResult.success("会话已结束", null);
        }
        finish(s, "requested");
        return AjaxResult.success("会话已结束", null);
    }

    /**
     * 浏览器心跳：包装页每 10 秒（{@code cloud.heartbeat.interval-seconds}）打一次。
     *
     * <p>玩家直接关掉标签页后，JS 不会发任何"再见"——只有靠"这个会话再没人吭声"来判定。
     * 心跳与状态轮询共用同一个页面，页面被节流时两者一起变慢，因此判离阈值必须留足余量。</p>
     */
    public AjaxResult heartbeat(String sessionId) {
        Session s = sessionId == null ? null : sessions.get(sessionId);
        Map<String, Object> data = new LinkedHashMap<>();
        if (s == null) {
            data.put("state", Session.STATE_ENDED);
            data.put("reason", "not-found");
            return AjaxResult.success("会话不存在", data);
        }
        s.lastHeartbeatAt = System.currentTimeMillis();
        s.heartbeatSeen = true;
        return statusData(s, "ok");
    }

    public void startWatchdog() {
        if (watchdog != null) {
            return;
        }
        watchdog = plugin.getServer().getScheduler().runTaskTimerAsynchronously(
                plugin, this::watch, 100L, 100L);
        // 玩家上线事件读的是 Bukkit 状态，必须留在主线程：每 2 秒扫一遍"连服务器"阶段
        stageTask = plugin.getServer().getScheduler().runTaskTimer(
                plugin, this::scanJoins, 40L, 40L);
        // 进度兜底：云机 5 秒推一次；推送断了就由这里主动拉，避免 ERP 永远停在 30%
        progressTask = plugin.getServer().getScheduler().runTaskTimerAsynchronously(
                plugin, this::pollStaleProgress, 60L, 60L);
    }

    /**
     * 只对"还处在中间态、且超过 15 秒没收到推送"的设备补拉一次。
     *
     * <p>正常情况下这条路径一次都不会走（推送足够密），它的作用是在云机重启、
     * 网络抖动、或 ERP 刚打开时不让进度停在旧值上。</p>
     */
    private void pollStaleProgress() {
        long now = System.currentTimeMillis();
        for (Map.Entry<String, UpdateProgress> e : progressByClient.entrySet()) {
            UpdateProgress pr = e.getValue();
            if (isTerminal(pr.state)) {
                continue;
            }
            if (now - pr.updatedAt < PROGRESS_STALE_MS) {
                continue;
            }
            try {
                pullProgress(e.getKey());
            } catch (Throwable t) {
                LOG.log(Level.FINE, "补拉进度失败 " + e.getKey() + ": " + t.getMessage());
            }
        }
        // 超过 15 分钟没有任何进展的中间态，判失败，别让 ERP 一直转圈
        for (Map.Entry<String, UpdateProgress> e : progressByClient.entrySet()) {
            UpdateProgress pr = e.getValue();
            if (!isTerminal(pr.state) && now - pr.updatedAt > UPDATE_MAX_MS) {
                pr.state = "failed";
                pr.error = "更新长时间没有进展（超过 " + (UPDATE_MAX_MS / 60000) + " 分钟）";
                pr.finishedAt = now;
                pr.updatedAt = now;
                updatingClients.remove(e.getKey());
                updateErrors.put(e.getKey(), pr.error);
                LOG.warning("客户端 " + e.getKey() + " 更新超时：" + pr.error);
            }
        }
    }

    private static boolean isTerminal(String state) {
        return "done".equals(state) || "failed".equals(state) || "idle".equals(state);
    }

    public void stopWatchdog() {
        BukkitTask t = watchdog;
        watchdog = null;
        if (t != null) {
            try {
                t.cancel();
            } catch (Throwable ignored) {
            }
        }
        BukkitTask st = stageTask;
        stageTask = null;
        if (st != null) {
            try {
                st.cancel();
            } catch (Throwable ignored) {
            }
        }
        BukkitTask pt = progressTask;
        progressTask = null;
        if (pt != null) {
            try {
                pt.cancel();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 某客户端是否正被占用（ERP/选择页展示用）。 */
    public boolean isBusy(String clientId) {
        return slots.containsKey(clientId);
    }

    /** 是否存在未结束的会话（比槽位表更保守，供删除/重启这类破坏性操作判断）。 */
    public boolean hasActiveSessions(String clientId) {
        if (clientId == null) {
            return false;
        }
        for (Session s : sessions.values()) {
            if (clientId.equals(s.clientId) && !Session.STATE_ENDED.equals(s.state)) {
                return true;
            }
        }
        return false;
    }

    /** 该云机是否有"上一轮结束没被远端确认"的残留（删除/重启必须先清掉）。 */
    public boolean hasUnconfirmedEnd(String clientId) {
        return clientId != null && unconfirmedEnds.containsKey(clientId);
    }

    /**
     * 管理员强制结束该云机的所有活动会话。
     *
     * <p>与玩家点“结束”的区别：这里等远端 /session/end 的结果，失败会在
     * {@link #unconfirmedEnds} 留标记，后续删除/重启一律拒绝，避免出现
     * “本地以为空了、云机游戏还在跑”的幽灵桌面。无活动会话时不调用远端，
     * 按用户规则直接视为已关闭；但若存在旧的未确认记录，会重试一次 /session/end。</p>
     */
    public AjaxResult forceEnd(String clientId, String reason) {
        String id = clientId == null ? "" : clientId.trim();
        if (id.isEmpty()) {
            return AjaxResult.error("缺少云机 ID");
        }
        CloudClient target = findClient(id);
        if (target == null) {
            return AjaxResult.error("客户端不存在: " + id);
        }
        if (!acquireAdminOp(id)) {
            return AjaxResult.error("该云机已有管理操作在进行，请稍后重试");
        }
        try {
            List<Session> active = new ArrayList<>();
            Session last = null;
            for (Session s : sessions.values()) {
                if (id.equals(s.clientId)) {
                    last = s;
                    if (!Session.STATE_ENDED.equals(s.state)) {
                        active.add(s);
                    }
                }
            }
            List<Map<String, Object>> result = new ArrayList<>();
            boolean partial = false;
            boolean retried = false;
            if (!active.isEmpty()) {
                for (Session s : active) {
                    boolean ok = finishWithResult(s, "admin-forced:" + (reason == null ? "" : reason));
                    if (!ok) {
                        partial = true;
                    }
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("sessionId", s.sessionId);
                    row.put("ended", true);
                    row.put("remoteConfirmed", ok);
                    result.add(row);
                }
            } else if (last != null && hasUnconfirmedEnd(id)) {
                retried = true;
                boolean ok = tryRemoteEnd(last);
                if (ok) {
                    unconfirmedEnds.remove(id);
                } else {
                    partial = true;
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("sessionId", last.sessionId);
                row.put("ended", true);
                row.put("remoteConfirmed", ok);
                result.add(row);
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("clientId", id);
            data.put("alreadyClosed", active.isEmpty() && !retried);
            data.put("partial", partial);
            data.put("sessions", result);
            String message;
            if (partial) {
                message = "强制结束已下发，但远端未确认；删除/重启仍被锁定";
            } else if (active.isEmpty() && !retried) {
                message = "该云机当前没有活动会话（按已关闭处理）";
            } else if (retried) {
                message = "上一次未确认的结束已重试并确认";
            } else {
                message = "已强制结束 " + active.size() + " 个会话";
            }
            return AjaxResult.success(message, data);
        } catch (Throwable t) {
            return AjaxResult.error("强制结束失败：" + t.getMessage());
        } finally {
            releaseAdminOp(id);
        }
    }

    /** 空闲时重启云机游戏；占用中或上一轮结束未确认时拒绝。 */
    public AjaxResult restartGame(String clientId) {
        String id = clientId == null ? "" : clientId.trim();
        if (id.isEmpty()) {
            return AjaxResult.error("缺少云机 ID");
        }
        if (!acquireAdminOp(id)) {
            return AjaxResult.error("该云机已有管理操作在进行，请稍后重试");
        }
        try {
            CloudClient c = findClient(id);
            if (c == null) {
                return AjaxResult.error("客户端不存在: " + id);
            }
            if (isBusy(id)) {
                return AjaxResult.error("云机占用中，不能重启；请先强制结束会话");
            }
            if (hasActiveSessions(id)) {
                return AjaxResult.error("云机仍有未结束会话，请先强制结束会话");
            }
            if (hasUnconfirmedEnd(id)) {
                return AjaxResult.error("上一轮结束未确认，请先重试强制结束");
            }
            if (c.getIp().isEmpty() || c.getPort() <= 0) {
                return AjaxResult.error("该云机未上报有效地址，无法重启");
            }
            CloudControlClient.Result r = CloudControlClient.restart(c, tlsConfig());
            if (!r.ok) {
                return AjaxResult.error("重启失败：" + r.error);
            }
            return AjaxResult.success("重启指令已发送", null);
        } catch (Throwable t) {
            return AjaxResult.error("重启失败：" + t.getMessage());
        } finally {
            releaseAdminOp(id);
        }
    }

    /**
     * 读这台云机的**生效配置**：{@code GET /api/v1/control/ops/config}。
     *
     * <p>正文原样回给前端，不在这里解析。那份 JSON 有 24 个键（name/brief/value/raw/
     * source/tier/writable + groups），解析一遍就是在 Java 里把同一份契约实现第二次，
     * 而前端本来就要 {@code JSON.parse} 它来画表。这里只做一件 Java 该做的事：
     * 把"能不能连上、口令对不对"讲清楚。</p>
     *
     * <p>不占 adminOp 锁：读配置不改任何东西，也不碰会话；把只读操作排进管理队列只会
     * 让"重启游戏"和"看一眼配置"互相等待。</p>
     */
    public AjaxResult machineConfig(String clientId) {
        String id = clientId == null ? "" : clientId.trim();
        if (id.isEmpty()) {
            return AjaxResult.error("缺少云机 ID");
        }
        CloudClient c = findClient(id);
        if (c == null) {
            return AjaxResult.error("客户端不存在: " + id);
        }
        if (c.getIp() == null || c.getIp().trim().isEmpty() || c.getPort() <= 0) {
            return AjaxResult.error("该云机未上报有效地址，无法读取配置");
        }
        CloudControlClient.Result r = CloudControlClient.fetch(c, "ops/config", tlsConfig());
        if (!r.ok) {
            return AjaxResult.error("读取云机配置失败：" + r.error);
        }
        return AjaxResult.success("ok", r.body);
    }

    /**
     * 改这台云机上的一个配置键：{@code POST /api/v1/control/ops/config/set}。
     *
     * <p>分级由云机决定，不由这里决定：{@code restart} 档接受并标"重启后生效"，
     * {@code bootstrap}（目录/证书）与 {@code derived}（绑定时派生）会被云机拒绝并
     * 带原因回来。这里若自己再判一遍，两处规则迟早不一致 —— 谁拥有那份文件，
     * 谁才有资格说"能不能改"。</p>
     */
    public AjaxResult setMachineConfig(String clientId, String key, String value) {
        String id = clientId == null ? "" : clientId.trim();
        if (id.isEmpty()) {
            return AjaxResult.error("缺少云机 ID");
        }
        String name = key == null ? "" : key.trim();
        // 键名唯一允许的形态：它会被拼进 JSON 与日志，是这条链路上唯一的外部输入。
        if (!name.matches("[a-z0-9_]{1,40}")) {
            return AjaxResult.error("配置键名不合法: " + name);
        }
        if (value == null) {
            return AjaxResult.error("缺少配置值");
        }
        if (!acquireAdminOp(id)) {
            return AjaxResult.error("该云机已有管理操作在进行，请稍后重试");
        }
        try {
            CloudClient c = findClient(id);
            if (c == null) {
                return AjaxResult.error("客户端不存在: " + id);
            }
            if (c.getIp() == null || c.getIp().trim().isEmpty() || c.getPort() <= 0) {
                return AjaxResult.error("该云机未上报有效地址，无法写配置");
            }
            String body = "{\"key\":\"" + name + "\",\"value\":\""
                    + com.github.cocosoys.mc.webgame.cloud.Json.escapeFull(value) + "\"}";
            CloudControlClient.Result r = CloudControlClient.control(c, "ops/config/set", body, tlsConfig());
            if (!r.ok) {
                return AjaxResult.error("保存失败：" + r.error);
            }
            // 云机的回包已经是人话（"值没有变化，未写盘" / restart_required），
            // 这里只说结论与后果，不重复整份 JSON。
            boolean changed = r.body.contains("\"changed\":true");
            boolean restart = r.body.contains("\"restart_required\":true");
            String message;
            if (!changed) {
                message = "值没有变化，未写盘";
            } else if (restart) {
                message = "已保存 " + name + " = " + value + "；重启云机服务（或下次重启）后生效";
            } else {
                message = "已保存 " + name + " = " + value;
            }
            return AjaxResult.success(message, null);
        } catch (Throwable t) {
            return AjaxResult.error("保存失败：" + t.getMessage());
        } finally {
            releaseAdminOp(id);
        }
    }

    private boolean acquireAdminOp(String clientId) {
        return adminOps.add(clientId);
    }
    private void releaseAdminOp(String clientId) {
        adminOps.remove(clientId);
    }

    // ===== #10 ERP 云机维护中心：代理 agent 维护 API + 带令牌跳转 =====

    /** 维护页直连地址（已绑定时带一次性可用的 cloud_key；不写日志）。 */
    public AjaxResult maintenanceLink(String clientId) {
        CloudClient c = findClient(clientId == null ? "" : clientId.trim());
        if (c == null) {
            return AjaxResult.error("客户端不存在: " + clientId);
        }
        String url = com.github.cocosoys.mc.webgame.cloud.AgentEndpoints.adminUrl(plugin, c);
        if (url == null || url.isEmpty()) {
            return AjaxResult.error("该云机未上报有效 IP，无法生成维护页地址");
        }
        java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("url", url);
        data.put("base", com.github.cocosoys.mc.webgame.cloud.AgentEndpoints.displayBase(plugin, c));
        data.put("scheme", com.github.cocosoys.mc.webgame.cloud.AgentEndpoints.scheme(plugin, c));
        data.put("port", com.github.cocosoys.mc.webgame.cloud.AgentEndpoints.port(plugin, c));
        data.put("hasToken", c.getCloudKey() != null && !c.getCloudKey().trim().isEmpty());
        return AjaxResult.success("ok", data);
    }

    /**
     * 代理访问 agent 维护 API：浏览器只访问 ERP，cloud_key 留在服务端。
     * api 走白名单，不把任意路径透传给云机（避免把代理变成 SSRF 跳板）。
     */
    public AjaxResult maintenanceProxy(String clientId, String api, String name, String value, int lines) {
        CloudClient c = findClient(clientId == null ? "" : clientId.trim());
        if (c == null) {
            return AjaxResult.error("客户端不存在: " + clientId);
        }
        if (c.getIp() == null || c.getIp().trim().isEmpty()) {
            return AjaxResult.error("该云机未上报有效 IP，无法访问维护接口");
        }
        String a = api == null ? "" : api.trim().toLowerCase(java.util.Locale.ROOT);
        String method = "GET";
        String path;
        String body = null;
        if ("overview".equals(a)) {
            path = "/admin/api/overview";
        } else if ("config".equals(a)) {
            path = "/admin/api/config";
        } else if ("config/set".equals(a)) {
            String k = keyName(name);
            if (k.isEmpty()) {
                return AjaxResult.error("配置键名不合法");
            }
            path = "/admin/api/config";
            method = "POST";
            body = "{\"set\":{\"" + k + "\":\"" + com.github.cocosoys.mc.webgame.cloud.Json.escapeFull(value == null ? "" : value) + "\"}}";
        } else if ("service".equals(a)) {
            String act = value == null ? "" : value.trim().toLowerCase(java.util.Locale.ROOT);
            if (!"start".equals(act) && !"stop".equals(act) && !"restart".equals(act)) {
                return AjaxResult.error("service 只支持 start / stop / restart");
            }
            path = "/admin/api/service";
            method = "POST";
            body = "{\"action\":\"" + act + "\"}";
        } else if ("logs".equals(a)) {
            String n = name == null ? "" : name.trim();
            if (!n.matches("[A-Za-z0-9_.-]{1,80}")) {
                return AjaxResult.error("日志名不合法");
            }
            int ln = lines <= 0 ? 200 : Math.min(lines, 5000);
            String enc;
            try {
                enc = java.net.URLEncoder.encode(n, "UTF-8");
            } catch (java.io.UnsupportedEncodingException uee) {
                enc = n;
            }
            path = "/admin/api/logs?name=" + enc + "&lines=" + ln;
        } else if ("diagnose".equals(a)) {
            path = "/admin/api/diagnose";
            method = "POST";
            body = "{}";
        } else if ("update/check".equals(a)) {
            path = "/admin/api/update/check";
        } else if ("update/apply".equals(a)) {
            path = "/admin/api/update/apply";
            method = "POST";
            body = "{}";
        } else if ("binding".equals(a)) {
            path = "/admin/api/binding";
        } else if ("binding/unbind".equals(a)) {
            path = "/admin/api/binding/unbind";
            method = "POST";
            body = "{}";
        } else if ("env/clear".equals(a)) {
            path = "/admin/api/env/clear";
            method = "POST";
            body = "{\"confirm\":\"CLEAR\"}";
        } else if ("audit".equals(a)) {
            path = "/admin/api/audit";
        } else {
            return AjaxResult.error("不支持的维护接口: " + api);
        }
        String key = c.getCloudKey() == null ? "" : c.getCloudKey();
        String base = com.github.cocosoys.mc.webgame.cloud.AgentEndpoints.displayBase(plugin, c);
        try {
            String resp = transport.request(controlEndpoint(c), path, method, body, key,
                    "diagnose".equals(a) ? 150_000L : ("logs".equals(a) || "overview".equals(a) ? 45_000L : 60_000L));
            if (resp != null && resp.contains("\"auth_required\":true")) {
                return AjaxResult.error("云机维护接口需要令牌：请确认云机已绑定且 ERP 已同步 cloud_key（" + base + "）");
            }
            return AjaxResult.success("ok", resp);
        } catch (Exception e) {
            LOG.warning("云机维护代理失败 client=" + clientId + " api=" + a + " base=" + base + " err=" + e.getMessage());
            return AjaxResult.error("云机维护接口调用失败（" + base + "）：" + e.getMessage());
        }
    }

    private static String keyName(String raw) {
        String n = raw == null ? "" : raw.trim();
        if (n.isEmpty() || n.length() > 40) {
            return "";
        }
        for (int i = 0; i < n.length(); i++) {
            char ch = n.charAt(i);
            if (!((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '_')) {
                return "";
            }
        }
        return n;
    }

    /** 出站 TLS 策略（cloud.probe.*）：与健康探针、outbox、控制通道、重启共用同一份实现。 */
    private CloudTlsConfig tlsConfig() {
        return CloudTlsConfig.from(plugin);
    }

    /**
     * 当前会话快照（含已结束但还没被清理的记录）。
     *
     * <p>ERP 的「会话监控」直接合并这份数据，不再依赖页面心跳表：云游戏会话的真相
     * 只有这里一处（槽位、阶段、进服判定都在本对象里）。</p>
     */
    public List<Session> snapshotSessions() {
        return new ArrayList<>(sessions.values());
    }

    // ===== 内部 =====

    private void watch() {
        long now = System.currentTimeMillis();
        long timeoutMs = heartbeatTimeoutSeconds() * 1000L;
        boolean hbOn = heartbeatEnabled();
        for (Session s : sessions.values()) {
            if (!Session.STATE_RUNNING.equals(s.state)) {
                continue;
            }
            refresh(s, false);
            // 游戏已退出：立刻清工作区并释放槽位，页面随后跳回选择页
            if ("stopped".equals(s.gameState)) {
                // ① 明确标记优先：云机自己说「我在重启」（restart() 先立旗、start 成功后撤旗）。
                //    这时候不用猜 —— 猜的那条（②）在重启慢于宽限期时就会误判。
                if (s.restarting && s.restartingSince > 0
                        && now / 1000 - s.restartingSince < RESTART_MARKER_MAX_SECONDS) {
                    if (!s.restartMarkerLogged) {
                        s.restartMarkerLogged = true;
                        LOG.info("会话 " + s.sessionId + " 云机报告正在重启（标记 "
                                + (now / 1000 - s.restartingSince) + " 秒前落下），会话保持");
                    }
                    continue;
                }
                // ② 例外兜底：主动重启窗口。画质切档 / 下发更新都是"先停几十秒再起"，
                // 见 restartGraceSeconds()。宽限期从"最后一次看到在跑"起算，
                // 用于标记没写成功 / 旧版本 agent 没透传时的兼容。
                long graceMs = restartGraceSeconds() * 1000L;
                if (s.lastGameUpAt > 0 && now - s.lastGameUpAt < graceMs) {
                    if (!s.restartGraceLogged) {
                        s.restartGraceLogged = true;
                        LOG.info("会话 " + s.sessionId + " 游戏已停，按客户端重启宽限 "
                                + restartGraceSeconds() + " 秒处理（画质切档/重启）");
                    }
                    continue;
                }
                finish(s, "game-stopped");
                continue;
            }
            if (gameUp(s.gameState)) {
                s.restartGraceLogged = false;
                s.restartMarkerLogged = false;
            }
            // 首连失败自动重试（每个会话一次）：进服后不到 join-retry-short-seconds 秒就掉线，
            // 是「客户端第一次进世界超时」的典型形态（1.20.1 冷世界加载超出客户端 30 秒硬超时，
            // 进程还活着、遮罩已经揭开，玩家只看到 Timed out）。此时重启一次客户端几乎必然成功。
            //
            // 只在掉线后 20 秒内判一次：leftAt 是会被后续逻辑复用的旧值，不做这个时间窗，
            // 玩家正常玩完退出（在服时间通常远超阈值）或长时间挂机后掉线都会被误判。
            // 这是全部 stage 逻辑里唯一允许「回退」的地方 —— 页面要靠它重新盖上遮罩显示重试。
            if (joinRetryEnabled() && !s.restored && s.joined && s.joinRetry < 1 && s.leftAt > 0
                    && now - s.leftAt < 20_000L
                    && s.leftAt - s.joinedAt < joinRetryShortSeconds() * 1000L) {
                s.joinRetry++;
                s.joinRetryAt = now;
                boolean sent = restartForJoinRetry(s);
                LOG.warning("会话 " + s.sessionId + " 玩家进服后 " + ((s.leftAt - s.joinedAt) / 1000)
                        + " 秒即掉线（判定为首连进世界超时），自动重启客户端重试一次："
                        + (sent ? "指令已发送" : "指令发送失败，仍尝试重连"));
                s.joined = false;
                s.joinedAt = 0;
                s.leftAt = 0;
                s.screenAt = 0;
                s.stage = Session.STAGE_JVM;
                // 重新给启动兜底计时：否则重试还没走完就被 startup-timeout 判死
                s.armAt = now;
                s.lastGameUpAt = now;
                continue;
            }
            // 启动兜底：进程起来后 startup-timeout 秒还没看到「可信进服」，就别再占着机器
            if (!s.joined && s.armAt > 0 && now - s.armAt > startupTimeoutSeconds() * 1000L) {
                LOG.warning("会话 " + s.sessionId + " 游戏进程已起 " + ((now - s.armAt) / 1000)
                        + " 秒仍未见云机进服（云机 " + s.clientId + "），按超时结束并释放槽位");
                finish(s, "join-timeout");
                continue;
            }
            // 进服后 join-window 秒内页面仍没回执「画面已载入」：阶段按进服推进，
            // 不再把第 4 格悬着（画面本身在 iframe 里，页面自己会揭遮罩）
            if (s.joined && !Session.STAGE_SCREEN.equals(s.stage)
                    && now - s.joinedAt > joinWindowSeconds() * 1000L) {
                s.stage = Session.STAGE_SCREEN;
                s.screenAt = now;
                LOG.info("会话 " + s.sessionId + " 进服后 " + joinWindowSeconds()
                        + " 秒未收到画面回执，按进服判定推进到 screen");
            }
            // 玩家关掉浏览器：只有"浏览器真的发过心跳"之后才开始计时，
            // 否则刚恢复/刚开始的会话会在页面还没加载时被自己判死。
            if (hbOn && s.heartbeatSeen && now - s.lastHeartbeatAt > timeoutMs) {
                LOG.info("会话 " + s.sessionId + " 已 " + ((now - s.lastHeartbeatAt) / 1000)
                        + " 秒没有心跳，判定玩家已离开");
                finish(s, "browser-left");
            }
        }
    }

    /**
     * 启动对齐：插件重启后内存里的槽位表是空的，但云主机上可能还跑着上一轮的会话。
     * <p>有会话就恢复占位并重新开闸（玩家刷新页面能接着看），没有就清干净；会话在、
     * 游戏已经停了则顺手让代理收尾——否则会出现"机器被占着但页面显示空闲"。</p>
     */
    public void reconcileFromAgents() {
        LOG.info("启动对齐：开始核对 " + directory.all().size() + " 个云客户端");
        for (CloudClient c : directory.all()) {
            if (!c.isEnabled() || c.isMissing() || !CloudClient.isUrl(c.getPath())) {
                continue;
            }
            if (c.getIp().isEmpty() || c.getPort() <= 0 || c.getCloudKey().isEmpty()) {
                continue;
            }
            com.github.cocosoys.mc.webgame.cloud.DeviceEndpoint control = controlEndpoint(c);
            String active = "";
            String gameState = "";
            String player = "";
            try {
                String resp = transport.request(control, "/health", "GET", null, c.getCloudKey(), 5_000L);
                active = fieldOf(resp, SESSION_RE);
                gameState = stateOf(resp);
                player = fieldOf(resp, PLAYER_RE_JSON);
            } catch (Throwable t) {
                LOG.log(Level.FINE, "启动对齐查询 " + c.getId() + " 失败: " + t.getMessage());
                continue;
            }
            try {
                if (active == null || active.isEmpty()) {
                    slots.remove(c.getId());
                    if (plugin.getCloudClientPages() != null) {
                        plugin.getCloudClientPages().closeLive(c.getId());
                    }
                    continue;
                }
                if ("stopped".equals(gameState) || "unknown".equals(gameState)) {
                    // 会话记录还在但游戏已经没了：让代理把残留工作区收掉，别把机器白占着
                    LOG.info("启动对齐：客户端 " + c.getId() + " 残留会话 " + active
                            + "（游戏状态 " + gameState + "），通知代理收尾");
                    try {
                        transport.end(control, c.getCloudKey(), 60_000L);
                    } catch (Throwable t) {
                        LOG.log(Level.FINE, "启动对齐收尾失败 " + c.getId() + ": " + t.getMessage());
                    }
                    slots.remove(c.getId());
                    if (plugin.getCloudClientPages() != null) {
                        plugin.getCloudClientPages().closeLive(c.getId());
                    }
                    continue;
                }
                Session s = new Session();
                s.sessionId = active;
                s.clientId = c.getId();
                s.player = player == null || player.isEmpty() ? "" : player;
                s.token = c.getCloudKey();
                s.control = control;
                s.state = Session.STATE_RUNNING;
                s.gameState = gameState;
                // 从代理恢复出来的会话只知道「进程还活着」，不知道玩家在不在服里。
                // 阶段最多给到 jvm；join 必须由进服事件的 IP 判定或兜底巡检补上。
                s.stage = gameUp(gameState) ? Session.STAGE_JVM : Session.STAGE_WORKSPACE;
                s.armAt = gameUp(gameState) ? System.currentTimeMillis() : 0L;
                s.pool = c.getPool();
                s.liveSeg = randomSeg();
                s.createdAt = System.currentTimeMillis();
                s.lastHeartbeatAt = s.createdAt;
                s.heartbeatSeen = false; // 页面还没连上来，先不按心跳计时
                s.restored = true;
                sessions.put(active, s);
                slots.put(c.getId(), active);
                if (plugin.getCloudClientPages() != null) {
                    try {
                        plugin.getCloudClientPages().openLive(c.getId(), s.liveSeg);
                    } catch (Throwable t) {
                        LOG.log(Level.FINE, "启动对齐开闸失败 " + c.getId() + ": " + t.getMessage());
                    }
                }
                LOG.info("启动对齐：客户端 " + c.getId() + " 恢复会话 " + active
                        + "（玩家 " + s.player + "，游戏 " + gameState + "）");
            } catch (Throwable t) {
                LOG.log(Level.WARNING, "启动对齐处理 " + c.getId() + " 失败: " + t);
            }
        }
    }

    /**
     * 「玩家真的进来了」的唯一判定入口（由 {@code PlayerJoinEvent} 调用，主线程）。
     *
     * <p>判据是<b>来源 IP</b>：这台云主机的 {@code cloud-clients.yml} 里 {@code ip} 就是云机自己的
     * 地址，云游戏客户端一定从它出网；eagler（WS 隧道）永远从回环 {@code 127.0.0.1} 进服，
     * 玩家自己电脑上的原生客户端则是玩家自己的地址。名字只做审计——eagler 可以随便填一个名字
     * 冒名顶替，IP 不行。回环地址永远不判成云机。</p>
     */
    public void onPlayerJoin(String playerName, String rawAddress, String brand) {
        String ip = com.github.cocosoys.mc.webgame.cloud.NetAddress.normalizeIp(rawAddress);
        Session s = matchSession(playerName, ip);
        if (s == null) {
            LOG.fine("[进服审计] " + playerName + " 从 " + ip + " 进服（品牌 " + brand
                    + "），当前没有云游戏会话，忽略");
            return;
        }
        boolean fromCloud = isCloudAddress(s, ip);
        LOG.info("[进服审计] 玩家 " + playerName + "（会话 " + s.sessionId + "，云机 " + s.clientId
                + "）来源 " + ip + " 品牌 " + (brand.isEmpty() ? "未知" : brand)
                + " → " + (fromCloud ? "云游戏客户端" : "非云机来源（回环/玩家本机），不判进服"));
        if (!fromCloud) {
            return;
        }
        // 掉线后自己连回来了：清掉"离开"标记，否则它会被首连失败重试逻辑当成
        // "进服不久就掉线"再重启一次客户端（玩家会莫名其妙被踢一次）。
        if (s.joined && s.leftAt > 0 && s.joinName.equals(playerName)
                && com.github.cocosoys.mc.webgame.cloud.NetAddress.sameHost(s.joinIp, ip)) {
            s.leftAt = 0;
            s.joinRetryAt = 0;
            LOG.info("[进服审计] 玩家 " + playerName + " 掉线后重新进服（会话 " + s.sessionId
                    + "），清除离开标记");
            return;
        }
        markJoined(s, playerName, ip, brand, "事件");
    }

    /** 玩家退出：只做审计与记录，会话收尾仍然交给「游戏进程已停」那条硬判据。 */
    public void onPlayerQuit(String playerName, String rawAddress) {
        String ip = com.github.cocosoys.mc.webgame.cloud.NetAddress.normalizeIp(rawAddress);
        brands.remove(playerName);
        for (Session s : sessions.values()) {
            if (s.joined && s.joinName.equals(playerName)
                    && com.github.cocosoys.mc.webgame.cloud.NetAddress.sameHost(s.joinIp, ip)) {
                s.leftAt = System.currentTimeMillis();
                LOG.info("[进服审计] 玩家 " + playerName + " 离开服务器（会话 " + s.sessionId
                        + "，在服 " + ((s.leftAt - s.joinedAt) / 1000) + " 秒）");
                return;
            }
        }
    }

    /** 客户端品牌（{@code MC|Brand}）只进日志，不参与任何判定。 */
    public void noteBrand(String playerName, String brand) {
        if (playerName == null || brand == null || brand.isEmpty()) {
            return;
        }
        brands.put(playerName, brand);
        for (Session s : sessions.values()) {
            if (s.joined && s.joinName.equals(playerName)) {
                s.joinBrand = brand;
                LOG.info("[进服审计] 会话 " + s.sessionId + " 玩家 " + playerName
                        + " 的客户端品牌：" + brand);
                return;
            }
        }
    }

    /** 已记录的品牌（进服事件早于品牌包时，用它补上审计字段）。 */
    public String brandOf(String playerName) {
        String v = playerName == null ? null : brands.get(playerName);
        return v == null ? "" : v;
    }

    /** 阶段 4：页面确认画面真的载入过（{@code POST /cloud/session/screen}）。 */
    public AjaxResult screen(String sessionId) {
        Session s = sessionId == null ? null : sessions.get(sessionId);
        if (s == null) {
            return AjaxResult.success("会话不存在", null);
        }
        if (!s.joined) {
            return AjaxResult.error("玩家还没进服，画面阶段暂不确认");
        }
        if (!Session.STAGE_SCREEN.equals(s.stage)) {
            s.stage = Session.STAGE_SCREEN;
            s.screenAt = System.currentTimeMillis();
            LOG.info("会话 " + s.sessionId + " 画面已载入（进服后 "
                    + ((s.screenAt - s.joinedAt) / 1000) + " 秒）");
        }
        return AjaxResult.success("画面已就绪", null);
    }

    /** 记一次可信进服：阶段推到 join，并留时间戳给页面算揭示倒计时。 */
    private void markJoined(Session s, String playerName, String ip, String brand, String source) {
        if (s.joined) {
            return;
        }
        s.joined = true;
        s.joinedAt = System.currentTimeMillis();
        // 玩家重新进服成功，解除「客户端发生改动，正在重启…」遮罩
        s.restartNotice = "";
        s.restartNoticeUntil = 0;
        s.joinName = playerName == null ? "" : playerName;
        s.joinIp = ip == null ? "" : ip;
        s.joinBrand = brand == null ? "" : brand;
        if (!Session.STAGE_SCREEN.equals(s.stage)) {
            s.stage = Session.STAGE_JOIN;
        }
        LOG.info("会话 " + s.sessionId + " 玩家已进服（" + source + "，云机 " + s.clientId
                + "，来源 " + s.joinIp + "），" + minHoldSeconds() + " 秒后交由页面揭示画面");
    }

    /**
     * 主线程兜底巡检：事件漏掉（插件中途启用、会话从代理恢复）时，用在线玩家表补一次。
     * <p>规则与事件路径完全一致：只有来源等于该会话云机 IP 才算数，回环永远不算。</p>
     */
    private void scanJoins() {
        // 1.6.4 的 getOnlinePlayers() 返回 Player[]，直接调用会 NoSuchMethodError，走适配层
        for (Player p : com.github.cocosoys.mc.webgame.util.OnlinePlayers.get()) {
            String ip = com.github.cocosoys.mc.webgame.cloud.NetAddress.normalizeIp(
                    p.getAddress() == null || p.getAddress().getAddress() == null
                    ? "" : p.getAddress().getAddress().getHostAddress());
            Session s = matchSession(p.getName(), ip);
            if (s == null || s.joined || !isCloudAddress(s, ip)) {
                continue;
            }
            // 「保存并重启」期间旧客户端可能仍在在线表里残留（连接尚未超时断开），
            // 巡检只看 !s.joined，若把残留的旧 soys 当成新客户端进服，会提前 markJoined
            // 清掉 restartNotice 并揭开遮罩。restartNotice 未过期期间只信 PlayerJoinEvent
            // 事件路径（onPlayerJoin）上报的真实新进服。
            if (s.restartNotice != null && !s.restartNotice.isEmpty()
                    && System.currentTimeMillis() < s.restartNoticeUntil) {
                continue;
            }
            LOG.info("[进服审计] 巡检补记：" + p.getName() + " 来源 " + ip
                    + " 与会话 " + s.sessionId + " 的云机地址一致");
            markJoined(s, p.getName(), ip, brandOf(p.getName()), "巡检");
        }
    }

    /**
     * 找到这次进服属于哪个会话：先按来源 IP 与会话云机地址配对，再按会话玩家名配对。
     * <p>返回 null 表示与本插件无关的普通进服。</p>
     */
    private Session matchSession(String playerName, String ip) {
        for (Session s : sessions.values()) {
            if (Session.STATE_ENDED.equals(s.state)) {
                continue;
            }
            if (joinVerifier.verify(joinContextOf(s, playerName, ip))) {
                return s;
            }
        }
        for (Session s : sessions.values()) {
            if (Session.STATE_ENDED.equals(s.state)) {
                continue;
            }
            if (s.player != null && !s.player.isEmpty() && s.player.equalsIgnoreCase(playerName)) {
                return s;
            }
        }
        return null;
    }

    /** 这次进服的地址是否就是该会话那台云机的地址（回环一律否）。 */
    private boolean isCloudAddress(Session s, String ip) {
        return joinVerifier.verify(joinContextOf(s, s == null ? "" : s.player, ip));
    }

    private com.github.cocosoys.mc.webgame.cloud.JoinContext joinContextOf(Session s, String playerName, String ip) {
        return new com.github.cocosoys.mc.webgame.cloud.JoinContext(
                playerName, ip, clientIpOf(s), s == null ? "" : s.sessionId);
    }

    private String clientIpOf(Session s) {
        CloudClient c = s == null ? null : findClient(s.clientId);
        return c == null ? "" : com.github.cocosoys.mc.webgame.cloud.NetAddress.normalizeIp(c.getIp());
    }

    /**
     * 池选机：同池里挑一台"在线、健康、空闲、不在更新、密钥对得上"的机器。
     *
     * <p>策略来自 {@code cloud.pool.strategy}：{@code order}（默认，按 ERP 排序取第一台）、
     * {@code latency}（延迟最低）、{@code recent}（最久没被用过的先上，做轮转）。
     * 无论哪种策略，"在线/空闲"都是硬门槛——宁可拒绝，也不把玩家塞进一台正在被别人用的机器。</p>
     */
    private Pick pickPool(String pool, String key) {
        List<CloudClient> candidates = new ArrayList<>();
        int offline = 0;
        int degraded = 0;
        int busy = 0;
        int keyMismatch = 0;
        int noAddr = 0;
        int updating = 0;
        int unauthorized = 0;
        for (CloudClient c : directory.all()) {
            if (!c.isEnabled() || c.isMissing() || !CloudClient.isUrl(c.getPath())) {
                continue;
            }
            if (!pool.equals(c.getPool())) {
                continue;
            }
            if (!key.equals(c.getCloudKey())) {
                keyMismatch++;
                continue;
            }
            if (c.getIp().isEmpty() || c.getPort() <= 0) {
                noAddr++;
                continue;
            }
            String status = c.getStatus();
            if (CloudClient.STATUS_OFFLINE.equals(status)) {
                offline++;
                continue;
            }
            if (CloudClient.STATUS_DEGRADED.equals(status)) {
                degraded++;
                continue;
            }
            if (CloudClient.STATUS_UNAUTHORIZED.equals(status)) {
                unauthorized++;
                continue;
            }
            if (slots.containsKey(c.getId())) {
                busy++;
                continue;
            }
            if (updatingClients.containsKey(c.getId())) {
                updating++;
                continue;
            }
            candidates.add(c);
        }
        if (candidates.isEmpty()) {
            List<String> why = new ArrayList<>();
            if (busy > 0) {
                why.add(busy + " 台占用中");
            }
            if (offline > 0) {
                why.add(offline + " 台离线");
            }
            if (degraded > 0) {
                why.add(degraded + " 台健康检查不通过");
            }
            if (updating > 0) {
                why.add(updating + " 台正在更新客户端");
            }
            if (unauthorized > 0) {
                why.add(unauthorized + " 台密钥被拒");
            }
            if (keyMismatch > 0) {
                why.add(keyMismatch + " 台口令与当前入口不一致");
            }
            if (noAddr > 0) {
                why.add(noAddr + " 台未上报地址");
            }
            return new Pick(null, "池 " + pool + " 暂时没有可用机器"
                    + (why.isEmpty() ? "" : "（" + join(why) + "）"));
        }
        String strategy = poolStrategy();
        if ("latency".equals(strategy)) {
            candidates.sort((a, b) -> {
                int cmp = Long.compare(latencyOf(a), latencyOf(b));
                return cmp != 0 ? cmp : orderOf(a, b);
            });
        } else if ("recent".equals(strategy)) {
            candidates.sort((a, b) -> {
                int cmp = Long.compare(lastUsedOf(a.getId()), lastUsedOf(b.getId()));
                return cmp != 0 ? cmp : orderOf(a, b);
            });
        } else {
            candidates.sort(this::orderOf);
        }
        return new Pick(candidates.get(0), "");
    }

    private static String join(List<String> parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (sb.length() > 0) {
                sb.append("，");
            }
            sb.append(p);
        }
        return sb.toString();
    }

    /**
     * 唯一入口选机：不限池、不限口令，在"启用 + 有地址 + 没离线/降级/密钥被拒 + 空闲 + 不在更新"
     * 的机器里按 {@code cloud.pool.strategy} 挑一台。
     *
     * <p>与 {@link #pickPool} 的差别只有一条：池是"玩家已经声明了哪组机器"，唯一入口是
     * "整个集群里随便给一台"。因此这里不比较令牌——挑中之后用该机自己的 cloud-key 调代理，
     * 浏览器永远拿不到设备的密钥。</p>
     */
    private CloudClient pickAuto() {
        List<CloudClient> candidates = new ArrayList<>();
        for (CloudClient c : directory.all()) {
            if (!c.isEnabled() || c.isMissing() || !CloudClient.isUrl(c.getPath())) {
                continue;
            }
            if (c.getIp().isEmpty() || c.getPort() <= 0 || c.getCloudKey().isEmpty()) {
                continue;
            }
            String status = c.getStatus();
            if (CloudClient.STATUS_OFFLINE.equals(status)
                    || CloudClient.STATUS_DEGRADED.equals(status)
                    || CloudClient.STATUS_UNAUTHORIZED.equals(status)) {
                continue;
            }
            if (slots.containsKey(c.getId()) || updatingClients.containsKey(c.getId())) {
                continue;
            }
            candidates.add(c);
        }
        if (candidates.isEmpty()) {
            return null;
        }
        if ("recent".equals(poolStrategy())) {
            candidates.sort((a, b) -> {
                int cmp = Long.compare(lastUsedOf(a.getId()), lastUsedOf(b.getId()));
                return cmp != 0 ? cmp : orderOf(a, b);
            });
        } else if ("latency".equals(poolStrategy())) {
            candidates.sort((a, b) -> {
                int cmp = Long.compare(latencyOf(a), latencyOf(b));
                return cmp != 0 ? cmp : orderOf(a, b);
            });
        } else {
            candidates.sort(this::orderOf);
        }
        return candidates.get(0);
    }

    /** 签发一张唯一入口票据：180 秒有效、只可消费一次（重放无效）。 */
    public String mintEntryTicket() {
        pruneEntryTickets();
        String t = "t-" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        entryTickets.put(t, System.currentTimeMillis());
        return t;
    }

    /** 校验并<b>消费</b>一张唯一入口票据：票据只能用一次（用掉即作废，重放无效）。 */
    private boolean validEntryTicket(String ticket) {
        pruneEntryTickets();
        Long at = entryTickets.remove(ticket);
        return at != null && System.currentTimeMillis() - at <= ENTRY_TICKET_TTL_MS;
    }

    private void pruneEntryTickets() {
        long now = System.currentTimeMillis();
        entryTickets.entrySet().removeIf(e -> now - e.getValue() > ENTRY_TICKET_TTL_MS);
    }

    /** 未上报延迟的机器排最后（0 不是"最快"，是"不知道"）。 */
    private static long latencyOf(CloudClient c) {
        long v = c.getLatencyMs();
        return v <= 0 ? Long.MAX_VALUE : v;
    }

    private long lastUsedOf(String clientId) {
        Long v = lastUsed.get(clientId);
        return v == null ? 0L : v;
    }

    private int orderOf(CloudClient a, CloudClient b) {
        int cmp = Integer.compare(a.getOrder(), b.getOrder());
        if (cmp != 0) {
            return cmp;
        }
        try {
            return Integer.compare(Integer.parseInt(a.getId()), Integer.parseInt(b.getId()));
        } catch (Throwable ignored) {
            return a.getId().compareTo(b.getId());
        }
    }

    /** 池策略：order（默认）/ latency / recent。 */
    private String poolStrategy() {
        String v = "order";
        try {
            v = plugin.getConfig().getString("cloud.pool.strategy", "order");
        } catch (Throwable ignored) {
        }
        v = v == null ? "" : v.trim().toLowerCase(java.util.Locale.ROOT);
        if (!"latency".equals(v) && !"recent".equals(v)) {
            v = "order";
        }
        return v;
    }

    /** 池包装页地址：地址栏停在池名上，具体机器只在 iframe 里出现。 */
    private String poolPlayUrl(String pool, String sessionId) {
        return "/cloud/pool/" + pool + "/play/?s=" + sessionId;
    }

    /** 进程是否真的起来了（cloud-stream 的 game.state）。 */
    private static boolean gameUp(String state) {
        if (state == null) {
            return false;
        }
        String s = state.toLowerCase(java.util.Locale.ROOT);
        return s.contains("running") || s.contains("starting");
    }

    private void refresh(Session s, boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - s.lastPollAt < STATUS_MIN_INTERVAL_MS) {
            return;
        }
        s.lastPollAt = now;
        try {
            String resp = transport.status(s.control, s.token, AGENT_TIMEOUT_MS);
            String st = stateOf(resp);
            if (st != null && !st.isEmpty()) {
                s.gameState = st;
            }
            // 云机自述「正在重启」：agent 从 cloud-stream 的 game.restarting 透传过来。
            // 这一位只影响「怎么解读 stopped」，不放宽心跳 —— 浏览器真关了还是要收尾。
            s.restarting = "true".equals(firstGroup(RESTARTING_RE, resp));
            if (s.restarting) {
                String since = firstGroup(RESTARTING_SINCE_RE, resp);
                if (since != null && !since.isEmpty()) {
                    try {
                        s.restartingSince = Long.parseLong(since);
                    } catch (Throwable ignored) {
                    }
                }
                // 标记落下但没有时刻（旧 agent）：从"第一次看到"起算，仍然有上限。
                if (s.restartingSince <= 0) {
                    s.restartingSince = now / 1000;
                }
            }
            if (gameUp(s.gameState)) {
                s.lastGameUpAt = now;
            }
            // 进程起来（starting/running）只说明「JVM 起来了」，不代表玩家进了服务器。
            // 阶段 3（join）必须由 PlayerJoinEvent 的 IP 判定推进，这里最多推进到 jvm。
            if (gameUp(s.gameState) && Session.STAGE_WORKSPACE.equals(s.stage)) {
                s.stage = Session.STAGE_JVM;
            }
            if (gameUp(s.gameState) && s.armAt == 0) {
                s.armAt = now; // 启动兜底从「进程真的起来」开始计时，而不是从点进页面开始
            }
        } catch (Throwable t) {
            LOG.log(Level.FINE, "会话状态查询失败 " + s.sessionId + ": " + t.getMessage());
        }
    }

    private void finish(Session s, String reason) {
        finishWithResult(s, reason);
    }

    /**
     * 结束会话并返回远端是否确认。
     *
     * <p>本地状态先释放（页面/槽位不能等远端），然后同步调代理 /session/end。
     * 代理返回 ok=true 且 ended!=false 才算确认；失败记入 unconfirmedEnds，
     * 后续删除/重启会被拒绝。</p>
     */
    private boolean finishWithResult(Session s, String reason) {
        if (s == null) {
            return true;
        }
        if (Session.STATE_ENDED.equals(s.state)) {
            if (unconfirmedEnds.containsKey(s.clientId)) {
                boolean ok = tryRemoteEnd(s);
                if (ok) {
                    unconfirmedEnds.remove(s.clientId);
                }
                return ok;
            }
            return true;
        }
        s.state = Session.STATE_ENDED;
        s.endReason = reason;
        slots.remove(s.clientId, s.sessionId);
        // 关闸先于收尾：即使代理清理慢，桌面通道也已经对所有人 404 了
        try {
            if (plugin.getCloudClientPages() != null) {
                plugin.getCloudClientPages().closeLive(s.clientId);
            }
        } catch (Throwable t) {
            LOG.log(Level.FINE, "关闸失败 " + s.sessionId + ": " + t.getMessage());
        }
        boolean ok = tryRemoteEnd(s);
        if (!ok) {
            unconfirmedEnds.put(s.clientId, "session/end 未确认");
        } else {
            unconfirmedEnds.remove(s.clientId);
        }
        return ok;
    }

    /** 调一次代理 /session/end，并把响应里的 ok/ended 当作确认依据。 */
    private boolean tryRemoteEnd(Session s) {
        try {
            String resp = transport.end(s.control, s.token, 60_000);
            String ok = firstGroup(OK_RE, resp);
            String ended = firstGroup(ENDED_RE, resp);
            if ("false".equals(ended)) {
                return false;
            }
            return "true".equals(ok);
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "会话收尾失败 " + s.sessionId + ": " + t.getMessage());
            return false;
        }
    }

    /** 会话代理端点：协议/端口按 cloud.session-agent-* 配置解析，默认 http + 8090（兼容旧设备）。 */
    private com.github.cocosoys.mc.webgame.cloud.DeviceEndpoint controlEndpoint(CloudClient c) {
        return com.github.cocosoys.mc.webgame.cloud.AgentEndpoints.control(plugin, c);
    }

    /**
     * 首连重试：直接让 cloud-stream 重启这台云机上的游戏进程（不复用
     * {@link #restartGame(String)}，那条是<b>管理员动作</b>，会被"云机占用中/仍有未结束会话"
     * 拦下来——而这里正在会话里，注定通不过）。
     */
    private boolean restartForJoinRetry(Session s) {
        CloudClient c = findClient(s.clientId);
        if (c == null) {
            return false;
        }
        try {
            CloudControlClient.Result r = CloudControlClient.restart(c, tlsConfig());
            if (!r.ok) {
                LOG.warning("会话 " + s.sessionId + " 首连重试重启失败：" + r.error);
            }
            return r.ok;
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "会话 " + s.sessionId + " 首连重试重启异常：" + t.getMessage());
            return false;
        }
    }

    /** 首连失败自动重试开关：{@code cloud.reveal.join-retry-enabled}，默认开。 */
    public boolean joinRetryEnabled() {
        try {
            return plugin.getConfig().getBoolean("cloud.reveal.join-retry-enabled", true);
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * 「进服后多久内掉线算首连失败」（秒）：{@code cloud.reveal.join-retry-short-seconds}，默认 60。
     *
     * <p>取值依据：真机观测到的失败形态是进服 29 秒后被服务端记 {@code Disconnected}
     * （客户端 30 秒硬超时）。正常游玩显然远长于 60 秒；阈值给到 60 秒既覆盖
     * 慢加载机器，又不会把"进去转一圈就退"的玩家误判成连接失败。</p>
     */
    public int joinRetryShortSeconds() {
        int v = 60;
        try {
            v = plugin.getConfig().getInt("cloud.reveal.join-retry-short-seconds", 60);
        } catch (Throwable ignored) {
        }
        return v < 15 ? 15 : (v > 300 ? 300 : v);
    }

    // ===== 配置（改 config.yml 即生效，不需要重启） =====

    public boolean heartbeatEnabled() {
        try {
            return plugin.getConfig().getBoolean("cloud.heartbeat.enabled", true);
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * 「客户端主动重启」宽限（秒）：{@code cloud.restart-grace-seconds}，默认 120。
     *
     * <p>画质切档、下发更新后的重启，都会让云机上的客户端"先停再起"，中间几十秒
     * {@code gameState} 是 {@code stopped}。监控循环原来见到 stopped 就
     * {@code finish("game-stopped")}，会话和记录一起收掉，玩家页面直接掉回登录——
     * 表现成"点一下画质就掉线"。这里给的宽限期只管"怎么解读 stopped"，不放宽心跳。</p>
     */
    public int restartGraceSeconds() {
        int v = 120;
        try {
            v = plugin.getConfig().getInt("cloud.restart-grace-seconds", 120);
        } catch (Throwable ignored) {
        }
        return v < 20 ? 20 : (v > 600 ? 600 : v);
    }

    /** 页面心跳间隔（秒）：下发给包装页 JS。 */
    public int heartbeatIntervalSeconds() {
        int v = 10;
        try {
            v = plugin.getConfig().getInt("cloud.heartbeat.interval-seconds", 10);
        } catch (Throwable ignored) {
        }
        return v < 3 ? 3 : (v > 120 ? 120 : v);
    }

    /** 判离阈值（秒）：超过这么久没心跳就当玩家关了浏览器。 */
    public int heartbeatTimeoutSeconds() {
        int v = 30;
        try {
            v = plugin.getConfig().getInt("cloud.heartbeat.timeout-seconds", 30);
        } catch (Throwable ignored) {
        }
        // 必须大于心跳间隔，否则一次抖动就误杀
        int min = heartbeatIntervalSeconds() * 2;
        return v < min ? min : v;
    }

    /**
     * 启动兜底（秒）：游戏进程起来之后，最多等这么久还没看到「云机进服」。
     * <p>实测进服 15–120 秒，180 秒是留足余量的兜底；超时就结束会话释放机器，
     * 避免一台跑着没人玩的 Windows 桌面把槽位占死。</p>
     */
    public int startupTimeoutSeconds() {
        int v = 180;
        try {
            v = plugin.getConfig().getInt("cloud.reveal.startup-timeout-seconds", 180);
        } catch (Throwable ignored) {
        }
        return v < 30 ? 30 : (v > 900 ? 900 : v);
    }

    /**
     * 进服窗口（秒）：玩家已进服后，再给页面这么久来上报「画面已载入」。
     * <p>超时就按进服判定把阶段推进到 screen——玩家已经在游戏里了，没理由让他继续盯遮罩。</p>
     */
    public int joinWindowSeconds() {
        int v = 30;
        try {
            v = plugin.getConfig().getInt("cloud.reveal.join-window-seconds", 30);
        } catch (Throwable ignored) {
        }
        return v < 5 ? 5 : (v > 300 ? 300 : v);
    }

    /** 揭幕下限（秒）：进服后页面至少再压这么久才揭开遮罩，避免画面闪一下又黑屏。 */
    public int minHoldSeconds() {
        int v = 15;
        try {
            v = plugin.getConfig().getInt("cloud.reveal.min-hold-seconds", 15);
        } catch (Throwable ignored) {
        }
        return v < 0 ? 0 : (v > 120 ? 120 : v);
    }

    /** 设备自己的期望包；没有或已停用/删除就返回 null（不做自动更新）。 */
    private ClientPackage desiredPackage(CloudClient c) {
        if (c == null || packages == null || c.getPackageId().isEmpty()) {
            return null;
        }
        ClientPackage p = packages.find(c.getPackageId());
        return p != null && p.isCloud() && p.isEnabled() ? p : null;
    }

    /** 期望的云游戏客户端版本（设备维度；空 = 不比对）。 */
    public String clientVersion() {
        return "";
    }

    private static String fieldOf(String resp, Pattern p) {
        Matcher m = p.matcher(resp == null ? "" : resp);
        return m.find() ? m.group(1) : "";
    }

    /** 包装页地址：走门牌时是 {@code /cloud/<别名>/play}，否则是内部命名空间路径。 */
    private String playUrl(String clientId, String sessionId, String alias) {
        String base = alias == null || alias.isEmpty()
                ? WebGameConfig.WEB_PLUGIN_PREFIX + "/cloud/" + clientId
                : "/cloud/" + alias;
        return base + "/play/?s=" + sessionId;
    }

    /** 唯一入口包装页地址：{@code /cloud/auto/play/?s=<会话>}（地址栏停在"自动匹配"上）。 */
    private static String autoPlayUrl(String sessionId) {
        return "/cloud/auto/play/?s=" + sessionId;
    }

    /** 会话专属随机段（直播前缀里的一段，猜测成本从"知道有会话"变成"知道这一次的 20 位随机值"）。 */
    private static String randomSeg() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 20);
    }

    /**
     * 下发给云机的进服目标 {@code host:port}（玩家该连哪台游戏服）。
     *
     * <p>不取云机本机配置里的上报地址：云机可能被多台游戏服共用、也可能绑定在 A 服却由
     * B 服发起会话 —— 曾因此在 1.20.1 的会话里把客户端指去连 1.12.2 的 25574，客户端
     * 直接 Disconnected。真正权威的值是"发起这次会话的游戏服自己的对外地址"。</p>
     *
     * <p>scheme 与 MC 协议无关（MC 走明文 TCP），这里只取 host:port；读不到就返回空串，
     * 云机侧会退回 {@code mc_report_url} 的老行为。</p>
     */
    public String joinTarget() {
        try {
            WebGameConfig cfg = plugin.getWebGameConfig();
            if (cfg == null) {
                return "";
            }
            java.net.URI uri = java.net.URI.create(cfg.getPublicOrigin(plugin.getServer().getPort()));
            String host = uri.getHost();
            if (host == null || host.isEmpty()) {
                return "";
            }
            int port = plugin.getServer().getPort();
            if (port <= 0) {
                port = uri.getPort() > 0 ? uri.getPort() : (uri.getScheme().startsWith("https") ? 443 : 80);
            }
            // 进服目标必须是 **MC 端口**，不是网页端口。publicOrigin 是给浏览器看的
            // 外网基址（隧道/同端口转播部署里它带的是 web 端口，如 1.7.10 沙箱的 25585，
            // 而 MC 在 25574），早先直接取 uri 端口会让云机客户端
            // "Connecting to 192.168.59.129, 25585" 然后永远连不上。
            // 主机名沿用 publicOrigin 的（外网域名/内网 IP 都对），端口用 Bukkit 的真实端口。
            return host + ":" + port;
        } catch (Throwable t) {
            plugin.getLogger().warning("计算进服目标失败（云机将退回配置里的上报地址）：" + t);
            return "";
        }
    }

    /**
     * 显示参数片段：全局默认 + 这台云机的单独覆盖，读出来拼成扁平 JSON 键。
     *
     * <p>之所以由平台下发而不是让云机自己读 stream-config.toml：显示形态是业务决定
     * （这一组玩家要不要真全屏、任务栏藏不藏），换机换服都不该去那台机器上改配置。
     * 每次 prepare 都下发一遍，因此 ERP 改完在“下一次会话”就生效，且一定在游戏启动
     * 前落地 —— MC 只在启动时读 options.txt，跑到一半改会被退出时的内存状态盖回去。</p>
     */
    private String displayJson(String clientId) {
        try {
            com.github.cocosoys.mc.webgame.spring.service.CloudDisplayService svc =
                    plugin.getCloudDisplayService();
            return svc == null ? "" : svc.prepareJson(clientId);
        } catch (Throwable t) {
            plugin.getLogger().warning("读取云游戏显示参数失败（云机将沿用配置）：" + t);
            return "";
        }
    }

    /** 运行参数 JSON 片段（javaMajor/heapMb/jvmArgs/gameArgs/options/lifecycle），不带前导逗号。 */
    private String runtimeJson(String clientId, String mcVersion, String gameTarget) {
        try {
            com.github.cocosoys.mc.webgame.spring.service.CloudRuntimeService svc =
                    plugin.getCloudRuntimeService();
            return svc == null ? "" : svc.prepareJson(clientId, mcVersion, gameTarget);
        } catch (Throwable t) {
            plugin.getLogger().warning("读取云游戏运行参数失败（云机将沿用配置）：" + t);
            return "";
        }
    }

    private static int majorFromRuntimeFragment(String rtJson) {
        if (rtJson == null || rtJson.trim().isEmpty()) {
            return 0;
        }
        java.util.Map<String, Object> m = com.github.cocosoys.mc.webgame.cloud.Json
                .parseObject("{" + rtJson + "}");
        Object v = m == null ? null : m.get("javaMajor");
        return v instanceof Number ? ((Number) v).intValue() : 0;
    }

    /** 代理错误响应人话提取（优先按 JSON 解析避免反斜杠二次转义，退回旧正则）。 */
    private static String prepareErrorOf(String resp) {
        java.util.Map<String, Object> m = com.github.cocosoys.mc.webgame.cloud.Json.parseObject(resp);
        if (m != null && m.get("error") != null && !String.valueOf(m.get("error")).isEmpty()) {
            return String.valueOf(m.get("error"));
        }
        return errorOf(resp);
    }

    /**
     * 云机自检返回 java_missing 时，转换成用户侧可展示的阻断结果。
     * 不透出云机本地目录等技术细节，只保留所需主版本和已安装主版本，便于联系管理员处理。
     */
    private static AjaxResult javaMissingResult(String resp) {
        java.util.Map<String, Object> m =
                com.github.cocosoys.mc.webgame.cloud.Json.parseObject(resp);
        if (m == null || !"java_missing".equals(String.valueOf(m.get("code")))) {
            return null;
        }
        int required = m.get("requiredMajor") instanceof Number
                ? ((Number) m.get("requiredMajor")).intValue() : 0;
        java.util.List<Integer> available = new java.util.ArrayList<>();
        Object raw = m.get("availableMajors");
        if (raw instanceof Iterable) {
            for (Object item : (Iterable<?>) raw) {
                if (item instanceof Number) {
                    available.add(((Number) item).intValue());
                }
            }
        }
        String msg = required > 0
                ? "云主机缺少 Java " + required + " 运行时，无法启动云游戏，请联系管理员安装后再试"
                : "云主机缺少运行游戏所需的 Java，无法启动云游戏，请联系管理员安装后再试";
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("reason", "java_missing");
        data.put("requiredMajor", required);
        data.put("availableMajors", available);
        return new AjaxResult(409, msg, data);
    }

    /**
     * 保存并重启当前运行中的会话：保持 sessionId/player/saves_dir 不变，
     * 把当前显示参数 + 最新运行参数发给 agent 的 /session/reconfigure，
     * 由 agent 重写实例 JSON 与 options.txt 后调用 stream-server game/restart。
     *
     * <p>成功后递增 {@code restartSeq} 并设置 {@code restartNotice}，玩家包装页轮询到序号变化
     * 立即盖回「客户端发生改动，正在重启…」遮罩，直到玩家重新进服（markJoined）后自动揭开。</p>
     */
    public AjaxResult reconfigureActiveSession(String clientId) {
        String cid = clientId == null ? "" : clientId.trim();
        if (cid.isEmpty()) {
            return AjaxResult.error("缺少 clientId，无法定位要重启的运行中会话");
        }
        Session s = null;
        for (Session it : sessions.values()) {
            if (cid.equals(it.clientId) && !Session.STATE_ENDED.equals(it.state)) {
                s = it;
                break;
            }
        }
        if (s == null) {
            return AjaxResult.error("当前云机没有运行中的会话");
        }
        if (Session.STATE_PREPARING.equals(s.state)) {
            return AjaxResult.error("该云机会话仍在准备客户端中，请等玩家进服后再保存并重启");
        }
        CloudClient c = findClient(s.clientId);
        if (c == null) {
            return AjaxResult.error("云机台账中找不到该设备：" + s.clientId);
        }
        long now = System.currentTimeMillis();
        synchronized (s) {
            if (s.restartSeqAt > 0 && now - s.restartSeqAt < 30_000L) {
                return AjaxResult.error("上一次重配重启刚发出不到 30 秒，客户端还在重启中，请稍候再试");
            }
            s.restartSeqAt = now;
        }

        String target = joinTarget();
        String mcVer = s.mcVersion == null ? "" : s.mcVersion;
        if (mcVer.isEmpty()) {
            ClientPackage pkg = desiredPackage(c);
            String td = pkg != null ? pkg.getTargetDir() : "";
            mcVer = !td.isEmpty() ? td : (c.getMcVersion() != null && !c.getMcVersion().isEmpty()
                    ? c.getMcVersion() : c.getVersion());
        }
        String display = displayJson(s.clientId);
        String rt = runtimeJson(s.clientId, mcVer, target);
        StringBuilder jb = new StringBuilder("{\"sessionId\":\"")
                .append(com.github.cocosoys.mc.webgame.cloud.Json.escapeFull(s.sessionId))
                .append("\",\"player\":\"")
                .append(com.github.cocosoys.mc.webgame.cloud.Json.escapeFull(s.player))
                .append("\",\"gameServer\":\"")
                .append(com.github.cocosoys.mc.webgame.cloud.Json.escapeFull(target))
                .append("\"");
        if (display != null && !display.isEmpty()) {
            jb.append(',').append(display);
        }
        if (rt != null && !rt.isEmpty()) {
            jb.append(',').append(rt);
        }
        jb.append('}');

        String key = c.getCloudKey() == null || c.getCloudKey().isEmpty() ? s.token : c.getCloudKey();
        String resp;
        try {
            resp = transport.request(s.control, "/session/reconfigure", "POST", jb.toString(), key, 60_000L);
        } catch (Throwable t) {
            synchronized (s) {
                s.restartSeqAt = 0;
            }
            return AjaxResult.error("调用云机重配接口失败（请确认云机已升级新版 agent）：" + t.getMessage());
        }
        java.util.Map<String, Object> m = com.github.cocosoys.mc.webgame.cloud.Json.parseObject(resp);
        if (m == null || !Boolean.TRUE.equals(m.get("ok"))) {
            synchronized (s) {
                s.restartSeqAt = 0;
            }
            return AjaxResult.error("重配当前会话失败：" + prepareErrorOf(resp));
        }

        synchronized (s) {
            s.state = Session.STATE_RUNNING;
            s.joined = false;
            s.joinedAt = 0;
            s.leftAt = 0;
            s.screenAt = 0;
            s.stage = Session.STAGE_JVM;
            s.armAt = now;
            s.lastGameUpAt = now;
            s.restarting = true;
            s.restartingSince = now / 1000;
            s.restartGraceLogged = false;
            s.restartMarkerLogged = false;
            s.restartSeq++;
            s.restartNotice = "客户端发生改动，正在重启…";
            s.restartNoticeUntil = now + 600_000L;
            s.restartSeqAt = now;
        }
        LOG.info("会话 " + s.sessionId + " 已按 ERP 新运行参数重配并重启客户端（云机 " + s.clientId
                + "，restartSeq=" + s.restartSeq + "）");
        return AjaxResult.success("已向云机下发重配并重启客户端", m);
    }

    /**
     * 会话的直播地址：{@code /web/plugins/WebGame/cloud/<id>/live/<seg>/#token=<t>}。
     *
     * <p>令牌放在 URL 片段里：片段不会被浏览器发到服务端，不进 SOYS 转播日志/访问日志，
     * 也不随 Referer 外泄；selkies 前端本身就从 {@code location.hash} 读它。</p>
     * <p>只在同端口转播可用、且会话带有随机段时返回；关掉转播则退回设备直连地址
     * （直接连设备时片段同样有效）。</p>
     */
    private String liveUrlOf(Session s) {
        CloudClient c = findClient(s.clientId);
        if (c == null) {
            return "";
        }
        String key = c.getCloudKey() == null ? "" : c.getCloudKey();
        boolean relay = true;
        try {
            relay = plugin.getConfig().getBoolean("cloud.same-port-relay", true);
        } catch (Throwable ignored) {
        }
        if (relay && !s.liveSeg.isEmpty() && plugin.getCloudClientPages() != null) {
            return appendToken(plugin.getCloudClientPages().livePathOf(s.clientId, s.liveSeg), key);
        }
        String base = c.getPath() == null ? "" : c.getPath().trim();
        if (base.isEmpty() || !CloudClient.isUrl(base)) {
            return "";
        }
        return appendToken(base, key);
    }

    /**
     * 补片段：{@code #token=<key>}（只有令牌，没有别的关键字）。
     *
     * <p><b>为什么<b>不能</b>顺手加 {@code #shared}</b>：这个前端把片段关键字当成"角色"
     * （{@code selkies-core}：{@code if(hash==='#shared'){role=viewer; shared=true}}），
     * 而且<b>带 token 也一样生效</b>。shared 一旦命中，客户端就按"观众"跑：
     * 输入按共享模式接、{@code matchHostDisplay}/{@code dr,} 被直接跳过、连分辨率都不上报。
     * 也就是说 {@code #shared} 会顺手把"能用键盘鼠标 + 能让云机跟随分辨率"这两件事一起废掉。</p>
     *
     * <p>所以玩家侧脚本固定是 controller：画面铺满靠包装页自己的全屏按钮 + {@code dr,}，
     * 不靠片段关键字。</p>
     */
    private static String appendToken(String url, String token) {
        if (url == null || url.isEmpty() || token == null || token.isEmpty() || url.contains("token=")) {
            return url;
        }
        try {
            return url + "#token=" + URLEncoder.encode(token, "UTF-8");
        } catch (Throwable t) {
            return url;
        }
    }

    private CloudClient findClient(String clientId) {
        return directory.find(clientId);
    }

    private static boolean ok(String resp) {
        Matcher m = OK_RE.matcher(resp == null ? "" : resp);
        return m.find() && "true".equals(m.group(1));
    }

    private static String errorOf(String resp) {
        if (resp == null || resp.isEmpty()) {
            return "代理无响应";
        }
        Matcher m = ERROR_RE.matcher(resp);
        return m.find() ? m.group(1) : resp;
    }

    private static String stateOf(String resp) {
        if (resp == null) {
            return null;
        }
        Matcher m = STATE_RE.matcher(resp);
        return m.find() ? m.group(1) : null;
    }

    /** 池选机结果：{@code client == null} 时 {@code reason} 一定非空。 */
    private static final class Pick {
        final CloudClient client;
        final String reason;

        Pick(CloudClient client, String reason) {
            this.client = client;
            this.reason = reason == null ? "" : reason;
        }
    }

    /** 一条会话。 */
    public static final class Session {
        public static final String STATE_PREPARING = "preparing";
        public static final String STATE_RUNNING = "running";
        public static final String STATE_ENDED = "ended";

        /** 阶段：分配工作区（prepare 进行中）。 */
        public static final String STAGE_WORKSPACE = "workspace";
        /** 阶段：工作区就绪，等游戏进程起来。 */
        public static final String STAGE_JVM = "jvm";
        /** 阶段：进程已起，等玩家登录本服。 */
        public static final String STAGE_JOIN = "join";
        /** 阶段：玩家已进服（画面由包装页自己确认）。 */
        public static final String STAGE_SCREEN = "screen";
        private String sessionId;
        private String clientId;
        private String player;
        private String token;
        /** 会话开始时捕获的代理端点（与改造前捕获 agentBase 字符串的时机一致）。 */
        private com.github.cocosoys.mc.webgame.cloud.DeviceEndpoint control;
        private String state = STATE_PREPARING;
        /** 阶段（见 STAGE_*）；只前进不后退。 */
        private String stage = STAGE_WORKSPACE;
        /** 该会话是从哪个池挑出来的（空 = 直接指定机器）。 */
        private String pool = "";
        /** 本会话专属的直播前缀随机段（{@code /cloud/<id>/live/<seg>/}）；空 = 未经同端口转播。 */
        private String liveSeg = "";
        private String gameState = "";
        private String endReason = "";
        private long createdAt;
        private long lastPollAt;
        /** 最近一次浏览器心跳；0 = 还没收到过。 */
        private long lastHeartbeatAt;
        /** 浏览器是否已经发过心跳：没发过就不按心跳超时判离（页面还没加载完）。 */
        private boolean heartbeatSeen;
        /** 该会话是插件重启后从代理 /health 恢复出来的。 */
        private boolean restored;
        /** 是否已确认「玩家真的进了本服」（只由来源 IP 判定，名字不算数）。 */
        private boolean joined;
        /** 确认进服的时刻；0 = 还没进服。 */
        private long joinedAt;
        /** 进服时用的名字 / 来源地址 / 客户端品牌（审计用）。 */
        private String joinName = "";
        private String joinIp = "";
        private String joinBrand = "";
        /**
         * 点开这台云机的<b>用户</b>的 IP（浏览器请求的源地址，由 SOYS 请求上下文给出）。
         *
         * <p>与 {@link #joinIp} 是两件事：{@code joinIp} 是"谁连进了 MC"，云游戏必然是
         * 云机自己的地址（进服判定只认它）；{@code ownerIp} 是"谁在浏览器这边占用这台机器"，
         * 会话监控展示的是后者。为空表示请求没带上下文（旧会话 / 内部调用）。</p>
         */
        private String ownerIp = "";
        /** 第一次观察到游戏进程起来的时刻：启动兜底从这里开始计时。 */
        private long armAt;
        /**
         * 最近一次看到游戏进程在跑的时刻。
         *
         * <p>给"主动重启"用：画质切档会把客户端 stop 再 start，中间的 stopped
         * 不该被当成"玩家退出了"。宽限期从这里起算（见 {@code restartGraceSeconds()}）。
         */
        private long lastGameUpAt;
        /** 本轮重启宽限只打过一行日志：监控循环每秒一轮，否则日志会刷屏。 */
        private boolean restartGraceLogged;
        /**
         * 云机自述「正在重启」（cloud-stream 的 {@code game.restarting}）。
         *
         * <p>与 {@link #lastGameUpAt} 的关系：后者是"猜"（多久没看到在跑），
         * 前者是"知道"（云机 restart 前落标记、start 成功后撤）。两者并存是为了
         * 兼容旧 agent（不报这个字段时退回按时间宽限）。</p>
         */
        private boolean restarting;
        /** 重启标记落盘时刻（unix 秒）；0 = 未知，按"第一次看到"起算。 */
        private long restartingSince;
        /** 本轮「明确重启」只打过一行日志。 */
        private boolean restartMarkerLogged;
        /** 页面回执「画面已载入」的时刻。 */
        private long screenAt;
        /** 玩家离开服务器的时刻（只做审计，会话收尾仍看进程状态）。 */
        private long leftAt;
        /**
         * 「首连失败自动重试」已用次数（0 = 没重试过，上限 1）。
         *
         * <p>为什么需要它：1.20.1 客户端第一次进服时，冷世界加载可能超过客户端自己的
         * 30 秒硬超时（客户端日志停在 {@code Connecting to ...}，服务端 29 秒后看到
         * {@code Disconnected}），而此时<b>进程还活着</b>（{@code gameState=running}），
         * 页面遮罩也已经按进服揭开了 —— 玩家看到的是一个 "Failed to connect / Timed out"。
         * 让客户端重连一次几乎必然成功，所以服务端在这里自动重启一次进程，
         * 而不是把"刷新页面"交给玩家。</p>
         */
        private int joinRetry;
        /** 重试发起时刻；0 = 没重试过。页面据此显示"正在重试"。 */
        private long joinRetryAt;
        /** 本次会话用于解析运行参数的客户端版本（优先取 clientTargetDir）。 */
        private String mcVersion = "";
        /** 「保存并重启当前会话」递增序号；玩家页发现变大即重新盖遮罩。 */
        private int restartSeq;
        /** 非空时表示正在因配置改动重启，直到玩家重新进服后由 markJoined 清空。 */
        private String restartNotice = "";
        /** restartNotice 兜底过期时间（毫秒），防异常情况下提示永久挂着。 */
        private long restartNoticeUntil;
        /** 上一次发起重配的时刻（防 30 秒内重复点击）。 */
        private long restartSeqAt;

        public boolean isJoined() {
            return joined;
        }

        public long getJoinedAt() {
            return joinedAt;
        }

        public String getJoinIp() {
            return joinIp;
        }

        /** 占用这台云机的用户 IP（浏览器源地址）；未知为空串。 */
        public String getOwnerIp() {
            return ownerIp == null ? "" : ownerIp;
        }

        public String getJoinBrand() {
            return joinBrand;
        }

        public String getSessionId() {
            return sessionId;
        }

        public String getClientId() {
            return clientId;
        }

        /** 阶段（workspace/jvm/join/screen）；ERP 会话列表按它显示进度。 */
        public String getStage() {
            return stage;
        }

        /** 会话从哪个池挑出来的（空 = 直接指定机器）。 */
        public String getPool() {
            return pool == null ? "" : pool;
        }

        /** 是否已确认玩家真的进服（来源 IP 判定）。 */
        public boolean isJoinedConfirmed() {
            return joined;
        }

        public String getPlayer() {
            return player;
        }

        public String getState() {
            return state;
        }

        public boolean isRestored() {
            return restored;
        }

        public long getLastHeartbeatAt() {
            return lastHeartbeatAt;
        }

        public String getEndReason() {
            return endReason;
        }

        public String getGameState() {
            return gameState;
        }

        public long getCreatedAt() {
            return createdAt;
        }
    }
}
