package com.github.cocosoys.mc.webgame.spring.impl;

import com.github.cocosoys.mc.soyshttpovermc.util.AjaxResult;
import com.github.cocosoys.mc.soyshttpovermc.util.TableDataInfo;
import com.github.cocosoys.mc.webgame.WebGame;
import com.github.cocosoys.mc.webgame.data.WebGameDataStore;
import com.github.cocosoys.mc.webgame.spring.entity.CloudBinding;
import com.github.cocosoys.mc.webgame.spring.service.CloudBindingService;
import com.github.cocosoys.mc.webgame.spring.service.CloudClientService;
import com.github.cocosoys.mc.webgame.web.cloud.CloudControlClient;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Logger;

/**
 * 绑定台账实现。
 *
 * <p>三个原则，都是被 {@code binding.rs} 那边的行为倒逼出来的：</p>
 * <ol>
 *   <li><b>地址先归一化再比</b>：{@code http://1.2.3.4:8080/}、{@code HTTP://1.2.3.4:8080}、
 *       {@code http://1.2.3.4} 三种写法在云机侧只可能出来一种，但只要中间过一次手抄就会变；
 *       归一化后同一条记录不会裂成三条。</li>
 *   <li><b>冲突必须给非 2xx</b>：云机的绑定回调只看 HTTP 状态，200 就等于"口令已同步"。
 *       把冲突包成 200 会让云机以为自己绑上了，而实际下发全是 401。</li>
 *   <li><b>配置只存白名单</b>：{@code port}/{@code auth_token}/{@code dist} 这类自举项一旦
 *       被下发，云机下次启动就换了端口或换了上报地址 —— 那等于远程把机器弄丢。</li>
 * </ol>
 */
public class CloudBindingServiceImpl implements CloudBindingService {

    private static final Logger LOG = Logger.getLogger(CloudBindingServiceImpl.class.getName());

    /** 与 {@code crates/stream-server/src/binding.rs::PROFILE_KEYS} 逐项一致、同序。 */
    private static final String[] INT_KEYS = {
            "width", "height", "fps", "bitrate", "keyframe_secs", "repeat_every"
    };
    private static final String[] BOOL_KEYS = {"no_hdr"};
    private static final String[] STR_KEYS = {
            "video_codec", "encoder", "mode", "input_policy", "display", "taskbar", "mic_default_device"
    };
    /** 白名单全序（下发给云机的顺序，也是 ERP 表单的顺序）。 */
    static final String[] ALL_KEYS = {
            "width", "height", "fps", "bitrate", "keyframe_secs", "repeat_every",
            "video_codec", "encoder", "mode", "input_policy", "display", "taskbar",
            "no_hdr", "mic_default_device"
    };

    private final WebGame plugin;

    public CloudBindingServiceImpl(WebGame plugin) {
        this.plugin = plugin;
    }

    // ===== 云机侧 =====

