package com.github.cocosoys.mc.webgame.web.cloud;

import com.github.cocosoys.mc.webgame.WebGame;
import com.github.cocosoys.mc.webgame.data.WebGameDataStore;
import com.github.cocosoys.mc.webgame.spring.entity.ClientPackage;
import com.github.cocosoys.mc.webgame.spring.entity.CloudDeployTask;

import java.io.File;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 云机制品下发任务存储（服务端权威，落盘到 data/cloud-deploy-tasks.yml）。
 *
 * <p>文件推送进度由服务端记录；云机 agent 只负责接收、校验和安装。
 * 任务状态固定为 {@code queued → uploading → verifying → installing → done|failed}，
 * 前端轮询这里，因此不会再出现“云机已经收到并安装，但页面超时不知道”的情况。</p>
 */
public final class CloudDeployTaskService {

    private static final Logger LOG = Logger.getLogger(CloudDeployTaskService.class.getName());
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int KEEP_TASKS = 60;
    private static final int TRIM_TO = 40;

    private final WebGame plugin;
    /** 任务 id 字符串 → 任务对象；所有读写都在 this 锁内。 */
    private final Map<String, CloudDeployTask> tasks = new LinkedHashMap<>();
    private volatile TerminalListener terminalListener;

    /** 任务进入 done/failed 终态时回调（用于立即撤销临时下载链接）。 */
    public interface TerminalListener {
        void onTerminal(String taskId);
    }

    public void setTerminalListener(TerminalListener terminalListener) {
        this.terminalListener = terminalListener;
    }

    private void fireTerminal(String taskId) {
        TerminalListener l = terminalListener;
        if (l == null || taskId == null) return;
        try {
            l.onTerminal(taskId);
        } catch (Throwable ex) {
            LOG.log(Level.FINE, "任务终态回调失败：" + ex.getMessage());
        }
    }

    public CloudDeployTaskService(WebGame plugin) {
        this.plugin = plugin;
        load();
    }

    private WebGameDataStore store() {
        return plugin.getDataStore();
    }

    private static String now() {
        return LocalDateTime.now().format(TIME_FMT);
    }

    private void load() {
        synchronized (this) {
            try {
                List<CloudDeployTask> rows = store() == null ? null : store().select(CloudDeployTask.class);
                if (rows == null) {
                    return;
                }
                List<CloudDeployTask> sorted = new ArrayList<>();
                for (CloudDeployTask row : rows) {
                    if (row != null && row.getId() != null) {
                        sorted.add(row);
                    }
                }
                Collections.sort(sorted, new Comparator<CloudDeployTask>() {
                    @Override
                    public int compare(CloudDeployTask a, CloudDeployTask b) {
                        return Long.compare(a.getId(), b.getId());
                    }
                });
                boolean dirty = false;
                for (CloudDeployTask t : sorted) {
                    if (!t.isTerminal()) {
                        t.setState(CloudDeployTask.STATE_FAILED);
                        t.setError("WebGame 服务端重启，下发任务已中断，请重新下发");
                        t.setDetail("服务端重启中断");
                        t.setFinishedAt(now());
                        t.setUpdatedAt(now());
                        dirty = true;
                    }
                    tasks.put(String.valueOf(t.getId()), t);
                }
                pruneLocked();
                if (dirty) {
                    for (CloudDeployTask t : tasks.values()) {
                        persist(t);
                    }
                }
            } catch (Throwable t) {
                LOG.log(Level.WARNING, "读取云机制品下发任务失败", t);
            }
        }
    }

    private void persist(CloudDeployTask t) {
        if (t == null || t.getId() == null || store() == null) {
            return;
        }
        try {
            store().save(t);
        } catch (Throwable ex) {
            LOG.log(Level.FINE, "保存下发任务状态失败：" + ex.getMessage());
        }
    }

    /** 创建一条 queued 任务并拿到自增 id（同时作为前端 taskId）。默认方案 A（push）。 */
    public synchronized CloudDeployTask create(String clientId, String kind, ClientPackage pkg, File file,
                                               String version, int javaMajor, String targetDir, String agentIp) {
        return create(clientId, kind, pkg, file, version, javaMajor, targetDir, agentIp, CloudDeployTask.MODE_PUSH);
    }

