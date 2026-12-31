package com.github.cocosoys.mc.webgame.spring.entity.vo;

/**
 * 云游戏客户端列表行（GET /erp/cloud-clients/list）。
 */
public class CloudClientVo {

    private String id;
    private String name;
    /** 客户端入口路径（URL 或本地文件）。 */
    private String path;
    private String packageId;
    private String packageName;
    /** Minecraft 版本描述（自由文本）。 */
    private String mcVersion;
    private boolean enabled;
    /** 玩家选择页展示顺序（升序）。 */
    private int order;
    /** 是否为当前默认客户端。 */
    private boolean defaultVersion;
    /** url / local。 */
    private String source;
    private boolean missing;
    /** 客户端页面完整访问路径（/web/plugins/WebGame/cloud/&lt;id&gt;/）。 */
    private String pagePath;
    /**
     * 同端口转播前缀（/web/plugins/WebGame/cloud/&lt;id&gt;/live/），空串表示该条目未走同端口转播
     * （本地页面、老 SOYS jar、或管理员关闭了 cloud.same-port-relay）。
     */
    private String livePath;

    // ===== 运行态（前端展示用；密钥只给掩码） =====

    private String ip;
    private int port;
    /** 是否只提供 HTTPS（前端拿到后按 scheme 显示入口地址）。 */
    private boolean tls;
    /** 该设备证书是否已按设备 pin（true=探针只信任这张证书）。 */
    private boolean tlsCertPinned;
    /** 证书 DER SHA-256（小写十六进制；空=未 pin）。 */
    private String tlsCertSha256;
    /** 证书 Subject（排查/展示用）。 */
    private String tlsCertSubject;
    /** 证书到期时间（排查/展示用）。 */
    private String tlsCertExpiresAt;
    /** 拼接后的设备地址 ip:port（未配置为空）。 */
    private String address;
    /** online / offline / unknown / unauthorized。 */
    private String status;
    private String version;
    private long uptimeSeconds;
    private String lastReport;
    private String lastOk;
    private String lastCheck;
    private int failCount;
    private long latencyMs;
    /** 密钥掩码，如 ab12****89ef；未配置为空串。 */
    private String cloudKeyMasked;

    // ===== 别名 / 池 / 版本 / 更新 / 会话（ERP 列表展示与编辑用） =====

    /** 根路径门牌别名列表（规范化后；空 = 只能按 id 进入）。 */
    private java.util.List<String> aliases = new java.util.ArrayList<>();
    /** 逻辑池名（空 = 该机器自成一池，不参与池匹配）。 */
    private String pool = "";
    /** ERP 管理范围（纯过滤字段；空 = 未分配）。 */
    private String adminScope = "";
    /** 上一轮 /session/end 未被远端确认（删除/重启必须拒绝）。 */
    private boolean endUnconfirmed;
    /** 最近一次探测的原因（不可达异常 / HTTP 状态 / health.ok=false）。 */
    private String healthReason = "";
    /**
     * 云机上 {@code resources\game\minecraft\clients} 的绝对路径（health.paths.clients，#126）。
     *
     * <p>大包（实测 726MB）经 HTTP-over-MC 网关下发会被网关整包读进堆而 OOM 502，
     * 这时唯一可靠的办法是管理员自己把包拷进云机。要给"精确位置"就必须由云机报，
     * 所以这里原样转出，空串=云机没报（旧版本）或没探到。</p>
     */
    private String clientRoot = "";
    /** WebGame 期望的客户端包版本（config.yml 的 cloud.client-update.version）。 */
    private String expectedVersion = "";
    /**
     * 云机<b>实际</b>装着的客户端版本（来自 agent {@code /client/verify} 的 version，
     * 120 秒缓存）。空串 = 没探到（云机离线 / 还没装客户端 / 旧版 agent 不报）。
     *
     * <p>这个字段是 {@link #versionMatch} 的唯一依据。在此之前这里比的是
     * {@code CloudClient.version} —— 那是 <b>cloud-stream 服务自身的版本</b>
     * （0.4.1 之类），跟 Minecraft 客户端版本是两回事，于是 "1.20.1 ≠ 0.4.1"
     * 让每一行都显示"版本不一致"，管理员看多了就不再看这一列。</p>
     */
    private String clientVersion = "";
    /** 实际版本与期望版本是否一致（期望为空时视为一致；期望非空但实际未知时为 false，不制造「已对齐」假象）。 */
    private boolean versionMatch = true;
    /** 该机器当前是否被会话占用。 */
    private boolean busy;
    /** 包更新状态：{@code updating} / {@code error} / 空。 */
    private String updateState = "";
    /** 包更新失败的最近一次原因。 */
    private String updateError = "";
    /** 粗粒度阶段：queued/accepted/downloading/verifying/extracting/swapping/done/failed/idle。 */
    private String updatePhase = "";
    /** 下载百分比 0-100；非下载阶段沿用上一次的值。 */
    private int updatePercent;
    private long updateBytes;
    private long updateTotal;
    private long updateSpeedBps;
    private int updateEtaSec;
    /** 直链下载源 host（不带 query，避免把签名参数暴露到页面）。 */
    private String updateUrlHost = "";
    private long updateStartedAt;
    private long updateFinishedAt;