    @Override
    public AjaxResult bind(Map<String, Object> body) {
        try {
            Map<String, Object> in = body == null ? new LinkedHashMap<>() : body;
            String address = normalizeAddress(str(in.get("address")));
            if (address.isEmpty()) {
                return AjaxResult.error(400, "bind 缺少可用的 address（需 http://host:port）");
            }
            String token = str(in.get("token")).trim();
            if (token.length() < 16) {
                // 口令由云机生成，长度是约定的 32；太短说明调用方不是 cloud-stream
                return AjaxResult.error(400, "bind 缺少有效的 token（>=16 字符）");
            }
            String machine = str(in.get("machine")).trim();
            String name = str(in.get("name")).trim();
            long since = num(in.get("since"));
            long now = epoch();

            List<CloudBinding> all = all();
            CloudBinding current = byAddress(all, address);
            boolean created = false;
            if (current == null) {
                current = new CloudBinding();
                current.setAddress(address);
                current.setMachine(machine);
                current.setToken(token);
                current.setServerName(name);
                current.setSince(since > 0 ? since : now);
                current.setRevision(1);
                current.setProfile("");
                current.setUpdatedAt(now);
                store().save(current);
                all.add(current);
                created = true;
            } else {
                // 冲突判据只看机器名：同一地址上换了机器，说明 A 还绑着、B 来抢
                if (!current.getMachine().isEmpty() && !machine.isEmpty()
                        && !current.getMachine().equals(machine)) {
                    LOG.warning("绑定冲突：地址 " + address + " 已属 " + current.getMachine()
                            + "，拒绝 " + machine);
                    return AjaxResult.error(409, "地址 " + address + " 已绑定到 " + current.getMachine()
                            + "，需先在那台机器解绑或在 ERP 强拆");
                }
                if (!machine.isEmpty()) {
                    current.setMachine(machine);
                }
                // 幂等重绑允许换口令：云机重装后本地状态没了，会带一把新的来
                current.setToken(token);
                if (!name.isEmpty()) {
                    current.setServerName(name);
                }
                if (current.getSince() <= 0) {
                    current.setSince(since > 0 ? since : now);
                }
                current.setUpdatedAt(now);
                store().save(current);
            }

            // 一台机器只留一条关系：地址变了（E2B 重建/端口换了）时收敛旧记录，
            // 否则台账上会长期挂着一台"已不存在"的机器，池选机还会选中它。
            if (!machine.isEmpty()) {
                for (CloudBinding other : new ArrayList<>(all)) {
                    if (other == current || address.equals(other.getAddress())) {
                        continue;
                    }
                    if (machine.equals(other.getMachine())) {
                        store().delete(CloudBinding.class, other.getId());
                        LOG.info("绑定收敛：机器 " + machine + " 换到 " + address
                                + "，已移除旧记录 " + other.getAddress());
                    }
                }
            }

            // 绑定即回写：这台云机的共享密钥在设备记录上也要是同一把。
            // 否则台账有口令、设备行 cloud_key 为空 → 探针 401 → ERP 显示"密钥不符"，
            // 管理员得再手工贴一次口令（走 applyKey）。回写失败不影响台账本身。
            syncKeyToDevice(address, token);

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("address", address);
            data.put("state", CloudBinding.STATE_BOUND);
            data.put("revision", current.getRevision());
            data.put("created", created);
            LOG.info("云机绑定：" + address + " <- " + (machine.isEmpty() ? "?" : machine)
                    + (created ? "（新建）" : "（更新）"));
            return AjaxResult.success(created ? "绑定已登记" : "绑定已更新", data);
        } catch (Throwable t) {
            LOG.warning("绑定失败：" + t);
            return AjaxResult.error("绑定失败：" + t.getMessage());
        }
    }

    /**
     * 把刚登记的口令回写进设备记录的 {@code cloud_key}（按 host:port 精确匹配）。
     *
     * <p>台账是口令的唯一真源，设备记录只是探针的读取副本；两处不同步时 ERP 会把一台
     * 已经连上的机器显示成"密钥不符"。匹配不上（设备还没录入 ERP）只记日志，不拦绑定。</p>
     */
    private void syncKeyToDevice(String address, String token) {
        try {
            CloudClientService clients = plugin.getCloudClientService();
            if (clients == null) {
                LOG.info("绑定口令暂未回写：云客户端服务尚未就绪（" + address + "）");
                return;
            }
            String endpoint = endpointOf(address);
            if (endpoint.isEmpty()) {
                return;
            }
            int matched = clients.applyBindingToken(endpoint, token);
            if (matched <= 0) {
                LOG.info("绑定口令未回写：ERP 里还没有地址为 " + endpoint + " 的设备记录（台账已登记）");
            }
        } catch (Throwable t) {
            LOG.warning("绑定口令回写设备记录失败（台账不受影响）：" + t);
        }
    }

