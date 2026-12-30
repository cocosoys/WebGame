package com.github.cocosoys.mc.webgame.spring.impl;

import com.github.cocosoys.mc.soyshttpovermc.util.AjaxResult;
import com.github.cocosoys.mc.webgame.WebGame;
import com.github.cocosoys.mc.webgame.cloud.CloudAgentUploader;
import com.github.cocosoys.mc.webgame.cloud.ControlTransport;
import com.github.cocosoys.mc.webgame.cloud.DeviceEndpoint;
import com.github.cocosoys.mc.webgame.cloud.HttpControlTransport;
import com.github.cocosoys.mc.webgame.cloud.Json;
import com.github.cocosoys.mc.webgame.data.WebGameDataStore;
import com.github.cocosoys.mc.webgame.spring.entity.ClientPackage;
import com.github.cocosoys.mc.webgame.spring.entity.CloudClient;
import com.github.cocosoys.mc.webgame.spring.entity.CloudDeployTask;
import com.github.cocosoys.mc.webgame.spring.entity.CloudRuntimeProfile;
import com.github.cocosoys.mc.webgame.spring.service.ClientPackageService;
import com.github.cocosoys.mc.webgame.spring.service.CloudRuntimeService;
import com.github.cocosoys.mc.webgame.web.cloud.CloudArtifactTokenService;
import com.github.cocosoys.mc.webgame.web.cloud.CloudDeployTaskService;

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