    /** 创建一条 queued 任务；mode 为 push 或 temp-url。 */
    public synchronized CloudDeployTask create(String clientId, String kind, ClientPackage pkg, File file,
                                               String version, int javaMajor, String targetDir, String agentIp,
                                               String mode) {
        CloudDeployTask t = new CloudDeployTask();
        t.setClientId(clientId);
        t.setKind(kind);
        t.setMode(mode == null || mode.trim().isEmpty() ? CloudDeployTask.MODE_PUSH : mode.trim());
        t.setPackageId(pkg == null ? "" : pkg.getId());
        t.setPackageName(pkg == null ? "" : pkg.getName());
        t.setVersion(version == null ? "" : version);
        t.setJavaMajor(javaMajor);
        t.setTargetDir(targetDir == null ? "" : targetDir);
        t.setFile(pkg == null ? "" : pkg.getFile());
        t.setSha256(pkg == null ? "" : pkg.getSha256());
        t.setTotal(file == null ? 0 : file.length());
        t.setState(CloudDeployTask.STATE_QUEUED);
        t.setDetail("任务已创建");
        t.setAgentIp(agentIp == null ? "" : agentIp);
        String ts = now();
        t.setStartedAt(ts);
        t.setUpdatedAt(ts);
        try {
            if (store() == null || !store().save(t) || t.getId() == null || t.getId() <= 0) {
                throw new IllegalStateException("下发任务元数据写入失败：未生成自增主键");
            }
        } catch (Exception ex) {
            LOG.log(Level.WARNING, "保存新建下发任务失败", ex);
            throw new IllegalStateException("保存下发任务失败：" + ex.getMessage(), ex);
        }
        tasks.put(String.valueOf(t.getId()), t);
        pruneLocked();
        return t.copy();
    }