    @Override
    public AjaxResult unbind(Map<String, Object> body) {
        try {
            Map<String, Object> in = body == null ? new LinkedHashMap<>() : body;
            String address = normalizeAddress(str(in.get("address")));
            if (address.isEmpty()) {
                return AjaxResult.error(400, "unbind 缺少可用的 address");
            }
            String machine = str(in.get("machine")).trim();
            CloudBinding current = byAddress(all(), address);
            if (current == null) {
                // 幂等：已经没了就是解绑成功，别让云机因为一次重试卡在 sync_error 上
                return AjaxResult.success("该地址未绑定", null);
            }
            if (!current.getMachine().isEmpty() && !machine.isEmpty()
                    && !current.getMachine().equals(machine)) {
                return AjaxResult.error(409, "地址 " + address + " 属于 " + current.getMachine()
                        + "，拒绝 " + machine + " 的解约通知");
            }
            store().delete(CloudBinding.class, current.getId());
            LOG.info("云机解绑：" + address + "（机器 " + current.getMachine() + "）");
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("address", address);
            data.put("state", CloudBinding.STATE_UNBOUND);
            return AjaxResult.success("已解绑", data);
        } catch (Throwable t) {
            return AjaxResult.error("解绑失败：" + t.getMessage());
        }
    }

