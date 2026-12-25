package com.github.cocosoys.mc.webgame.spring.impl;

import com.github.cocosoys.mc.soyshttpovermc.util.AjaxResult;
import com.github.cocosoys.mc.webgame.WebGame;
import com.github.cocosoys.mc.webgame.cloud.ControlTransport;
import com.github.cocosoys.mc.webgame.cloud.DeviceEndpoint;
import com.github.cocosoys.mc.webgame.cloud.HttpControlTransport;
import com.github.cocosoys.mc.webgame.cloud.Json;
import com.github.cocosoys.mc.webgame.data.WebGameDataStore;
import com.github.cocosoys.mc.webgame.spring.entity.ClientPackage;
import com.github.cocosoys.mc.webgame.spring.entity.CloudClient;
import com.github.cocosoys.mc.webgame.spring.entity.CloudRuntimeProfile;
import com.github.cocosoys.mc.webgame.spring.service.ClientPackageService;
import com.github.cocosoys.mc.webgame.spring.service.CloudRuntimeService;

import java.io.File;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 云游戏运行参数实现（服务端权威）。
 *
 * <p>整表缓存、写后刷（与 {@link CloudDisplayServiceImpl} 同一模式）；
 * 会话启动时把扁平 JSON 片段随 prepare 下发，reconfigure 时随 /session/reconfigure 下发。</p>
 */
public class CloudRuntimeServiceImpl implements CloudRuntimeService {

    private static final Logger LOG = Logger.getLogger(CloudRuntimeServiceImpl.class.getName());
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Pattern LEADING_VER = Pattern.compile("^\\s*(\\d+)(?:\\.(\\d+))?");

    private final WebGame plugin;
    private final Map<String, CloudRuntimeProfile> byScope = new ConcurrentHashMap<>();
    private final ControlTransport transport = new HttpControlTransport();

    public CloudRuntimeServiceImpl(WebGame plugin) {
        this.plugin = plugin;
        reload();
    }

    private WebGameDataStore store() {
        return plugin.getDataStore();
    }