    private void pruneLocked() {
        if (tasks.size() <= KEEP_TASKS) {
            return;
        }
        List<CloudDeployTask> list = new ArrayList<>(tasks.values());
        Collections.sort(list, new Comparator<CloudDeployTask>() {
            @Override
            public int compare(CloudDeployTask a, CloudDeployTask b) {
                return Long.compare(a.getId() == null ? 0 : a.getId(), b.getId() == null ? 0 : b.getId());
            }
        });
        for (CloudDeployTask t : list) {
            if (tasks.size() <= TRIM_TO) {
                break;
            }
            if (!t.isTerminal()) {
                continue;
            }
            tasks.remove(String.valueOf(t.getId()));
            try {
                if (store() != null && t.getId() != null) {
                    store().delete(CloudDeployTask.class, t.getId());
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** 某台云机某类任务的最新一条（没有返回 null），返回副本。 */
    public synchronized CloudDeployTask latest(String clientId, String kind) {
        CloudDeployTask best = null;
        for (CloudDeployTask t : tasks.values()) {
            if (!t.getClientId().equals(clientId == null ? "" : clientId.trim())) {
                continue;
            }
            if (kind != null && !kind.isEmpty() && !t.getKind().equals(kind)) {
                continue;
            }
            if (best == null || (t.getId() != null && (best.getId() == null || t.getId() > best.getId()))) {
                best = t;
            }
        }
        return best == null ? null : best.copy();
    }

    /** 某台云机某类任务是否仍有未完成的一条。 */
    public synchronized CloudDeployTask active(String clientId, String kind) {
        CloudDeployTask t = latest(clientId, kind);
        return t != null && !t.isTerminal() ? t : null;
    }

    public synchronized CloudDeployTask find(String taskId) {
        CloudDeployTask t = taskId == null ? null : tasks.get(taskId.trim());
        return t == null ? null : t.copy();
    }

    public synchronized void markState(String taskId, String state, String detail) {
        CloudDeployTask t = tasks.get(taskId == null ? "" : taskId.trim());
        if (t == null || t.isTerminal()) {
            return;
        }
        t.setState(state);
        if (detail != null) {
            t.setDetail(detail);
        }
        t.setUpdatedAt(now());
        persist(t);
    }

    /** 高频上传进度只改内存；状态切换/完成/失败时再落盘。 */
    public synchronized void progress(String taskId, long sent, long total, long speedBps) {
        CloudDeployTask t = tasks.get(taskId == null ? "" : taskId.trim());
        if (t == null || t.isTerminal()) {
            return;
        }
        long len = total > 0 ? total : t.getTotal();
        if (len > 0) {
            t.setTotal(len);
        }
        t.setBytes(sent);
        t.setPercent(len > 0 ? (int) Math.min(100, sent * 100 / len) : 0);
        t.setSpeedBps(speedBps);
        if (speedBps > 0 && len > sent) {
            t.setEtaSec((int) Math.min(Integer.MAX_VALUE, (len - sent) / speedBps));
        } else {
            t.setEtaSec(0);
        }
        t.setUpdatedAt(now());
    }

    /** 登记临时下载链接过期时间（epoch 毫秒）。 */
    public synchronized void setLinkExpiresAt(String taskId, long expiresAtMillis) {
        CloudDeployTask t = tasks.get(taskId == null ? "" : taskId.trim());
        if (t == null) return;
        t.setLinkExpiresAt(expiresAtMillis);
        t.setUpdatedAt(now());
        persist(t);
    }

    /**
     * 方案 B 下载路由每写出若干字节更新进度：只在 queued/downloading 阶段推进，
     * 不允许覆盖云机已回报的 verifying/installing/done/failed。
     */
    public synchronized void tempDownloadProgress(String taskId, long position, long total, long speedBps) {
        CloudDeployTask t = tasks.get(taskId == null ? "" : taskId.trim());
        if (t == null || t.isTerminal()) return;
        String st = t.getState();
        if (CloudDeployTask.STATE_QUEUED.equals(st)) {
            t.setState(CloudDeployTask.STATE_DOWNLOADING);
            t.setDetail("云机正在下载制品");
            t.setUpdatedAt(now());
            persist(t);
        } else if (!CloudDeployTask.STATE_DOWNLOADING.equals(st)) {
            return;
        }
        long len = total > 0 ? total : t.getTotal();
        if (len > 0) t.setTotal(len);
        long pos = Math.max(0, position);
        if (pos >= t.getBytes()) {
            t.setBytes(pos);
            t.setPercent(len > 0 ? (int) Math.min(100, pos * 100 / len) : 0);
            t.setSpeedBps(speedBps);
            if (speedBps > 0 && len > pos) {
                t.setEtaSec((int) Math.min(Integer.MAX_VALUE, (len - pos) / speedBps));
            } else {
                t.setEtaSec(0);
            }
            t.setUpdatedAt(now());
        }
    }

    /**
     * 云机 agent 主动回报进度（方案 B 拉取，以及推送后的安装阶段）：
     * 将 agent 的 downloading/verifying/extracting/installing/done/failed 映射到任务状态。
     * 服务端仍以最终 done/failed 与 SHA-256 校验结果为准。
     */
    public synchronized void remoteProgress(String taskId, String state, long bytes, long total,
                                            int percent, long speedBps, String error) {
        CloudDeployTask t = tasks.get(taskId == null ? "" : taskId.trim());
        if (t == null || t.isTerminal()) return;
        String s = state == null ? "" : state.trim().toLowerCase();
        if ("done".equals(s)) {
            t.setAgentReceived(true);
            t.setBytes(t.getTotal());
            t.setPercent(100);
            markDone(taskId);
            return;
        }
        if ("failed".equals(s)) {
            markFailed(taskId, error == null || error.trim().isEmpty() ? "云机下发失败" : error.trim());
            return;
        }
        if ("verifying".equals(s)) {
            t.setAgentReceived(true);
            t.setBytes(t.getTotal());
            t.setPercent(100);
            t.setState(CloudDeployTask.STATE_VERIFYING);
            t.setDetail("云机正在校验 SHA-256");
            t.setSpeedBps(0);
            t.setEtaSec(0);
            t.setUpdatedAt(now());
            persist(t);
            return;
        }
        if ("extracting".equals(s) || "installing".equals(s) || "swapping".equals(s)) {
            t.setAgentReceived(true);
            String detail = "extracting".equals(s) ? "云机正在解压安装"
                    : ("swapping".equals(s) ? "云机正在切换目录" : "云机正在安装");
            if (!CloudDeployTask.STATE_INSTALLING.equals(t.getState())
                    || !detail.equals(t.getDetail())) {
                t.setState(CloudDeployTask.STATE_INSTALLING);
                t.setDetail(detail);
                t.setUpdatedAt(now());
                persist(t);
            }
            return;
        }
        // queued / downloading / uploading / accepted 均视为下载阶段
        if (CloudDeployTask.STATE_QUEUED.equals(t.getState())) {
            t.setState(CloudDeployTask.STATE_DOWNLOADING);
            t.setDetail("云机正在下载制品");
            t.setUpdatedAt(now());
            persist(t);
        }
        if (!CloudDeployTask.STATE_DOWNLOADING.equals(t.getState())) return;
        long len = total > 0 ? total : t.getTotal();
        if (len > 0) t.setTotal(len);
        if (bytes >= 0) {
            t.setBytes(bytes);
            int pct = percent > 0 ? percent : (len > 0 ? (int) Math.min(100, bytes * 100 / len) : 0);
            t.setPercent(pct);
        }
        t.setSpeedBps(speedBps);
        if (speedBps > 0 && len > bytes) {
            t.setEtaSec((int) Math.min(Integer.MAX_VALUE, (len - bytes) / speedBps));
        } else {
            t.setEtaSec(0);
        }
        t.setUpdatedAt(now());
    }

    /** 云机已收齐并通过 SHA-256 校验，开始解压/安装。 */
    public synchronized void markAgentReceived(String taskId) {
        CloudDeployTask t = tasks.get(taskId == null ? "" : taskId.trim());
        if (t == null || t.isTerminal()) {
            return;
        }
        t.setAgentReceived(true);
        t.setBytes(t.getTotal());
        t.setPercent(100);
        t.setSpeedBps(0);
        t.setEtaSec(0);
        t.setState(CloudDeployTask.STATE_INSTALLING);
        t.setDetail("云机已收齐并校验，正在解压安装");
        t.setUpdatedAt(now());
        persist(t);
    }

    public synchronized void markInstallingDetail(String taskId, String detail) {
        CloudDeployTask t = tasks.get(taskId == null ? "" : taskId.trim());
        if (t == null || t.isTerminal()) {
            return;
        }
        String d = detail == null ? "" : detail;
        if (!d.equals(t.getDetail())) {
            t.setDetail(d);
            t.setUpdatedAt(now());
        }
    }

    public synchronized void markDone(String taskId) {
        CloudDeployTask t = tasks.get(taskId == null ? "" : taskId.trim());
        if (t == null || t.isTerminal()) {
            return;
        }
        String ts = now();
        t.setState(CloudDeployTask.STATE_DONE);
        t.setPercent(100);
        if (t.getTotal() > 0) {
            t.setBytes(t.getTotal());
        }
        t.setSpeedBps(0);
        t.setEtaSec(0);
        t.setError("");
        t.setDetail("安装完成");
        t.setUpdatedAt(ts);
        t.setFinishedAt(ts);
        persist(t);
        fireTerminal(t.getId() == null ? taskId : String.valueOf(t.getId()));
    }

    public synchronized void markFailed(String taskId, String error) {
        CloudDeployTask t = tasks.get(taskId == null ? "" : taskId.trim());
        if (t == null || t.isTerminal()) {
            return;
        }
        String ts = now();
        t.setState(CloudDeployTask.STATE_FAILED);
        t.setError(error == null || error.trim().isEmpty() ? "下发失败" : error.trim());
        t.setDetail("下发失败");
        t.setSpeedBps(0);
        t.setEtaSec(0);
        t.setUpdatedAt(ts);
        t.setFinishedAt(ts);
        persist(t);
        fireTerminal(t.getId() == null ? taskId : String.valueOf(t.getId()));
    }

    /** 前端/接口统一视图：任务全部字段。 */
    public synchronized Map<String, Object> toMap(String taskId) {
        CloudDeployTask t = taskId == null ? null : tasks.get(taskId.trim());
        return t == null ? null : toMap(t);
    }

    public static Map<String, Object> toMap(CloudDeployTask t) {
        if (t == null) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("taskId", t.getId() == null ? "" : String.valueOf(t.getId()));
        m.put("id", t.getId());
        m.put("clientId", t.getClientId());
        m.put("kind", t.getKind());
        m.put("mode", t.getMode());
        m.put("linkExpiresAt", t.getLinkExpiresAt());
        m.put("packageId", t.getPackageId());
        m.put("packageName", t.getPackageName());
        m.put("version", t.getVersion());
        m.put("javaMajor", t.getJavaMajor());
        m.put("targetDir", t.getTargetDir());
        m.put("file", t.getFile());
        m.put("sha256", t.getSha256());
        m.put("state", t.getState());
        m.put("detail", t.getDetail());
        m.put("bytes", t.getBytes());
        m.put("total", t.getTotal());
        m.put("percent", t.getPercent());
        m.put("speedBps", t.getSpeedBps());
        m.put("etaSec", t.getEtaSec());
        m.put("error", t.getError());
        m.put("agentReceived", t.isAgentReceived());
        m.put("agentIp", t.getAgentIp());
        m.put("running", !t.isTerminal());
        m.put("startedAt", t.getStartedAt());
        m.put("updatedAt", t.getUpdatedAt());
        m.put("finishedAt", t.getFinishedAt());
        return m;
    }

    /** 兼容既有前端/agent 的 progress 片段字段。 */
    public static Map<String, Object> toProgressMap(CloudDeployTask t) {
        if (t == null) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("taskId", t.getId() == null ? "" : String.valueOf(t.getId()));
        m.put("kind", t.getKind());
        m.put("mode", t.getMode());
        m.put("state", t.getState());
        m.put("detail", t.getDetail());
        m.put("javaMajor", t.getJavaMajor());
        m.put("version", t.getVersion());
        m.put("bytes", t.getBytes());
        m.put("total", t.getTotal());
        m.put("percent", t.getPercent());
        m.put("speedBps", t.getSpeedBps());
        m.put("etaSec", t.getEtaSec());
        m.put("error", t.getError());
        m.put("targetDir", t.getTargetDir());
        m.put("agentReceived", t.isAgentReceived());
        m.put("running", !t.isTerminal());
        m.put("startedAt", t.getStartedAt());
        m.put("updatedAt", t.getUpdatedAt());
        m.put("finishedAt", t.getFinishedAt());
        return m;
    }
}