    @Override
    public AjaxResult profile(String address, String cloudKey) {
        try {
            String addr = normalizeAddress(address);
            if (addr.isEmpty()) {
                return AjaxResult.error(400, "profile 缺少可用的 address");
            }
            CloudBinding current = byAddress(all(), addr);
            if (current == null) {
                return AjaxResult.error(404, "地址 " + addr + " 尚未绑定");
            }
            String key = cloudKey == null ? "" : cloudKey.trim();
            if (current.getToken().isEmpty() || !current.getToken().equals(key)) {
                return AjaxResult.error(401, "口令不匹配");
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("address", addr);
            data.put("state", CloudBinding.STATE_BOUND);
            data.put("revision", current.getRevision());
            data.put("config", parseProfile(current.getProfile()));
            return AjaxResult.success("ok", data);
        } catch (Throwable t) {
            return AjaxResult.error("下发失败：" + t.getMessage());
        }
    }

    /**
     * 控制通道的 scheme 兜底。
     *
     * <p>台账里的地址是云机自己报上来的（{@code binding.rs} 只接受 http://），但云机实际
     * 监听的端口可能是 https（tls 设备）。"明文打到 TLS 端口"只会得到 TCP RST / Connection reset，
     * 所以原 scheme 失败后立刻换另一个 scheme 再试一次，而不是让运维去猜。
     */
    private CloudControlClient.Result controlEitherScheme(
            String address, String path, String body, String key) throws Exception {
        String first = address == null ? "" : address.trim();
        CloudControlClient.Result r = CloudControlClient.control(
                first, path, body, key,
                trustAllCerts(), trustStorePath(), trustStorePassword(), trustStoreType());
        if (r.ok) {
            return r;
        }
        // 已经拿到 HTTP 响应（例如 409 AlreadyBound）说明网络是通的，换 scheme 只会把
        // 真实原因盖成 "Unexpected end of file"，让运维看不到"这台云机已经被别的服绑了"。
        String err = r.error == null ? "" : r.error;
        if (err.contains("HTTP 4") || err.contains("HTTP 5")) {
            return r;
        }
        String alt = null;
        if (first.startsWith("http://")) {
            alt = "https://" + first.substring("http://".length());
        } else if (first.startsWith("https://")) {
            alt = "http://" + first.substring("https://".length());
        }
        if (alt == null) {
            return r;
        }
        LOG.info("控制通道按 " + first + " 失败（" + r.error + "），改用 " + alt + " 重试");
        return CloudControlClient.control(
                alt, path, body, key,
                trustAllCerts(), trustStorePath(), trustStorePassword(), trustStoreType());
    }

    // ===== ERP 管理面 =====

    @Override
    public AjaxResult requestBind(String address) {
        try {
            String target = normalizeAddress(address);
            if (target.isEmpty()) {
                return AjaxResult.error(400, "云机地址不合法（形如 http://host:port）：" + address);
            }
            // 游戏服自己报给云机的地址：优先 tunnel.public-base，留空回退 server-ip。
            // 云机侧 binding.rs 的 normalize 只收 http://（明文是刻意选择：口令会走这条
            // 通道回来的反方向，https 静默降级比报错更糟），所以这里提前拦一次，
            // 让运维看到"为什么 ERP 里填完没反应"，而不是去翻云机日志。
            String server;
            try {
                server = plugin.getWebGameConfig()
                        .getPublicOrigin(plugin.getServer().getPort());
            } catch (Throwable t) {
                return AjaxResult.error("读取对外地址失败：" + t.getMessage());
            }
            if (server == null || server.trim().isEmpty()) {
                return AjaxResult.error("本服对外地址为空，无法完成绑定");
            }
            if (!server.startsWith("http://")) {
                return AjaxResult.error(
                        "本服对外地址是 " + server + "，而云机的绑定只接受 http://："
                                + "请把 tunnel.public-base 配成 http 地址（或直接填内网 ip:port）后重试");
            }
            String body = "{\"server\":\"" + jsonEscape(server) + "\",\"name\":\""
                    + jsonEscape(serverName()) + "\"}";
            CloudControlClient.Result r = controlEitherScheme(target, "binding/request", body, "");
            if (!r.ok) {
                LOG.warning("绑定请求未送达 " + target + "：" + r.error);
                return AjaxResult.error("云机未接受绑定：" + r.error);
            }
            LOG.info("已向云机发起绑定：" + target + " -> " + server);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("address", target);
            data.put("server", server);
            // 台账由云机的回调写入；这里只是把"请求已送达"和"等回调"分开说清楚。
            return AjaxResult.success("云机已接受绑定，口令同步后会出现在台账里", data);
        } catch (Throwable t) {
            return AjaxResult.error("发起绑定失败：" + t.getMessage());
        }
    }

    @Override
    public AjaxResult release(String id) {
        try {
            if (id == null || id.trim().isEmpty()) {
                return AjaxResult.error(400, "缺少 id");
            }
            Long key;
            try {
                key = Long.valueOf(id.trim());
            } catch (NumberFormatException e) {
                return AjaxResult.error(400, "id 不是数字：" + id);
            }
            CloudBinding target = null;
            for (CloudBinding b : all()) {
                if (key.equals(b.getId())) {
                    target = b;
                    break;
                }
            }
            if (target == null) {
                return AjaxResult.error(404, "绑定记录不存在：" + id);
            }
            // 解约走推：顺序是"先通知云机，再删记录"，理由见接口注释。
            CloudControlClient.Result r = controlEitherScheme(
                    target.getAddress(), "binding/unbind", "{}", target.getToken());
            if (!r.ok) {
                LOG.warning("解约通知未送达 " + target.getAddress() + "：" + r.error);
                return AjaxResult.error(
                        "解约通知未送达云机（台账已保留，可重试）：" + r.error);
            }
            store().delete(CloudBinding.class, target.getId());
            LOG.info("已解约并删除台账：" + target.getAddress());
            return AjaxResult.success("已解约，云机侧已恢复未绑定", null);
        } catch (Throwable t) {
            return AjaxResult.error("解约失败：" + t.getMessage());
        }
    }

    @Override
    public AjaxResult list() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (CloudBinding b : all()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", b.getId());
            row.put("address", b.getAddress());
            row.put("machine", b.getMachine());
            row.put("serverName", b.getServerName());
            row.put("tokenMask", mask(b.getToken()));
            row.put("since", b.getSince());
            row.put("revision", b.getRevision());
            row.put("updatedAt", b.getUpdatedAt());
            row.put("profile", parseProfile(b.getProfile()));
            row.put("state", CloudBinding.STATE_BOUND);
            rows.add(row);
        }
        return TableDataInfo.success(rows, rows.size());
    }

