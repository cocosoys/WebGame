package com.github.cocosoys.mc.webgame.spring.entity;

import com.dlz.db.annotation.IdType;
import com.dlz.db.annotation.TableField;
import com.dlz.db.annotation.TableId;
import com.dlz.db.annotation.TableName;

/**
 * 云机制品下发任务（服务端权威）。
 *
 * <p>无论是 Java 运行时还是云游戏客户端包，只要是从 WebGame 本机推送文件到云机 agent，
 * 都由一条任务记录驱动：{@code queued → uploading → verifying → installing → done|failed}。
 * 服务端保存最后一次状态，前端轮询任务而不是直接问云机；服务端重启后未完成任务会明确标成失败。</p>
 */
@TableName("cloud-deploy-tasks")
public class CloudDeployTask {

    public static final String KIND_JAVA = "java";
    public static final String KIND_CLIENT = "client";

    public static final String STATE_QUEUED = "queued";
    public static final String STATE_UPLOADING = "uploading";
    public static final String STATE_DOWNLOADING = "downloading";
    public static final String STATE_VERIFYING = "verifying";
    public static final String STATE_INSTALLING = "installing";
    public static final String STATE_DONE = "done";
    public static final String STATE_FAILED = "failed";

    /** 方案 A：服务端经 8090 流式推送到云机。 */
    public static final String MODE_PUSH = "push";
    /** 方案 B：签发临时下载链接，由云机反向拉取。 */
    public static final String MODE_TEMP_URL = "temp-url";

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("client_id")
    private String clientId = "";

    /** java / client */
    private String kind = "";

    /** push（服务端推送 / 外链直连）或 temp-url（临时下载链接） */
    private String mode = MODE_PUSH;

    /** 临时下载链接过期时间（epoch 毫秒，仅 temp-url 模式有值）。 */
    @TableField("link_expires_at")
    private long linkExpiresAt;

    @TableField("package_id")
    private String packageId = "";

    @TableField("package_name")
    private String packageName = "";

    private String version = "";

    @TableField("java_major")
    private int javaMajor;

    @TableField("target_dir")
    private String targetDir = "";

    /** 相对 packages/ 的文件路径，仅用于审计。 */
    private String file = "";

    private String sha256 = "";

    /** 文件总字节数。 */
    private long total;

    private String state = STATE_QUEUED;

    /** 当前子阶段说明（如“解压中”“切换目录”），给人看。 */
    private String detail = "";

    private long bytes;

    private int percent;

    @TableField("speed_bps")
    private long speedBps;

    @TableField("eta_sec")
    private int etaSec;

    private String error = "";

    /** 云机 agent 是否已接收完整文件并通过 SHA-256 校验。 */
    @TableField("agent_received")
    private boolean agentReceived;

    @TableField("agent_ip")
    private String agentIp = "";

    @TableField("started_at")
    private String startedAt = "";

    @TableField("updated_at")
    private String updatedAt = "";

    @TableField("finished_at")
    private String finishedAt = "";

    public CloudDeployTask copy() {
        CloudDeployTask c = new CloudDeployTask();
        c.id = id;
        c.clientId = clientId;
        c.kind = kind;
        c.mode = mode;
        c.linkExpiresAt = linkExpiresAt;
        c.packageId = packageId;
        c.packageName = packageName;
        c.version = version;
        c.javaMajor = javaMajor;
        c.targetDir = targetDir;
        c.file = file;
        c.sha256 = sha256;
        c.total = total;
        c.state = state;
        c.detail = detail;
        c.bytes = bytes;
        c.percent = percent;
        c.speedBps = speedBps;
        c.etaSec = etaSec;
        c.error = error;
        c.agentReceived = agentReceived;
        c.agentIp = agentIp;
        c.startedAt = startedAt;
        c.updatedAt = updatedAt;
        c.finishedAt = finishedAt;
        return c;
    }