    public java.util.List<String> getAliases() {
        return aliases;
    }

    public void setAliases(java.util.List<String> aliases) {
        this.aliases = aliases == null ? new java.util.ArrayList<>() : aliases;
    }

    public String getPool() {
        return pool;
    }

    public void setPool(String pool) {
        this.pool = pool == null ? "" : pool;
    }

    public String getAdminScope() {
        return adminScope;
    }

    public void setAdminScope(String adminScope) {
        this.adminScope = adminScope == null ? "" : adminScope;
    }

    public boolean isEndUnconfirmed() {
        return endUnconfirmed;
    }

    public void setEndUnconfirmed(boolean endUnconfirmed) {
        this.endUnconfirmed = endUnconfirmed;
    }

    public String getHealthReason() {
        return healthReason;
    }

    public void setHealthReason(String healthReason) {
        this.healthReason = healthReason == null ? "" : healthReason;
    }

    public String getClientRoot() {
        return clientRoot;
    }

    public void setClientRoot(String clientRoot) {
        this.clientRoot = clientRoot == null ? "" : clientRoot;
    }

    public String getExpectedVersion() {
        return expectedVersion;
    }

    public void setExpectedVersion(String expectedVersion) {
        this.expectedVersion = expectedVersion == null ? "" : expectedVersion;
    }

    public String getClientVersion() {
        return clientVersion;
    }

    public void setClientVersion(String clientVersion) {
        this.clientVersion = clientVersion == null ? "" : clientVersion;
    }

    public boolean isVersionMatch() {
        return versionMatch;
    }

    public void setVersionMatch(boolean versionMatch) {
        this.versionMatch = versionMatch;
    }

    public boolean isBusy() {
        return busy;
    }

    public void setBusy(boolean busy) {
        this.busy = busy;
    }

    public String getUpdateState() {
        return updateState;
    }

    public void setUpdateState(String updateState) {
        this.updateState = updateState == null ? "" : updateState;
    }

    public String getUpdateError() {
        return updateError;
    }

    public void setUpdateError(String updateError) {
        this.updateError = updateError == null ? "" : updateError;
    }

    public String getUpdatePhase() {
        return updatePhase;
    }

    public void setUpdatePhase(String updatePhase) {
        this.updatePhase = updatePhase == null ? "" : updatePhase;
    }

    public int getUpdatePercent() {
        return updatePercent;
    }

    public void setUpdatePercent(int updatePercent) {
        this.updatePercent = Math.max(0, Math.min(100, updatePercent));
    }

    public long getUpdateBytes() {
        return updateBytes;
    }

    public void setUpdateBytes(long updateBytes) {
        this.updateBytes = updateBytes;
    }

    public long getUpdateTotal() {
        return updateTotal;
    }

    public void setUpdateTotal(long updateTotal) {
        this.updateTotal = updateTotal;
    }

    public long getUpdateSpeedBps() {
        return updateSpeedBps;
    }

    public void setUpdateSpeedBps(long updateSpeedBps) {
        this.updateSpeedBps = updateSpeedBps;
    }

    public int getUpdateEtaSec() {
        return updateEtaSec;
    }

    public void setUpdateEtaSec(int updateEtaSec) {
        this.updateEtaSec = updateEtaSec;
    }

    public String getUpdateUrlHost() {
        return updateUrlHost;
    }

    public void setUpdateUrlHost(String updateUrlHost) {
        this.updateUrlHost = updateUrlHost == null ? "" : updateUrlHost;
    }

    public long getUpdateStartedAt() {
        return updateStartedAt;
    }

    public void setUpdateStartedAt(long updateStartedAt) {
        this.updateStartedAt = updateStartedAt;
    }

    public long getUpdateFinishedAt() {
        return updateFinishedAt;
    }