import static com.github.cocosoys.mc.webgame.cloud.Values.str;
import static com.github.cocosoys.mc.webgame.cloud.Values.toBool;
import static com.github.cocosoys.mc.webgame.cloud.Values.toInt;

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
            String resp = transport.request(endpointOf(c), "/runtime/java", "GET", null, c.getCloudKey(), 8_000L);
            Map<String, Object> m = Json.parseObject(resp);
            if (m == null || !Boolean.TRUE.equals(m.get("ok"))) {
                Map<String, Object> data = new LinkedHashMap<String, Object>();
                data.put("online", false);
                data.put("message", "云机 agent 未提供 /runtime/java（可能仍是旧版 agent）：" + agentError(m, resp));
                return AjaxResult.success("云机 agent 未提供 Java 查询接口", data);
            }
            Map<String, Object> data = new LinkedHashMap<>(m);
            data.put("online", true);
            CloudDeployTask latest = taskService() == null ? null
                    : taskService().latest(c.getId(), CloudDeployTask.KIND_JAVA);
            if (latest != null) {
                data.put("redeploy", CloudDeployTaskService.toProgressMap(latest));
            }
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
        return deployJava(clientId, packageId, force, CloudDeployTask.MODE_PUSH);
    }

    @Override
    public AjaxResult deployJava(String clientId, String packageId, boolean force, String mode) {
        String deployMode = normalizeDeployMode(mode);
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
        // 外链制品本来就在外部直链上，保留云机自行拉取的旧路径；本地上传的制品不再暴露静态 URL，
        // 统一由服务端经 8090 通道推送到云机 agent。
        if (p.isExternal()) {
            return deployJavaExternal(c, p, packages, major, force);
        }
        if (CloudDeployTask.MODE_TEMP_URL.equals(deployMode) && plugin.getCloudArtifactTokenService() == null) {
            return AjaxResult.error("临时下载链接服务未就绪，请查看服务端日志");
        }
        File file = new File(plugin.getDataFolder(), "packages/" + p.getFile());
        if (!file.isFile()) {
            return AjaxResult.error("本地 Java 运行时 zip 文件不存在（可能已被删除）：" + p.getFile());
        }
        String sha = p.getSha256() == null ? "" : p.getSha256().trim().toLowerCase();
        if (!sha.matches("[0-9a-f]{64}")) {
            return AjaxResult.error("该 Java 运行时制品缺少有效的 sha256 指纹，请重新上传或补充指纹后再下发");
        }
        CloudDeployTaskService tasks = taskService();
        if (tasks == null) {
            return AjaxResult.error("服务端下发任务服务未就绪，请查看服务端日志");
        }
        CloudDeployTask active = tasks.active(c.getId(), CloudDeployTask.KIND_JAVA);
        if (active != null) {
            return AjaxResult.error("该云机已有 Java 运行时下发任务进行中（任务 #" + active.getId()
                    + "，" + active.getState() + "），请等待完成后再试");
        }
        DeviceEndpoint ep = endpointOf(c);
        // 先做一次轻量探测：确认 agent 已是支持主动接收的新版、并判断是否已安装；
        // 真正耗时的大文件传输放到后台任务，ERP 请求立即返回 taskId。
        try {
            String resp = transport.request(ep, "/runtime/java", "GET", null, c.getCloudKey(), 8_000L);
            Map<String, Object> info = Json.parseObject(resp);
            if (info == null || !Boolean.TRUE.equals(info.get("ok"))) {
                return AjaxResult.error("云机 agent 未提供 Java 查询接口，无法主动推送（请先升级 cloud-session-agent）："
                        + agentError(info, resp));
            }
            if (!force && availableMajor(info, major)) {
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("alreadyInstalled", true);
                data.put("javaMajor", major);
                data.put("online", true);
                return AjaxResult.success("云机已安装 Java " + major + " 运行时（无需重复下发）", data);
            }
        } catch (Throwable t) {
            return AjaxResult.error("请求云机 agent 失败（请确认云机在线且已升级新版 cloud-session-agent）：" + t.getMessage());
        }

        CloudDeployTask task;
        try {
            task = tasks.create(c.getId(), CloudDeployTask.KIND_JAVA, p, file,
                    p.getVersion(), major, p.getTargetDir(), c.getIp(), deployMode);
        } catch (Throwable t) {
            return AjaxResult.error("创建 Java 运行时下发任务失败：" + t.getMessage());
        }
        final String taskId = String.valueOf(task.getId());
        if (CloudDeployTask.MODE_TEMP_URL.equals(deployMode)) {
            return startJavaTempUrlDeploy(c, p, file, sha, major, force, taskId, tasks);
        }
        final CloudClient client = c;
        runAsync(new Runnable() {
            @Override
            public void run() {
                pushJavaToAgent(client, file, sha, major, force, taskId);
            }
        });
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("taskId", taskId);
        data.put("mode", deployMode);
        data.put("state", CloudDeployTask.STATE_QUEUED);
        data.put("task", CloudDeployTaskService.toMap(task));
        data.put("progress", CloudDeployTaskService.toProgressMap(task));
        return AjaxResult.success("已创建 Java " + major + " 运行时下发任务（任务 #" + taskId + "），正在上传到云机…", data);
    }

    /**
     * 方案 B Java 运行时下发：签发一次性短时效 token 的下载链接，交给云机 agent 后台拉取安装。
     * 服务端只保存任务状态与 token 摘要，下载/校验/安装进度靠 agent 主动回报（不支持时轮询状态兜底）。
     */
    private AjaxResult startJavaTempUrlDeploy(CloudClient c, ClientPackage p, File file, String sha,
                                              int major, boolean force, String taskId,
                                              CloudDeployTaskService tasks) {
        CloudArtifactTokenService tokenSvc = plugin.getCloudArtifactTokenService();
        if (tokenSvc == null) {
            tasks.markFailed(taskId, "临时下载链接服务未就绪");
            return AjaxResult.error("临时下载链接服务未就绪，请查看服务端日志");
        }
        CloudArtifactTokenService.Grant grant;
        try {
            grant = tokenSvc.issue(taskId, c.getId(), CloudDeployTask.KIND_JAVA, file, sha, file.getName());
        } catch (Throwable t) {
            tasks.markFailed(taskId, "签发临时下载链接失败：" + t.getMessage());
            return AjaxResult.error("签发临时下载链接失败：" + t.getMessage());
        }
        String json = "{\"javaMajor\":" + major
                + ",\"url\":\"" + Json.escapeFull(grant.url) + "\""
                + ",\"sha256\":\"" + Json.escapeFull(sha) + "\""
                + ",\"force\":" + force
                + ",\"clientId\":\"" + Json.escapeFull(c.getId()) + "\""
                + ",\"taskId\":\"" + Json.escapeFull(taskId) + "\"}";
        try {
            String resp = transport.request(endpointOf(c), "/runtime/redeploy", "POST", json, c.getCloudKey(), 8_000L);
            Map<String, Object> m = Json.parseObject(resp);
            if (m == null || !Boolean.TRUE.equals(m.get("ok"))) {
                tokenSvc.revokeTask(taskId);
                String err = "云机未接受临时下载任务：" + agentError(m, resp);
                tasks.markFailed(taskId, err);
                return AjaxResult.error(err);
            }
            if (Boolean.TRUE.equals(m.get("alreadyInstalled"))) {
                tokenSvc.revokeTask(taskId);
                tasks.markDone(taskId);
                Map<String, Object> done = new LinkedHashMap<>();
                done.put("alreadyInstalled", true);
                done.put("javaMajor", major);
                done.put("taskId", taskId);
                done.put("mode", CloudDeployTask.MODE_TEMP_URL);
                return AjaxResult.success("云机已安装 Java " + major + " 运行时（无需重复下发）", done);
            }
            tasks.markState(taskId, CloudDeployTask.STATE_QUEUED,
                    "已下发临时下载链接（有效期 " + grant.ttlSeconds + " 秒），等待云机拉取");
            final CloudClient client = c;
            runAsync(new Runnable() {
                @Override
                public void run() {
                    waitJavaTempStatus(client, major, taskId, grant.expiresAt);
                }
            });
            CloudDeployTask latest = tasks.find(taskId);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("taskId", taskId);
            data.put("mode", CloudDeployTask.MODE_TEMP_URL);
            data.put("state", CloudDeployTask.STATE_QUEUED);
            data.put("expiresAt", grant.expiresAt);
            data.put("ttlSeconds", grant.ttlSeconds);
            data.put("task", CloudDeployTaskService.toMap(latest));
            data.put("progress", CloudDeployTaskService.toProgressMap(latest));
            return AjaxResult.success("已创建 Java " + major + " 运行时临时下载任务（任务 #" + taskId
                    + "），云机正在后台拉取并安装…", data);
        } catch (Throwable t) {
            tokenSvc.revokeTask(taskId);
            String err = "云机未接受临时下载任务：" + t.getMessage();
            tasks.markFailed(taskId, err);
            return AjaxResult.error(err);
        }
    }

    @Override
    public AjaxResult onRuntimeProgress(String clientId, String cloudKey, Map<String, Object> body) {
        CloudClient c = findClient(clientId);
        if (c == null) {
            return AjaxResult.error("未找到云机：" + clientId);
        }
        String expected = c.getCloudKey();
        if (expected == null || expected.isEmpty() || cloudKey == null
                || !java.security.MessageDigest.isEqual(expected.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        cloudKey.trim().getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
            return AjaxResult.error("云机密钥校验失败");
        }
        CloudDeployTaskService tasks = taskService();
        CloudDeployTask active = tasks == null ? null : tasks.active(c.getId(), CloudDeployTask.KIND_JAVA);
        if (active != null && body != null) {
            String callbackTaskId = str(body.get("taskId"));
            String targetTaskId = String.valueOf(active.getId());
            if (!callbackTaskId.isEmpty() && !callbackTaskId.equals(targetTaskId)) {
                // 回调来自上一轮残留任务时忽略，避免覆盖当前任务
                targetTaskId = null;
            }
            if (targetTaskId != null) {
                tasks.remoteProgress(targetTaskId,
                        str(body.get("state")),
                        toLong(body.get("bytes")),
                        toLong(body.get("total")),
                        toInt(body.get("percent"), 0),
                        toLong(body.get("speedBps")),
                        str(body.get("error")));
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("progressIntervalSec", plugin.getConfig().getInt("cloud.update.progress-interval-seconds", 5));
        data.put("idleReportIntervalSec", plugin.getConfig().getInt("cloud.update.idle-report-interval-seconds", 60));
        return AjaxResult.success("ok", data);
    }

    /**
     * 方案 B Java 下发兜底轮询：agent 主动回报是主通道；若 8090 可达则同时轮询
     * {@code /runtime/redeploy-status} 校正任务状态。临时链接超时由 token 清理线程判失败。
     */
    private void waitJavaTempStatus(final CloudClient c, final int major, final String taskId, final long expiresAt) {
        final CloudDeployTaskService tasks = taskService();
        if (tasks == null) return;
        final DeviceEndpoint ep = endpointOf(c);
        long deadline = expiresAt + 15L * 60 * 1000;
        while (System.currentTimeMillis() < deadline) {
            CloudDeployTask cur = tasks.find(taskId);
            if (cur == null || cur.isTerminal()) return;
            try {
                String resp = transport.request(ep, "/runtime/redeploy-status", "GET", null, c.getCloudKey(), 5_000L);
                Map<String, Object> m = Json.parseObject(resp);
                if (m != null && Boolean.TRUE.equals(m.get("ok"))) {
                    Object progObj = m.get("progress");
                    Map<String, Object> prog = progObj instanceof Map ? (Map<String, Object>) progObj : null;
                    if (prog != null) {
                        int pm = toInt(prog.get("javaMajor"), major);
                        String st = str(prog.get("state"));
                        if (pm == major && !st.isEmpty() && !"idle".equals(st)) {
                            tasks.remoteProgress(taskId, st,
                                    toLong(prog.get("bytes")), toLong(prog.get("total")),
                                    toInt(prog.get("percent"), 0), toLong(prog.get("speedBps")),
                                    str(prog.get("error")));
                            CloudDeployTask after = tasks.find(taskId);
                            if (after == null || after.isTerminal()) return;
                        }
                    }
                }
            } catch (Throwable ignored) {
                // 8090 不可达时继续等 agent 主动回调；超过 TTL 由 token 清理线程判失败
            }
            try {
                Thread.sleep(2000L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static String normalizeDeployMode(String mode) {
        String s = mode == null ? "" : mode.trim().toLowerCase();
        if ("temp-url".equals(s) || "temp_url".equals(s) || "tempurl".equals(s) || "url".equals(s)) {
            return CloudDeployTask.MODE_TEMP_URL;
        }
        return CloudDeployTask.MODE_PUSH;
    }

    private static long toLong(Object o) {
        if (o instanceof Number) return ((Number) o).longValue();
        if (o == null) return 0L;
        try {
            return Long.parseLong(String.valueOf(o).trim());
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private AjaxResult deployJavaExternal(CloudClient c, ClientPackage p, ClientPackageService packages, int major, boolean force) {
        String url = packages.urlOf(p);
        if (url == null || url.trim().isEmpty()) {
            return AjaxResult.error("无法生成制品下载地址：请检查直链地址或插件 public-base 配置");
        }
        String sha = p.getSha256() == null ? "" : p.getSha256().trim();
        String json = "{\"javaMajor\":" + major
                + ",\"url\":\"" + Json.escapeFull(url) + "\""
                + ",\"sha256\":\"" + Json.escapeFull(sha) + "\""
                + ",\"force\":" + force
                + ",\"clientId\":\"" + Json.escapeFull(c.getId()) + "\"}";
        try {
            String resp = transport.request(endpointOf(c), "/runtime/redeploy", "POST", json, c.getCloudKey(), 8_000L);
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

    private void pushJavaToAgent(final CloudClient c, final File file, final String sha, final int major,
                                 final boolean force, final String taskId) {
        final CloudDeployTaskService tasks = taskService();
        if (tasks == null) {
            return;
        }
        final DeviceEndpoint ep = endpointOf(c);
        tasks.markState(taskId, CloudDeployTask.STATE_UPLOADING, "正在上传到云机 agent");
        try {
            final long total = file.length();
            tasks.progress(taskId, 0, total, 0);
            String q = "/runtime/upload?javaMajor=" + major
                    + "&sha256=" + sha + "&force=" + (force ? "1" : "0")
                    + "&clientId=" + java.net.URLEncoder.encode(c.getId(), "UTF-8")
                    + "&taskId=" + java.net.URLEncoder.encode(taskId, "UTF-8");
            String resp = CloudAgentUploader.uploadFile(ep, q, file, c.getCloudKey(), 180_000L,
                    new CloudAgentUploader.ProgressListener() {
                        @Override
                        public void onProgress(long sent, long len, long speedBps) {
                            tasks.progress(taskId, sent, len, speedBps);
                        }

                        @Override
                        public void onUploaded(long ignored) {
                            tasks.markState(taskId, CloudDeployTask.STATE_VERIFYING,
                                    "文件已发送完毕，等待云机校验 SHA-256");
                        }
                    });
            Map<String, Object> m = Json.parseObject(resp);
            if (m != null && Boolean.TRUE.equals(m.get("alreadyInstalled"))) {
                tasks.markDone(taskId);
                return;
            }
            if (m == null || !Boolean.TRUE.equals(m.get("ok"))) {
                throw new java.io.IOException("云机未接受上传：" + CloudAgentUploader.agentError(resp));
            }
            tasks.markAgentReceived(taskId);
            waitJavaInstall(c, ep, major, taskId);
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "Java 运行时推送失败（任务 #" + taskId + "）：" + t.getMessage());
            tasks.markFailed(taskId, "上传 Java 运行时失败：" + t.getMessage());
        }
    }

    /** 轮询云机安装进度并同步到服务端任务；前端只查服务端。 */
    private void waitJavaInstall(CloudClient c, DeviceEndpoint ep, int major, String taskId) {
        CloudDeployTaskService tasks = taskService();
        if (tasks == null) {
            return;
        }
        long deadline = System.currentTimeMillis() + 15L * 60 * 1000;
        int pollFails = 0;
        while (System.currentTimeMillis() < deadline) {
            try {
                String resp = transport.request(ep, "/runtime/redeploy-status", "GET", null, c.getCloudKey(), 8_000L);
                Map<String, Object> m = Json.parseObject(resp);
                if (m != null && Boolean.TRUE.equals(m.get("ok"))) {
                    pollFails = 0;
                    Object progObj = m.get("progress");
                    Map<String, Object> prog = progObj instanceof Map ? (Map<String, Object>) progObj : null;
                    int pm = prog == null ? major : toInt(prog.get("javaMajor"), major);
                    String st = prog == null ? "" : String.valueOf(prog.get("state") == null ? "" : prog.get("state"));
                    String err = prog == null ? "" : String.valueOf(prog.get("error") == null ? "" : prog.get("error"));
                    // 只认本次任务对应的 Java 主版本状态，避免误读上一轮残留
                    if (pm == major || st.isEmpty() || "idle".equals(st)) {
                        if ("done".equals(st)) {
                            tasks.markDone(taskId);
                            return;
                        }
                        if ("failed".equals(st)) {
                            tasks.markFailed(taskId, err.isEmpty() ? "云机安装 Java 运行时失败" : "云机安装失败：" + err);
                            return;
                        }
                        if ("queued".equals(st)) {
                            tasks.markInstallingDetail(taskId, "云机已接收，准备解压安装");
                        } else if ("extracting".equals(st)) {
                            tasks.markInstallingDetail(taskId, "云机正在解压 JDK 压缩包");
                        } else if ("installing".equals(st)) {
                            tasks.markInstallingDetail(taskId, "云机正在安装 Java 运行时");
                        } else if ("verifying".equals(st)) {
                            tasks.markInstallingDetail(taskId, "云机正在校验安装结果");
                        }
                        if (Boolean.FALSE.equals(m.get("running")) && !"done".equals(st) && !"failed".equals(st)) {
                            tasks.markFailed(taskId, "云机 agent 任务已中断（状态：" + (st.isEmpty() ? "unknown" : st) + "），请重新下发");
                            return;
                        }
                    }
                }
            } catch (Throwable t) {
                pollFails++;
                if (pollFails >= 30) {
                    tasks.markFailed(taskId, "云机已接收文件，但连续无法读取安装进度：" + t.getMessage());
                    return;
                }
            }
            try {
                Thread.sleep(1000L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                tasks.markFailed(taskId, "服务端线程被中断，请重新下发");
                return;
            }
        }
        tasks.markFailed(taskId, "云机安装超时（15 分钟），请查看云机 agent 日志");
    }

    @Override
    public AjaxResult javaRedeployStatus(String clientId) {
        CloudClient c = findClient(clientId);
        if (c == null) {
            return AjaxResult.error("未找到云机：" + clientId);
        }
        CloudDeployTaskService tasks = taskService();
        CloudDeployTask latest = tasks == null ? null : tasks.latest(c.getId(), CloudDeployTask.KIND_JAVA);
        if (latest != null) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("taskId", String.valueOf(latest.getId()));
            data.put("task", CloudDeployTaskService.toMap(latest));
            data.put("progress", CloudDeployTaskService.toProgressMap(latest));
            data.put("running", !latest.isTerminal());
            data.put("source", "server");
            return AjaxResult.success("查询成功", data);
        }
        // 兼容旧数据：服务端还没有任务记录（例如旧版本发起的直链下载）时，回退问一次 agent。
        try {
            String resp = transport.request(endpointOf(c), "/runtime/redeploy-status", "GET", null, c.getCloudKey(), 8_000L);
            Map<String, Object> m = Json.parseObject(resp);
            if (m == null || !Boolean.TRUE.equals(m.get("ok"))) {
                return AjaxResult.error("查询下发进度失败：" + agentError(m, resp));
            }
            m.put("source", "agent");
            return AjaxResult.success("查询成功", m);
        } catch (Throwable t) {
            return AjaxResult.error("查询云机 agent 失败：" + t.getMessage());
        }
    }

    private CloudDeployTaskService taskService() {
        return plugin.getCloudDeployTaskService();
    }

    private void runAsync(Runnable r) {
        try {
            plugin.getServer().getScheduler().runTaskAsynchronously(plugin, r);
        } catch (Throwable t) {
            Thread th = new Thread(r, "WebGame-JavaDeploy");
            th.setDaemon(true);
            th.start();
        }
    }

    private static boolean availableMajor(Map<String, Object> info, int major) {
        Object listObj = info == null ? null : info.get("availableMajors");
        if (listObj instanceof List) {
            for (Object o : (List<?>) listObj) {
                if (toInt(o, 0) == major) {
                    return true;
                }
            }
        }
        return false;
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
}