    public boolean isTerminal() {
        return STATE_DONE.equals(state) || STATE_FAILED.equals(state);
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getClientId() { return clientId == null ? "" : clientId; }
    public void setClientId(String clientId) { this.clientId = clientId == null ? "" : clientId.trim(); }

    public String getKind() { return kind == null ? "" : kind; }
    public void setKind(String kind) { this.kind = kind == null ? "" : kind.trim(); }

    public String getMode() { return mode == null || mode.isEmpty() ? MODE_PUSH : mode; }
    public void setMode(String mode) { this.mode = mode == null ? MODE_PUSH : mode.trim(); }

    public long getLinkExpiresAt() { return linkExpiresAt; }
    public void setLinkExpiresAt(long linkExpiresAt) { this.linkExpiresAt = Math.max(0, linkExpiresAt); }

    public String getPackageId() { return packageId == null ? "" : packageId; }
    public void setPackageId(String packageId) { this.packageId = packageId == null ? "" : packageId.trim(); }

    public String getPackageName() { return packageName == null ? "" : packageName; }
    public void setPackageName(String packageName) { this.packageName = packageName == null ? "" : packageName; }

    public String getVersion() { return version == null ? "" : version; }
    public void setVersion(String version) { this.version = version == null ? "" : version; }

    public int getJavaMajor() { return javaMajor; }
    public void setJavaMajor(int javaMajor) { this.javaMajor = javaMajor; }

    public String getTargetDir() { return targetDir == null ? "" : targetDir; }
    public void setTargetDir(String targetDir) { this.targetDir = targetDir == null ? "" : targetDir; }

    public String getFile() { return file == null ? "" : file; }
    public void setFile(String file) { this.file = file == null ? "" : file; }

    public String getSha256() { return sha256 == null ? "" : sha256; }
    public void setSha256(String sha256) { this.sha256 = sha256 == null ? "" : sha256; }

    public long getTotal() { return total; }
    public void setTotal(long total) { this.total = Math.max(0, total); }

    public String getState() { return state == null ? STATE_QUEUED : state; }
    public void setState(String state) { this.state = state == null ? STATE_QUEUED : state; }

    public String getDetail() { return detail == null ? "" : detail; }
    public void setDetail(String detail) { this.detail = detail == null ? "" : detail; }

    public long getBytes() { return bytes; }
    public void setBytes(long bytes) { this.bytes = Math.max(0, bytes); }

    public int getPercent() { return percent; }
    public void setPercent(int percent) { this.percent = Math.max(0, Math.min(100, percent)); }

    public long getSpeedBps() { return speedBps; }
    public void setSpeedBps(long speedBps) { this.speedBps = Math.max(0, speedBps); }

    public int getEtaSec() { return etaSec; }
    public void setEtaSec(int etaSec) { this.etaSec = Math.max(0, etaSec); }

    public String getError() { return error == null ? "" : error; }
    public void setError(String error) { this.error = error == null ? "" : error; }

    public boolean isAgentReceived() { return agentReceived; }
    public void setAgentReceived(boolean agentReceived) { this.agentReceived = agentReceived; }

    public String getAgentIp() { return agentIp == null ? "" : agentIp; }
    public void setAgentIp(String agentIp) { this.agentIp = agentIp == null ? "" : agentIp; }

    public String getStartedAt() { return startedAt == null ? "" : startedAt; }
    public void setStartedAt(String startedAt) { this.startedAt = startedAt == null ? "" : startedAt; }

    public String getUpdatedAt() { return updatedAt == null ? "" : updatedAt; }
    public void setUpdatedAt(String updatedAt) { this.updatedAt = updatedAt == null ? "" : updatedAt; }

    public String getFinishedAt() { return finishedAt == null ? "" : finishedAt; }
    public void setFinishedAt(String finishedAt) { this.finishedAt = finishedAt == null ? "" : finishedAt; }
}