    public void setUpdateFinishedAt(long updateFinishedAt) {
        this.updateFinishedAt = updateFinishedAt;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getPath() {
        return path;
    }

    public void setPath(String path) {
        this.path = path;
    }

    public String getPackageId() {
        return packageId == null ? "" : packageId;
    }

    public void setPackageId(String packageId) {
        this.packageId = packageId == null ? "" : packageId;
    }

    public String getPackageName() {
        return packageName == null ? "" : packageName;
    }

    public void setPackageName(String packageName) {
        this.packageName = packageName == null ? "" : packageName;
    }

    public String getMcVersion() {
        return mcVersion;
    }

    public void setMcVersion(String mcVersion) {
        this.mcVersion = mcVersion;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getOrder() {
        return order;
    }

    public void setOrder(int order) {
        this.order = order;
    }

    public boolean isDefaultVersion() {
        return defaultVersion;
    }

    public void setDefaultVersion(boolean defaultVersion) {
        this.defaultVersion = defaultVersion;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public boolean isMissing() {
        return missing;
    }

    public void setMissing(boolean missing) {
        this.missing = missing;
    }

    public String getPagePath() {
        return pagePath;
    }

    public void setPagePath(String pagePath) {
        this.pagePath = pagePath;
    }

    public String getLivePath() {
        return livePath;
    }

    public void setLivePath(String livePath) {
        this.livePath = livePath;
    }

    public String getIp() {
        return ip;
    }

    public void setIp(String ip) {
        this.ip = ip;
    }

    public int getPort() {
        return port;
    }

    public void setPort(int port) {
        this.port = port;
    }

    public boolean isTls() {
        return tls;
    }

    public void setTls(boolean tls) {
        this.tls = tls;
    }

    public boolean isTlsCertPinned() {
        return tlsCertPinned;
    }

    public void setTlsCertPinned(boolean tlsCertPinned) {
        this.tlsCertPinned = tlsCertPinned;
    }

    public String getTlsCertSha256() {
        return tlsCertSha256;
    }

    public void setTlsCertSha256(String tlsCertSha256) {
        this.tlsCertSha256 = tlsCertSha256 == null ? "" : tlsCertSha256;
    }

    public String getTlsCertSubject() {
        return tlsCertSubject;
    }

    public void setTlsCertSubject(String tlsCertSubject) {
        this.tlsCertSubject = tlsCertSubject == null ? "" : tlsCertSubject;
    }

    public String getTlsCertExpiresAt() {
        return tlsCertExpiresAt;
    }

    public void setTlsCertExpiresAt(String tlsCertExpiresAt) {
        this.tlsCertExpiresAt = tlsCertExpiresAt == null ? "" : tlsCertExpiresAt;
    }

    public String getAddress() {
        return address;
    }

    public void setAddress(String address) {
        this.address = address;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    public long getUptimeSeconds() {
        return uptimeSeconds;
    }

    public void setUptimeSeconds(long uptimeSeconds) {
        this.uptimeSeconds = uptimeSeconds;
    }

    public String getLastReport() {
        return lastReport;
    }

    public void setLastReport(String lastReport) {
        this.lastReport = lastReport;
    }

    public String getLastOk() {
        return lastOk;
    }

    public void setLastOk(String lastOk) {
        this.lastOk = lastOk;
    }

    public String getLastCheck() {
        return lastCheck;
    }

    public void setLastCheck(String lastCheck) {
        this.lastCheck = lastCheck;
    }

    public int getFailCount() {
        return failCount;
    }

    public void setFailCount(int failCount) {
        this.failCount = failCount;
    }

    public long getLatencyMs() {
        return latencyMs;
    }

    public void setLatencyMs(long latencyMs) {
        this.latencyMs = latencyMs;
    }

    public String getCloudKeyMasked() {
        return cloudKeyMasked;
    }

    public void setCloudKeyMasked(String cloudKeyMasked) {
        this.cloudKeyMasked = cloudKeyMasked;
    }

    /**
     * 云机绑定台账里与这台设备同一条记录（按"主机:端口"匹配），未绑定为 null。
     *
     * <p>绑定归属由后端算好再下发，而不是让前端拿两份地址（设备记录是裸
     * {@code host:port}、台账是完整 URL）自己比 —— 两边一有偏差页面就会
     * 出现"台账里有、列表却显示未绑定"的假阴性。
     */
    private java.util.Map<String, Object> binding;

    public java.util.Map<String, Object> getBinding() {
        return binding;
    }

    public void setBinding(java.util.Map<String, Object> binding) {
        this.binding = binding;
    }
}
