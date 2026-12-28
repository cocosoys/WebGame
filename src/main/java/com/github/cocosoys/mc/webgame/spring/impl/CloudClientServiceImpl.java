package com.github.cocosoys.mc.webgame.spring.impl;

import com.github.cocosoys.mc.soyshttpovermc.util.AjaxResult;
import com.github.cocosoys.mc.webgame.WebGame;
import com.github.cocosoys.mc.webgame.config.WebGameConfig;
import com.github.cocosoys.mc.webgame.data.WebGameDataStore;
import com.github.cocosoys.mc.webgame.shttp.CloudClientPages;
import com.github.cocosoys.mc.webgame.spring.entity.CloudClient;
import com.github.cocosoys.mc.webgame.spring.entity.vo.CloudClientVo;
import com.github.cocosoys.mc.webgame.spring.service.CloudClientService;
import com.github.cocosoys.mc.webgame.spring.support.CloudClientProbe;
import com.github.cocosoys.mc.webgame.spring.support.CloudPinnedCert;
import org.bukkit.Bukkit;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 云游戏客户端管理实现。
 *
 * <p>元数据：{@code cloud-clients.yml}（与 config.yml 同目录）；条目可直接指向
 * 外部 URL 或任意本地文件，不提供上传。id 由 SOYS @TableId(AUTO) 生成，
 * 仅作为库内编号与页面路径，不承担外部永久引用。</p>
 */
public class CloudClientServiceImpl implements CloudClientService {

    private static final Logger LOG = Logger.getLogger(CloudClientServiceImpl.class.getName());

    private static final String PAGE_PATH = "/cloud/";

    private final WebGame plugin;
    private final WebGameDataStore store;
    private final com.github.cocosoys.mc.webgame.spring.service.ClientPackageService packageService;

    /** 按数字 id 排序、并发安全。 */
    private volatile Map<String, CloudClient> clients = new ConcurrentSkipListMap<>();
    private volatile String defaultId = "";
    /**
     * 客户端包下载的“外部基址”，由 cloud-stream 上报的 {@code report_base} 学习而来。
     * 例：{@code http://192.168.59.129:25574}。空 = 还没收到过新上报，包地址不可用。
     */
    private volatile String packageBase = "";

    // ===== 运行态调度（90s 心跳 / TTL 判离线 / 写盘节流） =====

    /** 时间戳格式：与既有 YAML 里的时间列保持一致（便于人工比对）。 */
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 默认心跳周期（秒）；可由 config.yml 的 cloud.heartbeat-seconds 覆盖。 */
    private static final int DEFAULT_HEARTBEAT_SECONDS = 90;
    /** 默认离线阈值（秒）：3 个心跳周期内没有任何成功探测才判 offline。 */
    private static final int DEFAULT_TTL_SECONDS = 270;
    /** 默认单次探测超时（毫秒）。 */
    private static final int DEFAULT_PROBE_TIMEOUT_MS = 3000;
    /** 探测并发上限：避免 20 台设备同时探测把 Bukkit 的异步池占满。 */
    private static final int PROBE_CONCURRENCY = 2;
    /**
     * 云机 {@code games\clients} 绝对路径的运行态缓存（#126）。
     *
     * <p>值来自 health 的 {@code paths.clients}，只活在内存里：它是"这台机器现在的
     * 目录布局"，装到别的盘、换 game_root 都会变，落盘反而会让管理员照着一个过期的
     * 路径去拷文件。服务重启后由第一轮心跳重新填上。</p>
     */
    private final Map<String, String> clientRootCache = new java.util.concurrent.ConcurrentHashMap<>();
    /** 写盘最小间隔（秒）：状态没变化时不重复落盘。 */
    private static final int PERSIST_MIN_INTERVAL_SECONDS = 60;

    private volatile BukkitTask heartbeatTask;
    private volatile ExecutorService probePool;
    /** 一轮全量探测未结束时不再叠加新的一轮。 */
    private final AtomicBoolean probing = new AtomicBoolean(false);
    /** 当前轮次开始时刻（毫秒）；0 = 没有在跑的轮次。 */
    private volatile long roundStartedAt;
    /** 有运行态变化待落盘。 */
    private volatile boolean dirty;
    /** 上一次落盘时刻（毫秒）。 */
    private volatile long lastPersistAt;

    private static final Comparator<String> ID_COMPARATOR = (a, b) -> {
        int cmp = Integer.compare(toInt(a, 0), toInt(b, 0));
        return cmp != 0 ? cmp : String.valueOf(a).compareTo(String.valueOf(b));
    };

    public CloudClientServiceImpl(WebGame plugin,
                                  com.github.cocosoys.mc.webgame.spring.service.ClientPackageService packageService) {
        this.plugin = plugin;
        this.packageService = packageService;
        this.store = plugin.getDataStore();
        if (this.store == null) {
            throw new IllegalStateException("WebGameDataStore 未初始化，无法加载云客户端数据");
        }
        load();
    }

    // ===== 查询 =====

    @Override
    public AjaxResult list() {
        return list("all");
    }

    @Override
    public AjaxResult list(String scope) {
        try {
            Map<String, Object> data = new HashMap<>();
            data.put("defaultId", defaultId);
            data.put("allowPlayerSelect", allowPlayerSelect());
            data.put("scope", normalizeScopeValue(scope));
            data.put("rows", toVos(scope));
            return AjaxResult.success(data);
        } catch (Throwable t) {
            return AjaxResult.error("云游戏客户端查询失败：" + t.getMessage());
        }
    }

    @Override
    public AjaxResult scopes() {
        try {
            int total = 0;
            int unassigned = 0;
            Map<String, Integer> counts = new java.util.TreeMap<>();
            for (CloudClient c : clients.values()) {
                total++;
                String s = c.getAdminScope();
                if (s.isEmpty()) {
                    unassigned++;
                } else {
                    Integer old = counts.get(s);
                    counts.put(s, old == null ? 1 : old + 1);
                }
            }
            List<Map<String, Object>> list = new ArrayList<>();
            Map<String, Object> un = new HashMap<>();
            un.put("value", "__unassigned__");
            un.put("label", "未分配");
            un.put("count", unassigned);
            list.add(un);
            for (Map.Entry<String, Integer> e : counts.entrySet()) {
                Map<String, Object> item = new HashMap<>();
                item.put("value", e.getKey());
                item.put("label", e.getKey());
                item.put("count", e.getValue());
                list.add(item);
            }
            Map<String, Object> data = new HashMap<>();
            data.put("total", total);
            data.put("scopes", list);
            return AjaxResult.success(data);
        } catch (Throwable t) {
            return AjaxResult.error("管理范围统计失败：" + t.getMessage());
        }
    }

    @Override
    public AjaxResult setAdminScope(String id, String adminScope) {
        try {
            CloudClient c = id == null ? null : clients.get(id);
            if (c == null) {
                return AjaxResult.error("客户端不存在: " + id);
            }
            c.setAdminScope(normalizeScopeValue(adminScope));
            save();
            return AjaxResult.success("管理范围已更新", findVo(id));
        } catch (Throwable t) {
            return AjaxResult.error("管理范围更新失败：" + t.getMessage());
        }
    }

    // ===== 管理 =====

    @Override
    public AjaxResult create(Map<String, Object> body) {
        try {
            String id = "";
            CloudClient c = new CloudClient();
            List<String> aliasOut = new ArrayList<>();
            if (body != null && body.containsKey("aliases")) {
                String err = validateAliases(body.get("aliases"), id, aliasOut);
                if (err != null) {
                    return AjaxResult.error(err);
                }
            }
            String poolErr = validatePool(body == null ? null : body.get("pool"));
            if (poolErr != null) {
                return AjaxResult.error(poolErr);
            }
            applyBody(c, body);
            if (body != null && body.containsKey("aliases")) {
                c.setAliases(aliasOut);
            }
            String pkgErr = validatePackageReference(c.getPackageId());
            if (pkgErr != null) {
                return AjaxResult.error(pkgErr);
            }
            c.setOrder(maxOrder() + 1);
            c.setSource(deriveSource(c));
            c.setMissing(!entryExists(c));
            // id 由 SOYS @TableId(AUTO) 生成；写入后回读数字 id。
            store.save(c);
            id = c.getId();
            if (id.isEmpty()) {
                return AjaxResult.error("新增失败：未能生成客户端 id");
            }
            clients.put(id, c);
            save();
            publishPages();
            return AjaxResult.success("已新增云游戏客户端 " + id, findVo(id));
        } catch (Throwable t) {
            return AjaxResult.error("新增失败：" + t.getMessage());
        }
    }