    @Override
    @SuppressWarnings("unchecked")
    public AjaxResult saveProfile(Map<String, Object> body) {
        try {
            Map<String, Object> in = body == null ? new LinkedHashMap<>() : body;
            String idText = str(in.get("id")).trim();
            if (idText.isEmpty()) {
                return AjaxResult.error(400, "缺少 id");
            }
            Long id;
            try {
                id = Long.valueOf(idText);
            } catch (NumberFormatException e) {
                return AjaxResult.error(400, "id 不是数字：" + idText);
            }
            CloudBinding target = null;
            for (CloudBinding b : all()) {
                if (id.equals(b.getId())) {
                    target = b;
                    break;
                }
            }
            if (target == null) {
                return AjaxResult.error(404, "绑定记录不存在：" + idText);
            }
            Object configObj = in.get("config");
            Map<String, Object> config = configObj instanceof Map
                    ? (Map<String, Object>) configObj : new LinkedHashMap<String, Object>();
            target.setProfile(serializeProfile(config));
            target.setRevision(target.getRevision() + 1);
            target.setUpdatedAt(epoch());
            store().save(target);
            LOG.info("绑定配置已更新：" + target.getAddress() + " rev=" + target.getRevision());
            // 保存之后立刻推一次 `binding/bind`：云机不轮询，它只在"被推"或
            // "重新绑定"时拉配置。少了这一步，界面写的"云机下次拉取生效"就
            // 永远不会到来 —— 端到端跑的时候正是卡在这里（台账 revision 涨了，
            // 云机那份 stream-config.toml 一动没动）。
            String note = "配置已保存（云机下次拉取生效）";
            try {
                String server = plugin.getWebGameConfig().getPublicOrigin(plugin.getServer().getPort());
                if (server != null && server.startsWith("http://")) {
                    String pushBody = "{\"server\":\"" + jsonEscape(server) + "\",\"name\":\""
                            + jsonEscape(serverName()) + "\"}";
                    CloudControlClient.Result pushed = CloudControlClient.control(
                            target.getAddress(), "binding/bind", pushBody, "",
                            trustAllCerts(), trustStorePath(), trustStorePassword(), trustStoreType());
                    note = pushed.ok
                            ? "配置已下发云机，重启云机后生效"
                            : "配置已保存；推送云机失败（" + pushed.error + "），云机重建绑定时再拉";
                } else {
                    note = "配置已保存；本服对外地址不是 http://，无法主动推送云机";
                }
            } catch (Throwable pushError) {
                LOG.warning("配置推送云机失败：" + target.getAddress() + " -> " + pushError.getMessage());
                note = "配置已保存；推送云机失败（" + pushError.getMessage() + "）";
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("revision", target.getRevision());
            return AjaxResult.success(note, data);
        } catch (Throwable t) {
            return AjaxResult.error("保存失败：" + t.getMessage());
        }
    }

    @Override
    public AjaxResult remove(String id) {
        try {
            if (id == null || id.trim().isEmpty()) {
                return AjaxResult.error(400, "缺少 id");
            }
            Long key;
            try {
                key = Long.valueOf(id.trim());
            } catch (NumberFormatException e) {
                return AjaxResult.error(400, "id 不是数字：" + id);
            }
            CloudBinding target = null;
            for (CloudBinding b : all()) {
                if (key.equals(b.getId())) {
                    target = b;
                    break;
                }
            }
            if (target == null) {
                return AjaxResult.error(404, "绑定记录不存在：" + id);
            }
            store().delete(CloudBinding.class, target.getId());
            LOG.info("管理员强拆绑定：" + target.getAddress());
            return AjaxResult.success("已移除该绑定", null);
        } catch (Throwable t) {
            return AjaxResult.error("移除失败：" + t.getMessage());
        }
    }

    // ===== 内部 =====

    /** 与健康探针、重启共用同一套 TLS 策略：默认 trust-all=true（云机自签证书 SAN 不含内网 IP）。 */
    private boolean trustAllCerts() {
        try {
            return plugin.getConfig().getBoolean("cloud.probe.trust-all", true);
        } catch (Throwable t) {
            return true;
        }
    }

    private String trustStorePath() {
        try {
            String raw = plugin.getConfig().getString("cloud.probe.trust-store", "");
            if (raw == null || raw.trim().isEmpty()) {
                return "";
            }
            java.io.File f = new java.io.File(raw.trim());
            if (!f.isAbsolute()) {
                java.io.File serverRoot = plugin.getDataFolder().getParentFile().getParentFile();
                f = new java.io.File(serverRoot, raw.trim());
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

    /** 报给云机的服务器名：只用于日志与台账的 {@code serverName}，不参与路由。 */
    private String serverName() {
        try {
            String name = plugin.getServer().getName();
            if (name != null && !name.trim().isEmpty()) {
                return name.trim();
            }
        } catch (Throwable ignored) {
            // 服务端还没起来时 getName 可能抛，名字不是关键路径。
        }
        return "WebGame";
    }

    /**
     * 最小 JSON 字符串转义。
     *
     * <p>这个项目没有 JSON 序列化依赖（台账也是 {@code key=value} 行），所以这里
     * 只做"必须做"的那几个字符。地址与服务器名都是运维填的短字符串，不会出现
     * 需要 unicode 转义的场景；真出现了，云机侧会当作非法地址拒掉，不会静默绑定错误目标。</p>
     */
    private static String jsonEscape(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length() + 8);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '\\': sb.append("\\\\"); break;
                case '"': sb.append("\\\""); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        // "\\" + "u%04x"：源码里直接写反斜杠+u 会被 javac 当成
                        // unicode 转义（它在词法分析前就展开），编译期直接报错。
                        sb.append(String.format("\\" + "u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    private WebGameDataStore store() {
        return plugin.getDataStore();
    }

    /**
     * 台账全量（供 ERP 列表把绑定归属 join 到设备行）。
     * 只读、无副作用，所以对外公开；写操作仍然只走接口里的 bind/unbind/release。
     */
    public List<CloudBinding> all() {
        // 台账文件可能还没被创建（插件刚升级上来）：读失败按"空台账"处理，
        // 否则第一次 bind 会 500，而运维根本看不出是文件缺失还是逻辑错。
        try {
            List<CloudBinding> rows = store().select(CloudBinding.class);
            return rows == null ? new ArrayList<CloudBinding>() : rows;
        } catch (Throwable t) {
            LOG.warning("读取绑定台账失败（按空处理）：" + t.getMessage());
            return new ArrayList<>();
        }
    }

    /**
     * 绑定关系的比较键：主机:端口（含默认端口归一化），不比较 scheme。
     *
     * <p>设备记录里存的是裸 {@code host:port}（scheme 由 tls 标志决定），台账里存的是
     * 云机回调的完整 URL（一律 http://）。两者只有在"主机:端口"这一层是同一个东西，
     * 按 scheme 严比会让 tls 设备永远匹配不上。
     */
    public static String endpointOf(String raw) {
        if (raw == null) {
            return "";
        }
        String v = raw.trim();
        if (v.isEmpty()) {
            return "";
        }
        String withScheme = v.indexOf("://") > 0 ? v : "http://" + v;
        String n = normalizeAddress(withScheme);
        if (n.isEmpty()) {
            return "";
        }
        return n.substring(n.indexOf("://") + 3);
    }

    private static CloudBinding byAddress(List<CloudBinding> rows, String address) {
        for (CloudBinding b : rows) {
            if (b != null && address.equals(b.getAddress())) {
                return b;
            }
        }
        return null;
    }

    /** 地址归一化：小写 scheme、去尾斜杠、补默认端口；不合法返回空串。 */
    static String normalizeAddress(String raw) {
        if (raw == null) {
            return "";
        }
        String v = raw.trim();
        while (v.endsWith("/")) {
            v = v.substring(0, v.length() - 1);
        }
        int sep = v.indexOf("://");
        if (sep <= 0) {
            return "";
        }
        String scheme = v.substring(0, sep).toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return "";
        }
        String rest = v.substring(sep + 3);
        int slash = rest.indexOf('/');
        String authority = slash < 0 ? rest : rest.substring(0, slash);
        if (authority.isEmpty()) {
            return "";
        }
        for (int i = 0; i < authority.length(); i++) {
            if (Character.isWhitespace(authority.charAt(i))) {
                return "";
            }
        }
        int bracket = authority.indexOf(']');
        int colon = authority.lastIndexOf(':');
        boolean hasPort = colon > (authority.startsWith("[") ? bracket : -1);
        if (!hasPort) {
            authority = authority + ("https".equals(scheme) ? ":443" : ":80");
        }
        return scheme + "://" + authority;
    }

    private static Map<String, Object> parseProfile(String text) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        for (String line : text.split("\n")) {
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = line.substring(0, eq).trim();
            String value = line.substring(eq + 1).trim();
            if (!isKey(key)) {
                continue;
            }
            out.put(key, coerce(key, value));
        }
        // 按白名单顺序重排，保证云机侧看到的键序稳定
        Map<String, Object> ordered = new LinkedHashMap<>();
        for (String key : ALL_KEYS) {
            if (out.containsKey(key)) {
                ordered.put(key, out.get(key));
            }
        }
        return ordered;
    }

    private static String serializeProfile(Map<String, Object> config) {
        StringBuilder sb = new StringBuilder();
        for (String key : ALL_KEYS) {
            if (!config.containsKey(key)) {
                continue;
            }
            Object value = config.get(key);
            if (value == null) {
                continue;
            }
            String text = String.valueOf(value).trim();
            if (text.isEmpty()) {
                continue;
            }
            if (isIntKey(key) && !text.matches("-?\\d+")) {
                continue; // 非数字的宽度/帧率下发下去只会让云机启动失败
            }
            if (isBoolKey(key) && !"true".equalsIgnoreCase(text) && !"false".equalsIgnoreCase(text)) {
                continue;
            }
            if (text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(key).append('=').append(text);
        }
        return sb.toString();
    }

    private static Object coerce(String key, String value) {
        try {
            if (isIntKey(key)) {
                return Long.valueOf(value);
            }
            if (isBoolKey(key)) {
                return Boolean.valueOf(value);
            }
        } catch (NumberFormatException ignored) {
            // 坏值按字符串原样回给云机，让它在自己那边报错，而不是这里静默吞掉
        }
        return value;
    }

    private static boolean isKey(String key) {
        for (String k : ALL_KEYS) {
            if (k.equals(key)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isIntKey(String key) {
        for (String k : INT_KEYS) {
            if (k.equals(key)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBoolKey(String key) {
        for (String k : BOOL_KEYS) {
            if (k.equals(key)) {
                return true;
            }
        }
        return false;
    }

    private static String mask(String token) {
        if (token == null || token.isEmpty()) {
            return "";
        }
        if (token.length() <= 4) {
            return "****";
        }
        return "****" + token.substring(token.length() - 4);
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private static long num(Object v) {
        if (v instanceof Number) {
            return ((Number) v).longValue();
        }
        try {
            return Long.parseLong(str(v).trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static long epoch() {
        return System.currentTimeMillis() / 1000L;
    }
}