    public void reload() {
        byScope.clear();
        try {
            List<CloudRuntimeProfile> rows = store().select(CloudRuntimeProfile.class);
            if (rows != null) {
                for (CloudRuntimeProfile row : rows) {
                    if (row != null) {
                        byScope.put(row.getScope(), row);
                    }
                }
            }
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "读取云游戏运行参数失败（按出厂默认处理）", t);
        }
    }

    @Override
    public CloudRuntimeProfile resolve(String clientId) {
        String scope = clientId == null ? "" : clientId.trim();
        if (!scope.isEmpty()) {
            CloudRuntimeProfile own = byScope.get(scope);
            if (own != null) {
                return own.copy();
            }
        }
        CloudRuntimeProfile global = byScope.get(CloudRuntimeProfile.SCOPE_GLOBAL);
        return global == null ? CloudRuntimeProfile.defaults() : global.copy();
    }

    @Override
    public List<CloudRuntimeProfile> list() {
        List<CloudRuntimeProfile> out = new ArrayList<>();
        CloudRuntimeProfile global = byScope.get(CloudRuntimeProfile.SCOPE_GLOBAL);
        out.add(global == null ? CloudRuntimeProfile.defaults() : global.copy());
        List<String> keys = new ArrayList<>(byScope.keySet());
        keys.sort(String::compareTo);
        for (String k : keys) {
            if (!CloudRuntimeProfile.SCOPE_GLOBAL.equals(k)) {
                out.add(byScope.get(k).copy());
            }
        }
        return out;
    }

    @Override
    public Map<String, Object> resolveView(String clientId) {
        String cid = clientId == null ? "" : clientId.trim();
        boolean hasOverride = !cid.isEmpty() && byScope.containsKey(cid);
        CloudRuntimeProfile effective = resolve(cid);
        CloudRuntimeProfile global = byScope.get(CloudRuntimeProfile.SCOPE_GLOBAL);
        if (global == null) {
            global = CloudRuntimeProfile.defaults();
        }
        CloudClient c = findClient(cid);
        String mcVersion = mcVersionOf(c);
        String gameTarget = gameTarget();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("profile", effective);
        data.put("global", global.copy());
        data.put("hasOverride", hasOverride);
        data.put("clientId", cid);
        data.put("clientVersion", mcVersion);
        data.put("gameTarget", gameTarget);
        data.put("recommendedJavaMajor", recommendJavaMajor(mcVersion));
        data.put("recommendedGameArgs", String.join("\n", defaultGameArgs(mcVersion, gameTarget)));
        data.put("effectiveJavaMajor", effective.getJavaMajor() > 0
                ? effective.getJavaMajor() : recommendJavaMajor(mcVersion));
        return data;
    }

    @Override
    public AjaxResult save(String clientId, Map<String, Object> body, boolean restart) {
        String key = clientId == null || clientId.trim().isEmpty()
                ? CloudRuntimeProfile.SCOPE_GLOBAL : clientId.trim();
        if (restart && CloudRuntimeProfile.SCOPE_GLOBAL.equals(key)) {
            return AjaxResult.error("全局默认参数不支持直接重启全部云机；请在具体云机上点「保存并重启当前会话」");
        }
        try {
            if (body != null && body.containsKey("javaMajor")) {
                int jm = toInt(body.get("javaMajor"), 0);
                if (jm != 0 && (jm < 5 || jm > 100)) {
                    return AjaxResult.error("Java 主版本号请填 0（按客户端版本自动推荐）或 5~100 之间的整数（如 8 / 17 / 21 / 25）");
                }
            }
            CloudRuntimeProfile row = byScope.get(key);
            if (row == null) {
                row = resolve(CloudRuntimeProfile.SCOPE_GLOBAL);
                row.setId(null);
                row.setScope(key);
            }
            applyBody(row, body);
            row.setUpdatedAt(LocalDateTime.now().format(TIME_FMT));
            store().save(row);
            reload();
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "保存云游戏运行参数失败", t);
            return AjaxResult.error("保存运行参数失败：" + t.getMessage());
        }

        String scopeLabel = CloudRuntimeProfile.SCOPE_GLOBAL.equals(key) ? "全局运行参数" : ("云机 " + key + " 的运行参数");
        if (!restart) {
            return AjaxResult.success("已保存" + scopeLabel + "（下次会话生效）", null);
        }
        if (plugin.getCloudPlayService() == null) {
            return AjaxResult.success("已保存" + scopeLabel + "，但会话服务尚未就绪，下次会话生效", null);
        }
        AjaxResult rr = plugin.getCloudPlayService().reconfigureActiveSession(key);
        if (rr != null && rr.getCode() == 200) {
            return AjaxResult.success("已保存" + scopeLabel + "，并已向当前运行中的会话下发重启指令（玩家端正在重启客户端）",
                    rr.getData());
        }
        String msg = rr == null || rr.getMsg() == null ? "未知原因" : rr.getMsg();
        if (msg.contains("当前云机没有运行中的会话") || msg.contains("no_session")) {
            return AjaxResult.success("已保存" + scopeLabel + "；当前没有运行中的会话，新参数将在下次会话生效", null);
        }
        return AjaxResult.error("运行参数已保存，但重启当前会话未完成：" + msg);
    }

    @Override
    public AjaxResult reset(String clientId) {
        String key = clientId == null ? "" : clientId.trim();
        if (key.isEmpty() || CloudRuntimeProfile.SCOPE_GLOBAL.equals(key)) {
            return AjaxResult.error("全局默认不能删除，只能修改");
        }
        try {
            CloudRuntimeProfile row = byScope.get(key);
            if (row == null) {
                return AjaxResult.success("这台云机本来就没有单独运行参数，继续使用全局默认", null);
            }
            if (row.getId() != null) {
                store().delete(CloudRuntimeProfile.class, row.getId());
            }
            reload();
            return AjaxResult.success("已删除云机 " + key + " 的单独运行参数，回落到全局默认", null);
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "删除云游戏运行参数失败", t);
            return AjaxResult.error("删除失败：" + t.getMessage());
        }
    }

    private void applyBody(CloudRuntimeProfile row, Map<String, Object> body) {
        if (body == null) {
            return;
        }
        if (body.containsKey("javaMajor")) {
            row.setJavaMajor(toInt(body.get("javaMajor"), 0));
        }
        if (body.containsKey("heapMb")) {
            row.setHeapMb(toInt(body.get("heapMb"), 2048));
        }
        if (body.containsKey("jvmArgs")) {
            row.setJvmArgs(str(body.get("jvmArgs")));
        }
        if (body.containsKey("gameArgs")) {
            row.setGameArgs(str(body.get("gameArgs")));
        }
        if (body.containsKey("optRenderDistance")) {
            row.setOptRenderDistance(toInt(body.get("optRenderDistance"), 8));
        }
        if (body.containsKey("optFancyGraphics")) {
            row.setOptFancyGraphics(toBool(body.get("optFancyGraphics"), true));
        }
        if (body.containsKey("optEnableVsync")) {
            row.setOptEnableVsync(toBool(body.get("optEnableVsync"), false));
        }
        if (body.containsKey("optPauseOnLostFocus")) {
            row.setOptPauseOnLostFocus(toBool(body.get("optPauseOnLostFocus"), false));
        }
        if (body.containsKey("optOnboardAccessibility")) {
            row.setOptOnboardAccessibility(toBool(body.get("optOnboardAccessibility"), false));
        }
        if (body.containsKey("optionsExtra")) {
            row.setOptionsExtra(str(body.get("optionsExtra")));
        }
        if (body.containsKey("stopTimeoutSec")) {
            row.setStopTimeoutSec(toInt(body.get("stopTimeoutSec"), 15));
        }
        if (body.containsKey("restartMax")) {
            row.setRestartMax(toInt(body.get("restartMax"), 0));
        }
        if (body.containsKey("restartBackoffSec")) {
            row.setRestartBackoffSec(toInt(body.get("restartBackoffSec"), 5));
        }
        if (body.containsKey("verifyClasses")) {
            row.setVerifyClasses(toBool(body.get("verifyClasses"), true));
        }
        if (body.containsKey("extractNatives")) {
            row.setExtractNatives(toBool(body.get("extractNatives"), true));
        }
        if (body.containsKey("mainClass")) {
            row.setMainClass(str(body.get("mainClass")));
        }
        if (body.containsKey("tweakClass")) {
            row.setTweakClass(str(body.get("tweakClass")));
        }
    }

    @Override
    public String prepareJson(String clientId, String mcVersion, String gameTarget) {
        CloudRuntimeProfile p = resolve(clientId);
        int javaMajor = p.getJavaMajor() > 0 ? p.getJavaMajor() : recommendJavaMajor(mcVersion);
        if (javaMajor <= 0) {
            javaMajor = 8;
        }

        List<String> jvm = new ArrayList<>();
        // 1.16 <= ver < 1.20 离线社交服务绕过默认参数放前面；管理员后写的 -D 同名参数在 JVM 中覆盖前面的默认值。
        if (mcAtLeast(mcVersion, 1, 16) && !mcAtLeast(mcVersion, 1, 20)) {
            jvm.add("-Dminecraft.api.auth.host=https://authserver.mojang.com");
            jvm.add("-Dminecraft.api.account.host=https://api.mojang.com");
            jvm.add("-Dminecraft.api.session.host=https://sessionserver.mojang.com");
            jvm.add("-Dminecraft.api.services.host=http://127.0.0.1:1");
        }
        jvm.addAll(linesOf(p.getJvmArgs()));

        List<String> game = new ArrayList<>();
        if (!linesOf(p.getGameArgs()).isEmpty()) {
            String[] hp = hostPort(gameTarget);
            String effTarget = hp[0].isEmpty() ? "" : (hp[0] + ":" + hp[1]);
            for (String arg : linesOf(p.getGameArgs())) {
                game.add(arg.replace("{target}", effTarget)
                        .replace("{host}", hp[0])
                        .replace("{port}", hp[1]));
            }
        } else {
            game.addAll(defaultGameArgs(mcVersion, gameTarget));
        }

        StringBuilder sb = new StringBuilder();
        sb.append("\"javaMajor\":").append(javaMajor);
        sb.append(",\"heapMb\":").append(p.getHeapMb());
        sb.append(",\"jvmArgs\":").append(toJsonArray(jvm));
        sb.append(",\"gameArgs\":").append(toJsonArray(game));
        sb.append(",\"optRenderDistance\":").append(p.getOptRenderDistance());
        sb.append(",\"optFancyGraphics\":").append(p.isOptFancyGraphics());
        sb.append(",\"optEnableVsync\":").append(p.isOptEnableVsync());
        sb.append(",\"optPauseOnLostFocus\":").append(p.isOptPauseOnLostFocus());
        sb.append(",\"optOnboardAccessibility\":").append(p.isOptOnboardAccessibility());
        sb.append(",\"optionsExtra\":\"").append(Json.escapeFull(p.getOptionsExtra())).append("\"");
        sb.append(",\"stopTimeoutSec\":").append(p.getStopTimeoutSec());
        sb.append(",\"restartMax\":").append(p.getRestartMax());
        sb.append(",\"restartBackoffSec\":").append(p.getRestartBackoffSec());
        sb.append(",\"verifyClasses\":").append(p.isVerifyClasses());
        sb.append(",\"extractNatives\":").append(p.isExtractNatives());
        if (!p.getMainClass().isEmpty()) {
            sb.append(",\"mainClass\":\"").append(Json.escapeFull(p.getMainClass())).append("\"");
        }
        if (!p.getTweakClass().isEmpty()) {
            sb.append(",\"tweakClass\":\"").append(Json.escapeFull(p.getTweakClass())).append("\"");
        }
        return sb.toString();
    }

    @Override
    public int recommendJavaMajor(String mcVersion) {
        int[] mm = majorMinor(mcVersion);
        int major = mm[0];
        int minor = mm[1];
        if (major > 1) {
            return 25;
        }
        if (major == 1 && minor >= 21) {
            return 21;
        }
        if (major == 1 && minor >= 18) {
            return 17;
        }
        if (major == 1 && minor >= 17) {
            return 16;
        }
        return 8;
    }

    @Override
    public AjaxResult queryAgentJava(String clientId) {
        CloudClient c = findClient(clientId);
        if (c == null) {
            return AjaxResult.error("未找到云机：" + clientId);
        }
        try {
            String resp = transport.request(endpointOf(c), "/runtime/java", "GET", null, c.getCloudKey(), 10_000L);
            Map<String, Object> m = Json.parseObject(resp);
            if (m == null || !Boolean.TRUE.equals(m.get("ok"))) {
                Map<String, Object> data = new LinkedHashMap<String, Object>();
                data.put("online", false);
                data.put("message", "云机 agent 未提供 /runtime/java（可能仍是旧版 agent）：" + agentError(m, resp));
                return AjaxResult.success("云机 agent 未提供 Java 查询接口", data);
            }
            Map<String, Object> data = new LinkedHashMap<>(m);
            data.put("online", true);
            return AjaxResult.success("查询成功", data);
        } catch (Throwable t) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("online", false);
            data.put("message", String.valueOf(t.getMessage()));
            return AjaxResult.success("云机 agent 暂不可达（可能未升级新版 agent）", data);
        }
    }

    @Override
    public AjaxResult deployJava(String clientId, String packageId, boolean force) {
        CloudClient c = findClient(clientId);
        if (c == null) {
            return AjaxResult.error("未找到云机：" + clientId);
        }
        ClientPackageService packages = plugin.getClientPackageService();
        ClientPackage p = packages == null || packageId == null ? null : packages.find(packageId.trim());
        if (p == null || !p.isJava()) {
            return AjaxResult.error("未找到类型为「Java 运行时」的制品：" + packageId);
        }
        if (!p.isEnabled()) {
            return AjaxResult.error("该 Java 运行时制品已停用，请先启用后再下发");
        }
        int major = p.getJavaMajor();
        if (major < 5 || major > 100) {
            return AjaxResult.error("该制品的 Java 主版本号不合法（javaMajor=" + major + "）");
        }
        String url = packages.urlOf(p);
        if (url == null || url.trim().isEmpty()) {
            return AjaxResult.error("无法生成制品下载地址：请检查直链地址或插件 public-base 配置");
        }
        if (!p.isExternal() && !new File(plugin.getDataFolder(), "packages/" + p.getFile()).isFile()) {
            return AjaxResult.error("本地 Java 运行时 zip 文件不存在（可能已被删除）：" + p.getFile());
        }
        String sha = p.getSha256() == null ? "" : p.getSha256().trim();
        String json = "{\"javaMajor\":" + major
                + ",\"url\":\"" + Json.escapeFull(url) + "\""
                + ",\"sha256\":\"" + Json.escapeFull(sha) + "\""
                + ",\"force\":" + force + "}";
        try {
            String resp = transport.request(endpointOf(c), "/runtime/redeploy", "POST", json, c.getCloudKey(), 30_000L);
            Map<String, Object> m = Json.parseObject(resp);
            if (m == null || !Boolean.TRUE.equals(m.get("ok"))) {
                return AjaxResult.error("下发 Java 运行时失败：" + agentError(m, resp));
            }
            boolean already = Boolean.TRUE.equals(m.get("alreadyInstalled"));
            if (already) {
                return AjaxResult.success("云机已安装 Java " + major + " 运行时（无需重复下发）", m);
            }
            return AjaxResult.success("已下发 Java " + major + " 运行时至云机，正在后台下载安装…", m);
        } catch (Throwable t) {
            return AjaxResult.error("请求云机 agent 下发失败（请确认云机已升级新版 agent）：" + t.getMessage());
        }
    }

    @Override
    public AjaxResult javaRedeployStatus(String clientId) {
        CloudClient c = findClient(clientId);
        if (c == null) {
            return AjaxResult.error("未找到云机：" + clientId);
        }
        try {
            String resp = transport.request(endpointOf(c), "/runtime/redeploy-status", "GET", null, c.getCloudKey(), 10_000L);
            Map<String, Object> m = Json.parseObject(resp);
            if (m == null || !Boolean.TRUE.equals(m.get("ok"))) {
                return AjaxResult.error("查询下发进度失败：" + agentError(m, resp));
            }
            return AjaxResult.success("查询成功", m);
        } catch (Throwable t) {
            return AjaxResult.error("查询云机 agent 失败：" + t.getMessage());
        }
    }

    // ===== 内部工具 =====

    private String gameTarget() {
        try {
            return plugin.getCloudPlayService() == null ? "" : plugin.getCloudPlayService().joinTarget();
        } catch (Throwable t) {
            return "";
        }
    }

    private String mcVersionOf(CloudClient c) {
        if (c == null) {
            return "";
        }
        if (c.getPackageId() != null && !c.getPackageId().trim().isEmpty() && plugin.getClientPackageService() != null) {
            ClientPackage pkg = plugin.getClientPackageService().find(c.getPackageId());
            if (pkg != null && pkg.getTargetDir() != null && !pkg.getTargetDir().trim().isEmpty()) {
                return pkg.getTargetDir().trim();
            }
        }
        if (c.getMcVersion() != null && !c.getMcVersion().trim().isEmpty()) {
            return c.getMcVersion().trim();
        }
        return c.getVersion() == null ? "" : c.getVersion().trim();
    }

    private CloudClient findClient(String clientId) {
        if (clientId == null || clientId.trim().isEmpty() || plugin.getCloudClientService() == null) {
            return null;
        }
        return plugin.getCloudClientService().find(clientId.trim());
    }

    private DeviceEndpoint endpointOf(CloudClient c) {
        int port = 8090;
        try {
            port = plugin.getConfig().getInt("cloud.session-agent-port", 8090);
        } catch (Throwable ignored) {
        }
        return DeviceEndpoint.control(c.getIp(), port);
    }

    private static List<String> defaultGameArgs(String mcVersion, String gameTarget) {
        List<String> list = new ArrayList<>();
        String[] hp = hostPort(gameTarget);
        String target = hp[0].isEmpty() ? "" : hp[0] + ":" + hp[1];
        if (mcAtLeast(mcVersion, 1, 20)) {
            list.add("--quickPlayMultiplayer");
            list.add(target);
        } else {
            list.add("--server");
            list.add(hp[0]);
            list.add("--port");
            list.add(hp[1]);
        }
        return list;
    }

    private static String[] hostPort(String gameTarget) {
        String gt = gameTarget == null ? "" : gameTarget.trim();
        int colon = gt.lastIndexOf(':');
        if (colon > 0 && colon < gt.length() - 1) {
            String port = gt.substring(colon + 1).trim();
            try {
                int p = Integer.parseInt(port);
                if (p > 0 && p < 65536) {
                    return new String[]{gt.substring(0, colon).trim(), String.valueOf(p)};
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return new String[]{gt, "25565"};
    }

    private static boolean mcAtLeast(String v, int reqMajor, int reqMinor) {
        int[] mm = majorMinor(v);
        return mm[0] > reqMajor || (mm[0] == reqMajor && mm[1] >= reqMinor);
    }

    private static int[] majorMinor(String v) {
        if (v == null || v.trim().isEmpty()) {
            return new int[]{0, 0};
        }
        Matcher m = LEADING_VER.matcher(v);
        if (!m.find()) {
            return new int[]{0, 0};
        }
        int major = Integer.parseInt(m.group(1));
        int minor = m.group(2) != null ? Integer.parseInt(m.group(2)) : 0;
        return new int[]{major, minor};
    }

    private static List<String> linesOf(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        for (String raw : text.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            String s = raw.trim();
            if (!s.isEmpty() && !s.startsWith("#")) {
                out.add(s);
            }
        }
        return out;
    }

    private static String toJsonArray(List<String> items) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"').append(Json.escapeFull(items.get(i))).append('"');
        }
        return sb.append(']').toString();
    }

    private static String agentError(Map<String, Object> m, String raw) {
        if (m != null && m.get("error") != null) {
            return String.valueOf(m.get("error"));
        }
        if (raw != null && !raw.isEmpty()) {
            return raw.length() > 200 ? raw.substring(0, 200) : raw;
        }
        return "代理无响应";
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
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

    private static boolean toBool(Object o, boolean fallback) {
        if (o instanceof Boolean) {
            return (Boolean) o;
        }
        if (o instanceof Number) {
            return ((Number) o).intValue() != 0;
        }
        if (o != null) {
            String s = String.valueOf(o).trim();
            if ("true".equalsIgnoreCase(s)) {
                return true;
            }
            if ("false".equalsIgnoreCase(s)) {
                return false;
            }
        }
        return fallback;
    }
}