    @Override
    public AjaxResult update(String id, Map<String, Object> body) {
        try {
            CloudClient c = clients.get(id);
            if (c == null) {
                return AjaxResult.error("客户端不存在: " + id);
            }
            Boolean enabled = toBool(body == null ? null : body.get("enabled"));
            if (Boolean.FALSE.equals(enabled) && id.equals(defaultId)) {
                return AjaxResult.error("默认客户端不可关闭，请先将其它客户端设为默认");
            }
            List<String> aliasOut = new ArrayList<>();
            boolean hasAliases = body != null && body.containsKey("aliases");
            if (hasAliases) {
                String err = validateAliases(body.get("aliases"), id, aliasOut);
                if (err != null) {
                    return AjaxResult.error(err);
                }
            }
            String poolErr = validatePool(body == null ? null : body.get("pool"));
            if (poolErr != null) {
                return AjaxResult.error(poolErr);
            }
            applyBody(c, body);
            if (hasAliases) {
                c.setAliases(aliasOut);
            }
            String pkgErr = validatePackageReference(c.getPackageId());
            if (pkgErr != null) {
                return AjaxResult.error(pkgErr);
            }
            if (c.getPath().isEmpty()) {
                return AjaxResult.error("请填写设备 IP 与端口");
            }
            c.setSource(deriveSource(c));
            c.setMissing(!entryExists(c));
            save();
            publishPages();
            return AjaxResult.success("已保存云游戏客户端 " + id, findVo(id));
        } catch (Throwable t) {
            return AjaxResult.error("保存失败：" + t.getMessage());
        }
    }

    @Override
    public AjaxResult setEnabled(String id, boolean enabled) {
        try {
            CloudClient c = clients.get(id);
            if (c == null) {
                return AjaxResult.error("客户端不存在: " + id);
            }
            if (!enabled && id.equals(defaultId)) {
                return AjaxResult.error("默认客户端不可关闭，请先将其它客户端设为默认");
            }
            c.setEnabled(enabled);
            save();
            publishPages();
            return AjaxResult.success((enabled ? "已启用 " : "已关闭 ") + id, null);
        } catch (Throwable t) {
            return AjaxResult.error("操作失败：" + t.getMessage());
        }
    }

    @Override
    public AjaxResult setDefault(String id) {
        try {
            CloudClient c = clients.get(id);
            if (c == null) {
                return AjaxResult.error("客户端不存在: " + id);
            }
            if (c.isMissing()) {
                return AjaxResult.error("该客户端入口缺失，无法设为默认");
            }
            if (!c.isEnabled()) {
                return AjaxResult.error("该客户端已关闭，无法设为默认");
            }
            int minOrder = Integer.MAX_VALUE;
            for (CloudClient item : clients.values()) {
                minOrder = Math.min(minOrder, item.getOrder());
            }
            c.setOrder(minOrder == Integer.MAX_VALUE ? 0 : minOrder - 1);
            save();
            publishPages();
            return AjaxResult.success("默认客户端已设为 " + id, null);
        } catch (Throwable t) {
            return AjaxResult.error("设置默认客户端失败：" + t.getMessage());
        }
    }

    @Override
    public AjaxResult delete(String id) {
        try {
            CloudClient c = id == null ? null : clients.get(id);
            if (c == null) {
                return AjaxResult.error("客户端不存在: " + id);
            }
            com.github.cocosoys.mc.webgame.web.cloud.CloudPlayService play = plugin.getCloudPlayService();
            if (play != null) {
                if (play.isBusy(id)) {
                    return AjaxResult.error("云机占用中，请先强制结束会话再删除");
                }
                if (play.hasActiveSessions(id)) {
                    return AjaxResult.error("云机仍有未结束会话，请先强制结束会话再删除");
                }
                if (play.hasUnconfirmedEnd(id)) {
                    return AjaxResult.error("上一轮强制结束未确认，请重试强制结束后再删除");
                }
            }
            // 先撤销该客户端的直播前缀；publish() 只会遍历仍存在的客户端，
            // 已删除条目的 liveTag 不会被自动清理。
            try {
                if (plugin.getCloudClientPages() != null) {
                    plugin.getCloudClientPages().closeLive(id);
                }
            } catch (Throwable t) {
                LOG.log(Level.FINE, "删除前关闭直播前缀失败 " + id + ": " + t);
            }
            clients.remove(id);
            store.delete(CloudClient.class, id);
            defaultId = pickFallbackDefault();
            publishPages();
            return AjaxResult.success("已删除 " + id + "；云机重新上报后会生成新 ID", null);
        } catch (Throwable t) {
            return AjaxResult.error("删除失败：" + t.getMessage());
        }
    }

    @Override
    public AjaxResult reorder(List<String> ids) {
        try {
            if (ids == null || ids.isEmpty()) {
                return AjaxResult.error("排序列表不能为空");
            }
            List<String> applied = new ArrayList<>();
            int next = 0;
            for (String id : ids) {
                CloudClient c = id == null ? null : clients.get(id);
                if (c == null || applied.contains(id)) {
                    continue;
                }
                c.setOrder(next++);
                applied.add(id);
            }
            for (CloudClient c : versions()) {
                if (!applied.contains(c.getId())) {
                    c.setOrder(next++);
                }
            }
            save();
            publishPages();
            Map<String, Object> data = new HashMap<>();
            data.put("rows", toVos());
            return AjaxResult.success("排序已保存", data);
        } catch (Throwable t) {
            return AjaxResult.error("排序保存失败：" + t.getMessage());
        }
    }

    @Override
    public AjaxResult setAllowPlayerSelect(boolean allow) {
        try {
            if (!allow && !isServableQuiet(defaultId)) {
                return AjaxResult.error("默认客户端不可用（已关闭或入口缺失），请先在列表中调整排序");
            }
            if (plugin.getWebGameConfig() != null) {
                plugin.getWebGameConfig().setCloudAllowPlayerSelect(allow);
            }
            save();
            publishPages();
            return AjaxResult.success(allow
                    ? "已允许玩家自行选择客户端"
                    : "已禁止玩家自行选择客户端，/cloud/ 将直接进入默认客户端", null);
        } catch (Throwable t) {
            return AjaxResult.error("设置失败：" + t.getMessage());
        }
    }

    // ===== 供页面使用 =====

    @Override
    public List<CloudClient> versions() {
        List<CloudClient> list = new ArrayList<>(clients.values());
        list.sort((a, b) -> {
            int cmp = Integer.compare(a.getOrder(), b.getOrder());
            return cmp != 0 ? cmp : ID_COMPARATOR.compare(a.getId(), b.getId());
        });
        return list;
    }

    /** 窄接口：按 id 查设备，语义等同改造前 {@code CloudPlayService.findClient} 的线性扫描。 */
    @Override
    public CloudClient find(String id) {
        if (id == null) {
            return null;
        }
        for (CloudClient c : versions()) {
            if (c.getId().equals(id)) {
                return c;
            }
        }
        return null;
    }

    @Override
    public List<CloudClient> all() {
        return versions();
    }

    @Override
    public String defaultId() {
        return defaultId;
    }

    @Override
    public String publicBase() {
        String learned = packageBase == null ? "" : packageBase.trim();
        if (!learned.isEmpty()) {
            return learned;
        }
        // 回退：云机实例若由会话 agent 直管（cloud-stream clients 列表为空），不会上报 report_base，
        // 导致 Paper 重启后 packageBase 恒为空、上传制品的下载地址生成为空。此时使用 config.yml 的 tunnel.public-base。
        String raw = plugin.getWebGameConfig() == null ? "" : plugin.getWebGameConfig().getPublicBase();
        if (raw == null) {
            return "";
        }
        raw = raw.trim();
        if (!(raw.startsWith("http://") || raw.startsWith("https://"))) {
            return "";
        }
        while (raw.endsWith("/")) {
            raw = raw.substring(0, raw.length() - 1);
        }
        return raw;
    }

    @Override
    public boolean allowPlayerSelect() {
        return plugin.getWebGameConfig() == null
                || plugin.getWebGameConfig().isCloudAllowPlayerSelect();
    }

    @Override
    public File resolveClientFile(CloudClient client) {
        if (client == null || CloudClient.isUrl(client.getPath())) {
            return null;
        }
        String path = client.getPath().trim();
        if (path.isEmpty()) {
            return null;
        }
        File file = new File(path);
        if (file.isAbsolute()) {
            return file.isFile() ? file : null;
        }
        File inData = new File(plugin.getDataFolder(), path);
        if (inData.isFile()) {
            return inData;
        }
        File dataDir = plugin.getDataFolder();
        File serverRoot = dataDir.getParentFile() == null ? null : dataDir.getParentFile().getParentFile();
        if (serverRoot != null) {
            File inServer = new File(serverRoot, path);
            if (inServer.isFile()) {
                return inServer;
            }
        }
        return null;
    }

    @Override
    public void setPackageReference(String id, String packageId) {
        CloudClient c = id == null ? null : clients.get(id);
        if (c == null) {
            return;
        }
        c.setPackageId(packageId == null ? "" : packageId.trim());
        save();
        publishPages();
    }

    @Override
    public int clearPackageReference(String packageId) {
        if (packageId == null || packageId.trim().isEmpty()) {
            return 0;
        }
        int count = 0;
        for (CloudClient c : clients.values()) {
            if (packageId.equals(c.getPackageId())) {
                c.setPackageId("");
                count++;
            }
        }
        if (count > 0) {
            save();
            publishPages();
        }
        return count;
    }

    @Override
    public void publishPages() {
        CloudClientPages pages = plugin.getCloudClientPages();
        if (pages == null) {
            return;
        }
        try {
            pages.publish();
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "云游戏客户端页面发布失败: " + t);
        }
    }

    // ===== 运行态：上报 / 心跳 / 手动刷新 =====

    @Override
    public AjaxResult report(String cloudKey, Map<String, Object> body) {
        try {
            // 契约解析集中到 DeviceReport：双写法、缺省语义与改造前逐字一致。
            com.github.cocosoys.mc.webgame.cloud.dto.DeviceReport r =
                    com.github.cocosoys.mc.webgame.cloud.dto.DeviceReport.from(body);
            if (!r.hasValidAddress()) {
                return AjaxResult.error("上报缺少有效的 ip/port");
            }
            String ip = r.ip;
            int port = r.port;
            String key = cloudKey == null ? "" : cloudKey.trim();
            String name = r.name;
            String version = r.version;
            String mcVersion = r.mcVersion;
            // 客户端自报 scheme：配了证书就是 https。缺省沿用条目原值，别把已有判断抹掉。
            Boolean reportedTls = r.tls;
            // 每设备证书：客户端只发公钥 PEM + DER 指纹，私钥不出本机。服务端以 PEM 实算
            // 指纹为准（上报的 sha 只当日志线索，绝不直接采信一个无法验证的字符串）。
            String certPem = r.certPem;
            String certSha = r.certSha256;
            // 被控端自己的 WebGame 基址：用来拼客户端包下载 URL，替代原来写死的
            // cloud.client-update.base-url。只接受 http(s)，末尾斜杠在 getter 里去掉。
            String reportBase = r.reportBase;
            if (reportBase.startsWith("http://") || reportBase.startsWith("https://")) {
                while (reportBase.endsWith("/")) {
                    reportBase = reportBase.substring(0, reportBase.length() - 1);
                }
                boolean changed = !reportBase.equals(packageBase);
                packageBase = reportBase;
                if (changed && plugin.getCloudClientPages() != null) {
                    plugin.getCloudClientPages().refreshClientManifest();
                }
            }

            CloudClient target = findByAddress(ip, port);
            boolean created = false;
            if (target == null) {
                // TOFU：首次上报直接登记（内网信任模型；之后以记录的密钥为准）
                target = new CloudClient();
                target.setName(name.isEmpty() ? (ip + ":" + port) : name);
                target.setEnabled(true);
                target.setOrder(maxOrder() + 1);
                target.setSource(CloudClient.SOURCE_URL);
                target.setMissing(false);
                target.setIp(ip);
                target.setPort(port);
                target.setTls(Boolean.TRUE.equals(reportedTls));
                target.setPath(target.pageUrl());
                target.setCloudKey(key);
                if (Boolean.TRUE.equals(reportedTls) && !certPem.isEmpty()) {
                    applyTlsCert(target, certPem, certSha);
                }
                target.setMcVersion(mcVersion);
                // id 由 SOYS @TableId(AUTO) 生成；写入后回读数字 id。
                store.save(target);
                String id = target.getId();
                if (id.isEmpty()) {
                    return AjaxResult.error("上报失败：未能生成设备 id");
                }
                clients.put(id, target);
                created = true;
                save();
            } else {
                // 已登记设备：密钥必须一致，否则拒绝（只能由管理员 applyKey 覆盖）
                String recorded = target.getCloudKey();
                if (!recorded.isEmpty() && !recorded.equals(key)) {
                    return AjaxResult.error("共享密钥不匹配：该设备已登记，请由管理员在 ERP/指令中更新密钥");
                }
                if (recorded.isEmpty()) {
                    target.setCloudKey(key);
                }
                target.setIp(ip);
                target.setPort(port);
                if (reportedTls != null) {
                    target.setTls(reportedTls);
                    target.setPath(rewriteScheme(target.getPath(), reportedTls));
                    if (target.getPath().isEmpty()) {
                        target.setPath(target.pageUrl());
                    }
                }
                if (Boolean.FALSE.equals(reportedTls)) {
                    clearTlsCert(target);
                } else if (!certPem.isEmpty()) {
                    applyTlsCert(target, certPem, certSha);
                }
                if (!name.isEmpty()) {
                    target.setName(name);
                }
                if (!mcVersion.isEmpty()) {
                    target.setMcVersion(mcVersion);
                }
            }
            if (!version.isEmpty()) {
                target.setVersion(version);
            }
            target.setLastReport(now());
            persistNow();
            final CloudClient probeTarget = target;
            // 上报后立刻验一次密钥（异步；失败也只会把状态标成 unauthorized，不影响登记）
            submitProbe(probeTarget, true);
            Map<String, Object> data = new HashMap<>();
            data.put("id", target.getId());
            data.put("created", created);
            return AjaxResult.success(created ? "设备已登记：" + target.getId() : "设备状态已更新：" + target.getId(), data);
        } catch (Throwable t) {
            return AjaxResult.error("上报失败：" + t.getMessage());
        }
    }

    /**
     * 把设备上报的证书钉到该条目。
     *
     * <p>只采信 PEM 实算的 SHA-256；客户端带的 {@code cert_sha256} 只用于发现
     * “它自己算的和发给我的不是一张证书”，不会直接写进配置。解析失败就保持
     * 原 pin / 回退全局 truststore，并留一条日志，避免一个坏 PEM 把设备判死。</p>
     */
    private boolean applyTlsCert(CloudClient target, String pem, String reportedSha) {
        X509Certificate cert = CloudPinnedCert.parse(pem);
        if (cert == null) {
            LOG.warning("设备 " + target.getId() + " 上报的证书无法解析，忽略本次 pin");
            return false;
        }
        String computed = CloudPinnedCert.sha256(cert);
        if (computed.isEmpty()) {
            LOG.warning("设备 " + target.getId() + " 上报的证书无法计算指纹，忽略本次 pin");
            return false;
        }
        String supplied = CloudPinnedCert.normalizePin(reportedSha);
        if (!supplied.isEmpty() && !supplied.equals(computed)) {
            LOG.warning("设备 " + target.getId() + " 上报的 cert_sha256 与 PEM 不符，以 PEM 实算为准："
                    + supplied + " != " + computed);
        }
        target.setTlsCertPem(pem);
        target.setTlsCertSha256(computed);
        target.setTlsCertSubject(cert.getSubjectX500Principal().getName());
        try {
            target.setTlsCertExpiresAt(TIME_FMT.format(
                    LocalDateTime.ofInstant(cert.getNotAfter().toInstant(), ZoneId.systemDefault())));
        } catch (Throwable t) {
            target.setTlsCertExpiresAt("");
        }
        LOG.info("设备 " + target.getId() + " 已 pin 证书 " + computed.substring(0, 16) + "…");
        return true;
    }

    private void clearTlsCert(CloudClient target) {
        target.setTlsCertPem("");
        target.setTlsCertSha256("");
        target.setTlsCertSubject("");
        target.setTlsCertExpiresAt("");
    }

    @Override
    public AjaxResult refresh(String id) {
        CloudClient c = id == null ? null : clients.get(id);
        if (c == null) {
            return AjaxResult.error("客户端不存在: " + id);
        }
        if (c.address().isEmpty()) {
            return AjaxResult.error("该条目未配置设备地址（ip/port），请先让客户端上报或手动填写");
        }
        CloudClientProbe.Result r = probeClient(c, c.getCloudKey());
        applyResult(c, r);
        // P2：探针通且密钥对时，顺手把云机本地 outbox 的报到取走
        if (r.reachable && r.authorized) {
            pullOutbox(c);
        }
        persistNow();
        return AjaxResult.success(summary(c, r), findVo(id));
    }

    @Override
    public AjaxResult refreshAll() {
        return refreshAll("all");
    }

    @Override
    public AjaxResult refreshAll(String scope) {
        List<CloudClient> targets = new ArrayList<>();
        for (CloudClient c : clients.values()) {
            if (!inScope(c, scope)) {
                continue;
            }
            if (!c.address().isEmpty()) {
                targets.add(c);
            }
        }
        if (targets.isEmpty()) {
            return AjaxResult.error("当前范围没有可刷新的设备（条目未配置 ip/port）");
        }
        ExecutorService pool = ensurePool();
        List<java.util.concurrent.Future<CloudClientProbe.Result>> futures = new ArrayList<>();
        for (CloudClient c : targets) {
            futures.add(pool.submit(() -> {
                CloudClientProbe.Result rr = probeClient(c, c.getCloudKey());
                if (rr.reachable && rr.authorized) {
                    pullOutbox(c);
                }
                return rr;
            }));
        }
        int ok = 0;
        int unauthorized = 0;
        int failed = 0;
        for (int i = 0; i < futures.size(); i++) {
            CloudClient c = targets.get(i);
            CloudClientProbe.Result r;
            try {
                r = futures.get(i).get(probeTimeoutMs() + 1000L, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (Throwable t) {
                r = null;
            }
            if (r == null) {
                c.setLastCheck(now());
                c.setFailCount(c.getFailCount() + 1);
                c.setHealthReason("探测超时（" + probeTimeoutMs() + "ms 内无响应）");
                if (shouldMarkOffline(c)) {
                    c.setStatus(CloudClient.STATUS_OFFLINE);
                }
                failed++;
                continue;
            }
            applyResult(c, r);
            if (!r.reachable) {
                failed++;
            } else if (!r.authorized) {
                unauthorized++;
            } else {
                ok++;
            }
        }
        persistNow();
        Map<String, Object> data = new HashMap<>();
        data.put("total", targets.size());
        data.put("online", ok);
        data.put("unauthorized", unauthorized);
        data.put("failed", failed);
        data.put("rows", toVos(scope));
        return AjaxResult.success("刷新完成：在线 " + ok + " / 鉴权失败 " + unauthorized + " / 不可达 " + failed, data);
    }

    @Override
    public AjaxResult applyKey(String id, String key) {
        CloudClient c = id == null ? null : clients.get(id);
        if (c == null) {
            return AjaxResult.error("客户端不存在: " + id);
        }
        String k = key == null ? "" : key.trim();
        if (k.isEmpty()) {
            return AjaxResult.error("密钥不能为空");
        }
        if (c.address().isEmpty()) {
            return AjaxResult.error("该条目未配置设备地址（ip/port）");
        }
        CloudClientProbe.Result r = probeClient(c, k);
        if (!r.reachable) {
            return AjaxResult.error("设备不可达，未更新密钥：" + r.error);
        }
        if (!r.authorized) {
            return AjaxResult.error("该密钥被设备拒绝（HTTP " + r.httpStatus + "），未更新");
        }
        c.setCloudKey(k);
        applyResult(c, r);
        persistNow();
        return AjaxResult.success("密钥已更新并验证通过", findVo(id));
    }

    /**
     * 绑定台账落库后，把云机上报的同一把口令回写进设备记录的 {@code cloud_key}。
     *
     * <p>口令的真源只有一处——绑定台账（云机生成并经 {@code /cloud/bind} 回调写入）。
     * 探针（心跳 / 手动刷新 / 会话下发）读的却是设备记录上的 {@code cloud_key}，
     * 以前两处互不相通：台账有口令、设备行是空 → 探针 401 → ERP 显示"密钥不符"，
     * 逼管理员再手工贴一次口令走 {@link #applyKey}。绑定成功即回写，这条手工步骤就没了。</p>
     *
     * <p>只按 host:port 精确匹配，不做模糊猜测；回写后立刻异步探测一次，状态随即刷新。</p>
     *
     * @param endpoint 归一化后的 host:port（与 {@code CloudClient#address()} 同形）
     * @param token    云机生成的绑定口令
     * @return 命中的设备条数（0 或 1；台账登记早于设备录入时为 0）
     */
    @Override
    public int applyBindingToken(String endpoint, String token) {
        String ep = endpoint == null ? "" : endpoint.trim();
        String k = token == null ? "" : token.trim();
        if (ep.isEmpty() || k.isEmpty()) {
            return 0;
        }
        int matched = 0;
        for (CloudClient c : clients.values()) {
            if (!ep.equalsIgnoreCase(c.address())) {
                continue;
            }
            matched++;
            if (k.equals(c.getCloudKey())) {
                // 口令已经一致（重复回调/幂等重绑），不必再落盘
                continue;
            }
            c.setCloudKey(k);
            dirty = true;
            persistNow();
            LOG.info("设备 " + c.getId() + "（" + c.getName() + "）的共享密钥已由绑定台账回写：" + ep);
            // 绑定页（/cloud/{id}/）的 TOKEN 在发布时就烤进了 HTML；回写口令后必须重发一次，
            // 否则页面里还是空 TOKEN，玩家启动会被 CloudPlayService 判「令牌不正确」。
            publishPages();
            submitProbe(c, true);
        }
        return matched;
    }

    @Override
    public void startHeartbeat() {
        if (heartbeatTask != null) {
            return;
        }
        int period = heartbeatSeconds();
        ensurePool();
        // 首轮立即跑（服务器重启后立刻校准状态），之后每 period 秒一轮
        Bukkit.getScheduler().runTaskLaterAsynchronously(plugin, this::runHeartbeatRound, 1L);
        heartbeatTask = Bukkit.getScheduler().runTaskTimerAsynchronously(
                plugin, this::runHeartbeatRound, period * 20L, period * 20L);
        LOG.info("云游戏客户端心跳已启动：周期 " + period + "s，离线阈值 " + ttlSeconds() + "s");
    }

    @Override
    public void stopHeartbeat() {
        BukkitTask task = heartbeatTask;
        heartbeatTask = null;
        if (task != null) {
            try {
                task.cancel();
            } catch (Throwable ignored) {
            }
        }
        ExecutorService pool = probePool;
        probePool = null;
        if (pool != null) {
            pool.shutdownNow();
        }
    }

    /**
     * 一轮全量探测（异步线程内执行；同一时刻只允许一轮）。
     *
     * <p>三条硬要求（来自实测事故：12:56–13:34 连续 22 次 connect timeout 直接把机器判离线，
     * 而同一时刻同机复刻探测 200/4–294ms，日志里没有任何痕迹）：</p>
     * <ul>
     *   <li><b>可解释</b>：每一轮只要有失败就走一条 WARN 汇总（哪台、什么原因、耗时），不再只留 yml 里最后一条；</li>
     *   <li><b>可自愈</b>：{@code probing} 只由本方法的 finally 释放；万一某轮被卡住超过 2 个周期，
     *       下一次触发会强制释放并继续，而不是永久静默停摆；</li>
     *   <li><b>不拖死</b>：单台设备的等待预算按"探测本身可能走 http+https 两条路"给足（2×超时+2s），
     *       超时按失败计，但不会阻塞后续设备。</li>
     * </ul>
     */
    private void runHeartbeatRound() {
        squelchRounds();
        roundStartedAt = System.currentTimeMillis();
        int total = 0;
        int okCount = 0;
        List<String> failures = new ArrayList<>();
        try {
            List<CloudClient> targets = new ArrayList<>();
            for (CloudClient c : clients.values()) {
                if (!c.address().isEmpty()) {
                    targets.add(c);
                }
            }
            if (targets.isEmpty()) {
                return;
            }
            total = targets.size();
            ExecutorService pool = ensurePool();
            List<java.util.concurrent.Future<CloudClientProbe.Result>> futures = new ArrayList<>();
            for (CloudClient c : targets) {
                futures.add(pool.submit(() -> {
                    CloudClientProbe.Result rr = probeClient(c, c.getCloudKey());
                    // P2：探针通且密钥对时，顺手取走云机本地 outbox 的报到
                    if (rr.reachable && rr.authorized) {
                        pullOutbox(c);
                    }
                    return rr;
                }));
            }
            long budget = probeTimeoutMs() * 2L + 2000L;
            for (int i = 0; i < futures.size(); i++) {
                CloudClient c = targets.get(i);
                CloudClientProbe.Result r;
                try {
                    r = futures.get(i).get(budget, java.util.concurrent.TimeUnit.MILLISECONDS);
                } catch (Throwable t) {
                    r = null;
                }
                if (r == null) {
                    String why = "探测超时（" + budget + "ms 内未返回）";
                    c.setLastCheck(now());
                    c.setFailCount(c.getFailCount() + 1);
                    c.setHealthReason(why);
                    if (shouldMarkOffline(c)) {
                        c.setStatus(CloudClient.STATUS_OFFLINE);
                    }
                    failures.add(c.getId() + "(" + c.getName() + "): " + why);
                } else {
                    applyResult(c, r);
                    if (r.reachable && r.authorized && r.error.isEmpty()) {
                        okCount++;
                    } else {
                        failures.add(c.getId() + "(" + c.getName() + "): " + reasonOf(r));
                    }
                }
            }
            dirty = true;
            persistIfDue(false);
            if (!failures.isEmpty()) {
                LOG.warning("云游戏客户端探测：共 " + total + " 台，成功 " + okCount
                        + "，失败 " + failures.size() + " → " + join(failures));
            } else {
                LOG.fine("云游戏客户端探测：共 " + total + " 台全部在线");
            }
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "云游戏客户端心跳失败: " + t, t);
        } finally {
            roundStartedAt = 0;
            probing.set(false);
        }
    }

    /**
     * 处理"上一轮还没结束就又触发"的情况：正常跳过，卡死则强制释放。
     * <p>阈值取 2 个心跳周期（最少 60 秒）：轮内每台设备都有明确等待预算，真超过这个时间
     * 只可能是任务被挂住（例如 DNS/代理层不返回），继续静默等于健康监测停摆。</p>
     */
    private void squelchRounds() {
        long started = roundStartedAt;
        long now = System.currentTimeMillis();
        if (probing.compareAndSet(false, true)) {
            return;
        }
        long limit = Math.max(60_000L, heartbeatSeconds() * 2000L);
        if (started > 0 && now - started > limit) {
            LOG.warning("上一轮云游戏探测已运行 " + ((now - started) / 1000)
                    + " 秒仍未结束（疑似单轮卡死），强制释放锁并开始新一轮");
            probing.set(false);
            if (probing.compareAndSet(false, true)) {
                return;
            }
        }
        // 常规并发：上一轮还没完，本轮跳过（下一轮会再试）
        LOG.fine("上一轮云游戏探测仍在执行，跳过本轮");
    }

    /** 失败原因归一：可达但密钥错 / 健康异常 / 不可达 三类。 */
    private static String reasonOf(CloudClientProbe.Result r) {
        if (!r.reachable) {
            return "不可达：" + r.error;
        }
        if (!r.authorized) {
            return "密钥被拒（HTTP " + r.httpStatus + "）";
        }
        return "健康异常：" + r.error;
    }

    private static String join(List<String> parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (sb.length() > 0) {
                sb.append("；");
            }
            sb.append(p);
        }
        return sb.toString();
    }

    /**
     * P2：主动拉取云机本地 outbox 里的「启动报到」。
     *
     * <p>方向反转的落点。以前是云机 POST 到服务器（1.20.1 强制 HTTPS → 426 →
     * {@code report_base} 学不到 → 下发失败）。现在云机只把报到写进本地
     * {@code state/report-outbox.json}，由这里在既有心跳/刷新里取走，用的仍是
     * 服务端这一侧的 TLS（独立 truststore / 按设备 cert pin / 可选 trust-all），
     * 所以公网部署时证书问题全部留在服务器，云机出站零 TLS 依赖。</p>
     *
     * <p><b>只补运行态，不新建记录</b>：能拉到说明台账里已有该设备的地址（管理员
     * 添加时填的），所以这里不复制 {@code report()} 的 TOFU 登记逻辑 —— 否则地址
     * 一不一致就会凭空多出一条设备记录。TOFU 仍由旧推送路径负责（双路并存）。</p>
     *
     * @return true 表示取到了新 rev 并已应用
     */
    private boolean pullOutbox(CloudClient c) {
        if (c == null || c.address().isEmpty() || !c.isEnabled()) {
            return false;
        }
        try {
            int timeout = Math.min(probeTimeoutMs(), 1500);
            CloudClientProbe.Outbox ob = CloudClientProbe.fetchOutbox(
                    c.getIp(), c.getPort(), c.getCloudKey(), timeout, c.isTls(),
                    trustAllCerts(), trustStorePath(), trustStorePassword(), trustStoreType(),
                    c.getTlsCertPem(), c.getTlsCertSha256());
            if (!ob.ok || ob.json.isEmpty() || ob.rev <= c.getReportRev()) {
                return false;
            }
            com.github.cocosoys.mc.webgame.cloud.dto.DeviceReport r =
                    com.github.cocosoys.mc.webgame.cloud.dto.DeviceReport.fromJson(ob.json);
            if (!r.hasValidAddress()) {
                LOG.fine("设备 " + c.getId() + " 的 outbox 报到缺少有效地址，忽略 rev=" + ob.rev);
                return false;
            }
            if (!r.ip.isEmpty() && !r.ip.equals(c.getIp())) {
                // 云机自报的地址与台账不一致：不覆盖地址（可能是多网卡/VPN），只记线索。
                LOG.info("设备 " + c.getId() + " 的 outbox 地址与台账不一致（" + r.ip + ":" + r.port
                        + " vs " + c.getIp() + ":" + c.getPort() + "），保留台账地址");
            }
            if (!r.version.isEmpty()) {
                c.setVersion(r.version);
            }
            if (r.tls != null) {
                c.setTls(r.tls);
            }
            if (Boolean.TRUE.equals(r.tls) && !r.certPem.isEmpty()) {
                applyTlsCert(c, r.certPem, r.certSha256);
            } else if (Boolean.FALSE.equals(r.tls)) {
                clearTlsCert(c);
            }
            if (!r.name.isEmpty() && c.getName().trim().isEmpty()) {
                c.setName(r.name);
            }
            String rb = r.reportBase;
            if (rb.startsWith("http://") || rb.startsWith("https://")) {
                while (rb.endsWith("/")) {
                    rb = rb.substring(0, rb.length() - 1);
                }
                boolean changed = !rb.equals(packageBase);
                packageBase = rb;
                if (changed && plugin.getCloudClientPages() != null) {
                    plugin.getCloudClientPages().refreshClientManifest();
                }
            }
            c.setLastReport(now());
            c.setReportRev(ob.rev);
            dirty = true;
            persistNow();
            LOG.info("已从设备 " + c.getId() + "（" + c.getName() + "）取走启动报到 rev=" + ob.rev
                    + "：version=" + c.getVersion() + "，tls=" + c.isTls());
            return true;
        } catch (Throwable t) {
            LOG.log(Level.FINE, "拉取设备 " + c.getId() + " 的 outbox 失败: " + t);
            return false;
        }
    }

    /** 单独的异步探测（上报后立即验证密钥用）。 */
    private void submitProbe(CloudClient c, boolean persistAfter) {
        try {
            ensurePool().submit(() -> {
                try {
                    CloudClientProbe.Result r = probeClient(c, c.getCloudKey());
                    applyResult(c, r);
                    dirty = true;
                    if (persistAfter) {
                        // 上报/绑定回调都是低频动作，探测完立刻落盘。
                        // 以前走 persistIfDue(false) 会被 60s 节流挡住：内存里已是 online，
                        // 磁盘上还停在 unauthorized，进程一重启就"回退"成密钥不符。
                        persistNow();
                    }
                } catch (Throwable t) {
                    LOG.log(Level.FINE, "上报后探测失败: " + t);
                }
            });
        } catch (Throwable t) {
            LOG.log(Level.FINE, "提交探测任务失败: " + t);
        }
    }

    /**
     * 按条目记录的 scheme 探测；明文失败时自动回退试一次 HTTPS。
     *
     * <p>回退是必要的：设备一开证书，明文请求会直接断（同一端口先嗅探后握手），
     * 而管理员的既有条目里记的还是 {@code tls=false}。回退只影响"这次探测怎么连"，
     * <b>不</b>会改写条目（曾经的实现会在失败路径上翻转 scheme，运维看不到是谁改的）。</p>
     */
    private CloudClientProbe.Result probeClient(CloudClient c, String key) {
        boolean trustAll = trustAllCerts();
        String store = trustStorePath();
        String pass = trustStorePassword();
        String type = trustStoreType();
        CloudClientProbe.Result r = CloudClientProbe.probe(
                c.getIp(), c.getPort(), key, probeTimeoutMs(), c.isTls(), trustAll, store, pass, type,
                c.getTlsCertPem(), c.getTlsCertSha256());
        if (r.reachable || c.isTls()) {
            return r;
        }
        CloudClientProbe.Result tls = CloudClientProbe.probe(
                c.getIp(), c.getPort(), key, probeTimeoutMs(), true, trustAll, store, pass, type,
                c.getTlsCertPem(), c.getTlsCertSha256());
        return tls.reachable ? tls : r;
    }

    /** 是否跳过证书校验（{@code cloud.probe.trust-all}，默认 true：云机自签证书 SAN 不含内网 IP）。 */
    private boolean trustAllCerts() {
        try {
            return plugin.getConfig().getBoolean("cloud.probe.trust-all", true);
        } catch (Throwable t) {
            return true;
        }
    }

    /** 独立 truststore：相对路径按服务端根目录解析；空=沿用 JVM 默认信任库。 */
    private String trustStorePath() {
        try {
            String raw = plugin.getConfig().getString("cloud.probe.trust-store", "");
            if (raw == null || raw.trim().isEmpty()) {
                return "";
            }
            File f = new File(raw.trim());
            if (!f.isAbsolute()) {
                File serverRoot = plugin.getDataFolder().getParentFile().getParentFile();
                f = new File(serverRoot, raw.trim());
            }
            return f.getAbsolutePath();
        } catch (Throwable t) {
            return "";
        }
    }

    private String trustStorePassword() {
        try {
            String v = plugin.getConfig().getString("cloud.probe.trust-store-password", "");
            return v == null ? "" : v;
        } catch (Throwable t) {
            return "";
        }
    }

    private String trustStoreType() {
        try {
            String v = plugin.getConfig().getString("cloud.probe.trust-store-type", "JKS");
            return v == null || v.trim().isEmpty() ? "JKS" : v.trim();
        } catch (Throwable t) {
            return "JKS";
        }
    }

    /** 把一次探测结果落到条目上（online / degraded / unauthorized / offline + TTL 判定）。 */
    private void applyResult(CloudClient c, CloudClientProbe.Result r) {
        String before = c.getStatus();
        c.setLastCheck(now());
        c.setLatencyMs(r.latencyMs);
        if (!r.reachable) {
            c.setFailCount(c.getFailCount() + 1);
            c.setHealthReason("不可达：" + r.error);
            if (shouldMarkOffline(c)) {
                c.setStatus(CloudClient.STATUS_OFFLINE);
            }
            logTransition(c, before, r);
            return;
        }
        if (!r.authorized) {
            c.setStatus(CloudClient.STATUS_UNAUTHORIZED);
            c.setFailCount(c.getFailCount() + 1);
            c.setHealthReason("共享密钥被拒（HTTP " + r.httpStatus + "）");
            logTransition(c, before, r);
            return;
        }
        // 端口通、密钥也对，但健康端点自己报错（典型是 8080 在听、画面子系统返回 503）：
        // 单独记 degraded，既不让玩家进，也不假装"离线"
        if (!r.error.isEmpty()) {
            c.setStatus(CloudClient.STATUS_DEGRADED);
            c.setFailCount(c.getFailCount() + 1);
            // r.error 自己就带 HTTP 状态码（HTTP 503 / health.ok=false），别再重复一遍
            c.setHealthReason("健康检查异常：" + r.error);
            logTransition(c, before, r);
            return;
        }
        // 只有"完整成功"（200 + 密钥通过 + health.ok）才认探测到的那条 scheme：
        // 失败路径一律不改条目，避免静默翻配置
        if (r.tls != c.isTls()) {
            c.setTls(r.tls);
            c.setPath(rewriteScheme(c.getPath(), r.tls));
        }
        c.setStatus(CloudClient.STATUS_ONLINE);
        c.setHealthReason("");
        c.setLastOk(now());
        c.setFailCount(0);
        // #126: 顺手记住云机报的 clients 目录（大包要手动投放时，管理员要的就是这个路径）
        clientRootCache.put(c.getId(), r.clientRoot);
        if (!r.version.isEmpty()) {
            c.setVersion(r.version);
        }
        if (r.uptimeSeconds > 0) {
            c.setUptimeSeconds(r.uptimeSeconds);
        }
        logTransition(c, before, r);
    }

    /** 状态变化才打日志：掉线/恢复必须留痕，其余不刷屏。 */
    private void logTransition(CloudClient c, String before, CloudClientProbe.Result r) {
        String after = c.getStatus();
        if (after.equals(before)) {
            return;
        }
        if (CloudClient.STATUS_OFFLINE.equals(after)) {
            LOG.warning("云游戏客户端 " + c.getId() + "(" + c.getName() + ") 判定离线（此前 "
                    + (before == null || before.isEmpty() ? "未知" : before) + "）：" + c.getHealthReason()
                    + "；连续失败 " + c.getFailCount() + " 次");
        } else if (CloudClient.STATUS_ONLINE.equals(after)) {
            LOG.info("云游戏客户端 " + c.getId() + "(" + c.getName() + ") 恢复在线："
                    + r.latencyMs + "ms，版本 " + (r.version.isEmpty() ? "未知" : r.version));
        }
    }

    /** 只替换 URL 的 scheme；自定义路径（非 http(s) 开头）原样保留。 */
    private static String rewriteScheme(String path, boolean tls) {
        if (path == null || path.isEmpty()) {
            return path;
        }
        String p = path.trim();
        if (p.startsWith("https://")) {
            return tls ? p : "http://" + p.substring("https://".length());
        }
        if (p.startsWith("http://")) {
            return tls ? "https://" + p.substring("http://".length()) : p;
        }
        return path;
    }

    /** 离线判定：成功过→看 lastOk 距现在是否超过 TTL；从未成功→连续 3 次失败。 */
    private boolean shouldMarkOffline(CloudClient c) {
        String lastOk = c.getLastOk();
        if (lastOk == null || lastOk.isEmpty()) {
            return c.getFailCount() >= 3;
        }
        try {
            LocalDateTime t = LocalDateTime.parse(lastOk, TIME_FMT);
            long ageSeconds = java.time.Duration.between(t, LocalDateTime.now()).getSeconds();
            return ageSeconds > ttlSeconds();
        } catch (Throwable t) {
            return c.getFailCount() >= 3;
        }
    }

    /** 规范化 ERP 管理范围：空串=未分配；ASCII 小写；只保留 a-z/0-9/_.-；最长 24。 */
    /**
     * 标签归一化：只做首尾去空白与长度截断（24 个码点），**不筛字符、不改大小写**。
     *
     * <p>以前这里只放行 {@code [a-z0-9_.-]} 并悄悄丢掉其它字符 —— 管理员填「测试」
     * 保存后会被洗成空串，列表仍显示「无」。按"管理员写什么就是什么"的约定，
     * 中文、空格都原样保留；这个字段只用于 ERP 列表分类，不参与 URL 或调度，
     * 没有理由限制字符集。</p>
     */
    private static String normalizeScopeValue(String scope) {
        String s = scope == null ? "" : scope.trim();
        if (s.isEmpty()) {
            return "";
        }
        if (s.codePointCount(0, s.length()) > 24) {
            return s.substring(0, s.offsetByCodePoints(0, 24));
        }
        return s;
    }

    /** scope=all/空=全部；__unassigned__=未分配；其余规范化后精确匹配。 */
    private static boolean inScope(CloudClient c, String scope) {
        String s = normalizeScopeValue(scope);
        if (s.isEmpty() || "all".equals(s)) {
            return true;
        }
        if ("__unassigned__".equals(s)) {
            return c.getAdminScope().isEmpty();
        }
        return c.getAdminScope().equals(s);
    }

    private String summary(CloudClient c, CloudClientProbe.Result r) {
        if (!r.reachable) {
            return "不可达：" + r.error;
        }
        if (!r.authorized) {
            return "密钥被拒绝（HTTP " + r.httpStatus + "）";
        }
        if (!r.error.isEmpty()) {
            return "健康检查异常（HTTP " + r.httpStatus + "）：" + r.error;
        }
        return "在线，版本 " + (r.version.isEmpty() ? "未知" : r.version)
                + "，耗时 " + r.latencyMs + "ms";
    }

    private CloudClient findByAddress(String ip, int port) {
        for (CloudClient c : clients.values()) {
            if (c.getPort() == port && c.getIp().equalsIgnoreCase(ip)) {
                return c;
            }
        }
        return null;
    }

    private ExecutorService ensurePool() {
        ExecutorService pool = probePool;
        if (pool == null || pool.isShutdown()) {
            synchronized (this) {
                if (probePool == null || probePool.isShutdown()) {
                    probePool = Executors.newFixedThreadPool(PROBE_CONCURRENCY, r -> {
                        Thread t = new Thread(r, "WebGame-CloudProbe");
                        t.setDaemon(true);
                        return t;
                    });
                }
                pool = probePool;
            }
        }
        return pool;
    }

    private int heartbeatSeconds() {
        int v = plugin.getConfig().getInt("cloud.heartbeat-seconds", DEFAULT_HEARTBEAT_SECONDS);
        return v >= 15 ? v : DEFAULT_HEARTBEAT_SECONDS;
    }

    private int ttlSeconds() {
        int v = plugin.getConfig().getInt("cloud.ttl-seconds", DEFAULT_TTL_SECONDS);
        return v >= 30 ? v : DEFAULT_TTL_SECONDS;
    }

    private int probeTimeoutMs() {
        int v = plugin.getConfig().getInt("cloud.probe-timeout-ms", DEFAULT_PROBE_TIMEOUT_MS);
        if (v < 500) {
            return DEFAULT_PROBE_TIMEOUT_MS;
        }
        return Math.min(v, 15000);
    }

    /** 上报/手动刷新这类低频动作：立刻落盘（这类调用本来就少）。 */
    private void persistNow() {
        save();
        lastPersistAt = System.currentTimeMillis();
        dirty = false;
    }

    /** 心跳类高频动作：只有状态变化且距上次落盘超过节流窗口才写。 */
    private void persistIfDue(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && !dirty) {
            return;
        }
        if (!force && now - lastPersistAt < PERSIST_MIN_INTERVAL_SECONDS * 1000L) {
            return;
        }
        save();
        lastPersistAt = now;
        dirty = false;
    }

    private static String now() {
        return LocalDateTime.now().format(TIME_FMT);
    }

    private static Object firstNonNull(Object a, Object b) {
        return a != null ? a : b;
    }

    /** 密钥掩码：保留前 4 后 4，中间固定 4 个星号。 */
    private static String maskKey(String key) {
        if (key == null || key.isEmpty()) {
            return "";
        }
        if (key.length() <= 8) {
            return "****";
        }
        return key.substring(0, 4) + "****" + key.substring(key.length() - 4);
    }

    // ===== 元数据 =====

    private synchronized void load() {
        Map<String, CloudClient> loaded = new TreeMap<>(ID_COMPARATOR);
        try {
            for (CloudClient c : store.select(CloudClient.class)) {
                if (c == null || !isValidId(c.getId())) {
                    continue;
                }
                if (c.getName() == null || c.getName().isEmpty()) {
                    c.setName(c.getId());
                }
                c.setPath(c.pageUrl());
                if (packageService != null && !c.getPackageId().isEmpty()) {
                    com.github.cocosoys.mc.webgame.spring.entity.ClientPackage pkg =
                            packageService.find(c.getPackageId());
                    if (pkg != null) {
                        c.setMcVersion(pkg.getVersion());
                    }
                }
                c.setSource(c.getSource());
                c.setAliases(parseAliases(c.getAliasesData()));
                c.setPool(c.getPool());
                c.setAdminScope(c.getAdminScope());
                c.setIp(c.getIp());
                c.setTlsCertSha256(c.getTlsCertSha256());
                c.setTlsCertPem(c.getTlsCertPem());
                c.setTlsCertSubject(c.getTlsCertSubject());
                c.setTlsCertExpiresAt(c.getTlsCertExpiresAt());
                c.setStatus(c.getStatus());
                c.setVersion(c.getVersion());
                c.setLastReport(c.getLastReport());
                c.setLastOk(c.getLastOk());
                c.setLastCheck(c.getLastCheck());
                c.setCloudKey(c.getCloudKey());
                c.setHealthReason(c.getHealthReason());
                loaded.put(c.getId(), c);
            }
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "读取云客户端数据失败: " + t);
        }

        for (CloudClient c : loaded.values()) {
            c.setMissing(!entryExists(c));
        }

        // 排序迁移：未指定顺序的条目按 id 顺序追加到已有序号之后
        int nextOrder = 0;
        for (CloudClient c : loaded.values()) {
            if (c.getOrder() >= 0 && c.getOrder() >= nextOrder) {
                nextOrder = c.getOrder() + 1;
            }
        }
        for (CloudClient c : loaded.values()) {
            if (c.getOrder() < 0) {
                c.setOrder(nextOrder++);
            }
        }

        this.clients = new ConcurrentSkipListMap<>(loaded);
        this.defaultId = pickFallbackDefault(loaded);
        save();
    }

    private synchronized void save() {
        try {
            for (CloudClient c : clients.values()) {
                c.setAliasesData(formatAliases(c.getAliases()));
                store.save(c);
            }
            // 默认设备永远取 order 最小的可用记录，不再单独保存默认 id。
            defaultId = pickFallbackDefault();
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "写入云客户端数据失败: " + t);
        }
    }

    private static java.util.List<String> parseAliases(String data) {
        java.util.List<String> out = new ArrayList<>();
        if (data == null || data.trim().isEmpty()) {
            return out;
        }
        for (String item : data.split(",")) {
            String alias = item.trim();
            if (!alias.isEmpty() && !out.contains(alias)) {
                out.add(alias);
            }
        }
        return out;
    }

    private static String formatAliases(java.util.List<String> aliases) {
        StringBuilder sb = new StringBuilder();
        if (aliases == null) {
            return "";
        }
        for (String alias : aliases) {
            if (alias == null || alias.trim().isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(alias.trim());
        }
        return sb.toString();
    }

    // ===== 辅助 =====

    private List<CloudClientVo> toVos() {
        return toVos("all");
    }

    /**
     * 台账 → "主机:端口" 索引。
     *
     * <p>读失败按空台账处理：台账文件在插件刚升级上来时可能还不存在，
     * 这时列表要能正常出，只是每台设备都显示"未绑定"。
     */
    private java.util.Map<String, java.util.Map<String, Object>> bindingsByEndpoint() {
        java.util.Map<String, java.util.Map<String, Object>> out = new java.util.HashMap<>();
        try {
            com.github.cocosoys.mc.webgame.spring.impl.CloudBindingServiceImpl svc =
                    new com.github.cocosoys.mc.webgame.spring.impl.CloudBindingServiceImpl(plugin);
            for (com.github.cocosoys.mc.webgame.spring.entity.CloudBinding b : svc.all()) {
                String ep = com.github.cocosoys.mc.webgame.spring.impl.CloudBindingServiceImpl
                        .endpointOf(b.getAddress());
                if (ep.isEmpty()) {
                    continue;
                }
                java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
                row.put("id", b.getId());
                row.put("address", b.getAddress());
                row.put("machine", b.getMachine());
                row.put("state", com.github.cocosoys.mc.webgame.spring.entity.CloudBinding.STATE_BOUND);
                out.put(ep, row);
            }
        } catch (Throwable t) {
            LOG.log(Level.FINE, "读取绑定台账失败（按空处理）", t);
        }
        return out;
    }

    private List<CloudClientVo> toVos(String scope) {
        List<CloudClientVo> rows = new ArrayList<>();
        String prefix = WebGameConfig.WEB_PLUGIN_PREFIX + PAGE_PATH;
        CloudClientPages pages = plugin.getCloudClientPages();
        // 绑定台账只读一次：N 台设备 × M 条台账用一个 Map 查，避免每行都读一遍文件。
        java.util.Map<String, java.util.Map<String, Object>> bindingsByEndpoint = bindingsByEndpoint();
        for (CloudClient c : versions()) {
            if (!inScope(c, scope)) {
                continue;
            }
            CloudClientVo vo = new CloudClientVo();
            vo.setId(c.getId());
            vo.setName(c.getName());
            vo.setPath(c.getPath());
            vo.setPackageId(c.getPackageId());
            String mcVersion = c.getMcVersion();
            String packageId = c.getPackageId();
            if (!packageId.isEmpty() && packageService != null) {
                com.github.cocosoys.mc.webgame.spring.entity.ClientPackage pkg = packageService.find(packageId);
                if (pkg != null) {
                    // 列表「MC 版本」列要显示的是解包目录名（如 1.7.10 / 1.16.5），不是包版本戳。
                    String targetDir = pkg.getTargetDir().trim();
                    if (!targetDir.isEmpty()) {
                        mcVersion = targetDir;
                    }
                    vo.setPackageName(pkg.getName());
                }
            }
            vo.setMcVersion(mcVersion);
            vo.setEnabled(c.isEnabled());
            vo.setOrder(c.getOrder());
            vo.setDefaultVersion(c.getId().equals(defaultId));
            vo.setSource(c.getSource());
            vo.setMissing(c.isMissing());
            vo.setPagePath(prefix + c.getId() + "/");
            String livePrefix = pages == null ? null : pages.livePrefixOf(c.getId());
            vo.setLivePath(livePrefix == null || livePrefix.isEmpty() ? "" : livePrefix + "/");
            vo.setIp(c.getIp());
            vo.setPort(c.getPort());
            vo.setTls(c.isTls());
            vo.setTlsCertPinned(!c.getTlsCertSha256().isEmpty());
            vo.setTlsCertSha256(c.getTlsCertSha256());
            vo.setTlsCertSubject(c.getTlsCertSubject());
            vo.setTlsCertExpiresAt(c.getTlsCertExpiresAt());
            vo.setAddress(c.address());
            vo.setBinding(bindingsByEndpoint.get(
                    com.github.cocosoys.mc.webgame.spring.impl.CloudBindingServiceImpl
                            .endpointOf(c.address())));
            vo.setStatus(c.getStatus());
            vo.setVersion(c.getVersion());
            vo.setUptimeSeconds(c.getUptimeSeconds());
            vo.setLastReport(c.getLastReport());
            vo.setLastOk(c.getLastOk());
            vo.setLastCheck(c.getLastCheck());
            vo.setFailCount(c.getFailCount());
            vo.setLatencyMs(c.getLatencyMs());
            vo.setCloudKeyMasked(maskKey(c.getCloudKey()));
            vo.setAliases(new ArrayList<>(c.getAliases()));
            vo.setPool(c.getPool());
            vo.setAdminScope(c.getAdminScope());
            vo.setHealthReason(c.getHealthReason());
            vo.setClientRoot(clientRootCache.getOrDefault(c.getId(), ""));
            String expected = "";
            String pkgName = "";
            com.github.cocosoys.mc.webgame.spring.service.ClientPackageService pkgs =
                    plugin.getClientPackageService();
            if (pkgs != null && !c.getPackageId().isEmpty()) {
                com.github.cocosoys.mc.webgame.spring.entity.ClientPackage p = pkgs.find(c.getPackageId());
                if (p != null && p.isCloud() && p.isEnabled()) {
                    expected = p.getVersion();
                    pkgName = p.getName();
                }
            }
            vo.setExpectedVersion(expected);
            vo.setPackageName(pkgName);
            // 版本一致性比的必须是"云机上真实装着的客户端版本"。原来这里比的是
            // c.getVersion()，那是 cloud-stream **服务自身**的版本（0.4.1 一类），
            // 与 Minecraft 客户端版本无关 —— 于是 "1.20.1 ≠ 0.4.1" 让每一行都
            // 报不一致。真实值只能问云机（agent /client/verify，缓存 120 秒），
            // 探不到就留空，不判 false（云机离线不等于版本错了）。
            com.github.cocosoys.mc.webgame.web.cloud.CloudPlayService play = plugin.getCloudPlayService();
            String actualVersion = play == null ? "" : play.clientVersionOf(c, expected);
            vo.setClientVersion(actualVersion);
            // 有期望版本但云机实际版本没探到时不判一致：未知 ≠ 已对齐，避免误判为已匹配。
            vo.setVersionMatch(expected.isEmpty()
                    || (!actualVersion.isEmpty() && expected.equalsIgnoreCase(actualVersion)));
            if (play != null) {
                vo.setEndUnconfirmed(play.hasUnconfirmedEnd(c.getId()));
                vo.setBusy(play.isBusy(c.getId()));
                if (play.isUpdating(c.getId())) {
                    vo.setUpdateState("updating");
                }
                String updErr = play.updateErrorOf(c.getId());
                if (!updErr.isEmpty()) {
                    vo.setUpdateState("error");
                    vo.setUpdateError(updErr);
                }
                com.github.cocosoys.mc.webgame.web.cloud.CloudPlayService.UpdateProgress progress =
                        play.progressOf(c.getId());
                if (progress != null) {
                    vo.setUpdatePhase(progress.state);
                    vo.setUpdatePercent(progress.percent);
                    vo.setUpdateBytes(progress.bytes);
                    vo.setUpdateTotal(progress.total);
                    vo.setUpdateSpeedBps(progress.speedBps);
                    vo.setUpdateEtaSec(progress.etaSec);
                    vo.setUpdateUrlHost(progress.urlHost);
                    vo.setUpdateStartedAt(progress.startedAt);
                    vo.setUpdateFinishedAt(progress.finishedAt);
                }
            }
            rows.add(vo);
        }
        return rows;
    }

    private CloudClientVo findVo(String id) {
        for (CloudClientVo vo : toVos()) {
            if (vo.getId().equals(id)) {
                return vo;
            }
        }
        return null;
    }

    private boolean isServableQuiet(String id) {
        CloudClient c = id == null ? null : clients.get(id);
        return c != null && isServable(c);
    }

    /**
     * 是否可作为玩家入口：启用 + 入口存在 + 运行态未判离线/密钥被拒。
     *
     * <p>{@code unknown} 视为可用：新登记设备尚未探测过，不能一配置就被踢出默认。</p>
     */
    private boolean isServable(CloudClient c) {
        if (c == null || !c.isEnabled() || c.isMissing()) {
            return false;
        }
        String status = c.getStatus();
        return !CloudClient.STATUS_OFFLINE.equals(status)
                && !CloudClient.STATUS_UNAUTHORIZED.equals(status)
                && !CloudClient.STATUS_DEGRADED.equals(status);
    }

    /** URL → url；其余 → local。 */
    private String deriveSource(CloudClient c) {
        return CloudClient.isUrl(c.getPath()) ? CloudClient.SOURCE_URL : CloudClient.SOURCE_LOCAL;
    }

    private boolean entryExists(CloudClient c) {
        return CloudClient.isUrl(c.getPath()) || resolveClientFile(c) != null;
    }

    private void applyBody(CloudClient c, Map<String, Object> body) {
        if (body == null) {
            return;
        }
        if (body.containsKey("pool")) {
            String raw = str(body.get("pool")).trim();
            c.setPool(raw.isEmpty() ? "" : CloudClientPages.normalizeAlias(raw));
        }
        if (body.containsKey("adminScope")) {
            c.setAdminScope(normalizeScopeValue(str(body.get("adminScope"))));
        }
        String name = str(body.get("name")).trim();
        c.setName(name);
        Boolean enabled = toBool(body.get("enabled"));
        if (enabled != null) {
            c.setEnabled(enabled);
        }
        // 设备地址与协议允许管理员手填（客户端上报时也会覆盖成自报值）
        String ip = str(body.get("ip")).trim();
        if (!ip.isEmpty()) {
            c.setIp(ip);
        }
        int port = toInt(body.get("port"), -1);
        if (port > 0 && port <= 65535) {
            c.setPort(port);
        }
        Boolean tls = toBool(body.get("tls"));
        if (tls != null) {
            c.setTls(tls);
        }
        // 期望客户端包：ERP 新增/编辑可以直接绑定制品库，避免创建后再手工下发。
        if (body.containsKey("packageId")) {
            c.setPackageId(str(body.get("packageId")).trim());
        }
        // 设备证书 PEM：正常由 cloud-stream 上报自动写入；这里允许管理员在新增/迁移时
        // 先粘贴证书，服务端仍会按 PEM 实算指纹并校验上报的 SHA-256。
        if (body.containsKey("tlsCertPem")) {
            String pem = str(body.get("tlsCertPem")).trim();
            if (pem.isEmpty()) {
                clearTlsCert(c);
            } else {
                applyTlsCert(c, pem, str(body.get("tlsCertSha256")));
            }
        }
        // 入口地址不再落盘，完全由 ip/port/tls 拼出
        c.setPath(c.pageUrl());
    }

    /**
     * 校验别名输入：规范化 → 拒非法/保留字/被别的客户端占用 → 去重。
     *
     * @param out 校验通过后的规范形（直接写进条目）
     * @return 错误文本；null 表示通过
     */
    private String validateAliases(Object raw, String selfId, List<String> out) {
        List<String> list = new ArrayList<>();
        if (raw instanceof List) {
            for (Object o : (List<?>) raw) {
                if (o != null) {
                    list.add(String.valueOf(o));
                }
            }
        } else if (raw != null) {
            // 兼容 ERP 用逗号分隔的单字符串
            for (String part : String.valueOf(raw).split("[,，\\s]+")) {
                if (!part.trim().isEmpty()) {
                    list.add(part.trim());
                }
            }
        }
        for (String a : list) {
            String n = CloudClientPages.normalizeAlias(a);
            if (n.isEmpty()) {
                return "别名「" + a + "」不合法：1–24 个字符，不能含 / ? # % \\ 或空格";
            }
            if (CloudClientPages.isReservedAlias(n)) {
                return "别名「" + n + "」是系统保留字（session/live/play/pool 等），请换一个";
            }
            if (out.contains(n)) {
                continue;
            }
            for (CloudClient c : clients.values()) {
                if (c.getId().equals(selfId)) {
                    continue;
                }
                for (String other : c.getAliases()) {
                    if (n.equals(CloudClientPages.normalizeAlias(other))) {
                        return "别名「" + n + "」已被客户端 " + c.getId()
                                + "（" + c.getName() + "）占用，请换一个";
                    }
                }
            }
            out.add(n);
        }
        return null;
    }

    /** 包引用校验：空 = 允许“不自动更新”；非空必须是可用的云游戏客户端包。 */
    private String validatePackageReference(String packageId) {
        String id = packageId == null ? "" : packageId.trim();
        if (id.isEmpty()) {
            return null;
        }
        if (packageService == null) {
            return "客户端包服务未就绪，无法绑定 package_id=" + id;
        }
        com.github.cocosoys.mc.webgame.spring.entity.ClientPackage pkg = packageService.find(id);
        if (pkg == null) {
            return "客户端包不存在：" + id;
        }
        if (!pkg.isCloud()) {
            return "制品 " + id + " 不是云游戏客户端包";
        }
        if (!pkg.isEnabled()) {
            return "客户端包 " + id + " 已停用，不能绑定";
        }
        return null;
    }

    /** 池名校验（与别名同一套规范化规则，但不占用 /cloud/<名字> 的命名空间）。 */
    private String validatePool(Object raw) {
        if (raw == null) {
            return null;
        }
        String s = str(raw).trim();
        if (s.isEmpty()) {
            return null;
        }
        if (CloudClientPages.normalizeAlias(s).isEmpty()) {
            return "池名「" + s + "」不合法：1–24 个字符，不能含 / ? # % \\ 或空格";
        }
        return null;
    }

    private int maxOrder() {
        int max = -1;
        for (CloudClient c : clients.values()) {
            if (c.getOrder() > max) {
                max = c.getOrder();
            }
        }
        return max;
    }

    private String pickFallbackDefault() {
        return pickFallbackDefault(clients);
    }

    private static String pickFallbackDefault(Map<String, CloudClient> map) {
        CloudClient best = null;
        for (CloudClient c : map.values()) {
            if (!c.isEnabled() || c.isMissing()) {
                continue;
            }
            String status = c.getStatus();
            if (CloudClient.STATUS_OFFLINE.equals(status)
                    || CloudClient.STATUS_UNAUTHORIZED.equals(status)
                    || CloudClient.STATUS_DEGRADED.equals(status)) {
                continue;
            }
            if (best == null || c.getOrder() < best.getOrder()
                    || (c.getOrder() == best.getOrder() && ID_COMPARATOR.compare(c.getId(), best.getId()) < 0)) {
                best = c;
            }
        }
        return best == null ? "" : best.getId();
    }

    private static boolean isValidId(String id) {
        return id != null && id.matches("\\d{1,9}");
    }

    private static Boolean toBool(Object o) {
        if (o instanceof Boolean) {
            return (Boolean) o;
        }
        if (o != null) {
            String s = String.valueOf(o).trim();
            if ("true".equalsIgnoreCase(s)) {
                return Boolean.TRUE;
            }
            if ("false".equalsIgnoreCase(s)) {
                return Boolean.FALSE;
            }
        }
        return null;
    }

    private static int toInt(Object o, int fallback) {
        if (o instanceof Number) {
            return ((Number) o).intValue();
        }
        if (o != null) {
            try {
                return Integer.parseInt(String.valueOf(o).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
