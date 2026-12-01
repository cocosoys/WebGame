package com.github.cocosoys.mc.webgame.spring.entity.vo;

/**
 * WS 会话行（GET /erp/session/list）。
 */
public class WebGameSessionVo {

    /** 会话标识（Netty channel 短 ID）。 */
    private String sessionId;
    /** EaglerX 登录用户名（握手前为空）。 */
    private String username;
    /** 离线 UUID（握手后才有值）。 */
    private String uuid;
    /**
     * 用户 IP：eagler 是 WSS 的 TCP 源地址，云游戏是"点开这台机器的浏览器"的源地址。
     * <p>云游戏这里<b>不放云机地址</b>——云机 IP 只能说明是哪台机器，说明不了谁在用；
     * 拿不到就给空串，前端显示“—”。</p>
     */
    private String ip;
    /** 归属的客户端版本 id（/eagler/&lt;id&gt; 或 Referer 兜底）。 */
    private String clientId;
    /** 客户端类型：eagler / cloud。 */
    private String clientType;
    /** 客户端展示名称（eagler 版本名或云游戏客户端名称）。 */
    private String clientName;
    /** EaglerX 协商后的客户端协议版本（3/4，未协商为 0）。 */
    private int protocolVersion;
    /** 是否已进入游戏（PLAY 阶段 / 云游戏会话"已确认进服"）。 */
    private boolean playing;
    /** 云游戏会话阶段（workspace/jvm/join/screen；eagler 会话为空）。 */
    private String stage;
    /** 连接建立时间（epoch millis）。 */
    private long connectedAt;
    /** 已保持连接秒数。 */
    private long durationSeconds;

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getUuid() {
        return uuid;
    }

    public void setUuid(String uuid) {
        this.uuid = uuid;
    }

    public String getIp() {
        return ip;
    }

    public void setIp(String ip) {
        this.ip = ip;
    }

    public String getClientId() {
        return clientId;
    }

    public void setClientId(String clientId) {
        this.clientId = clientId;
    }

    public String getClientType() {
        return clientType;
    }

    public void setClientType(String clientType) {
        this.clientType = clientType;
    }

    public String getClientName() {
        return clientName;
    }

    public void setClientName(String clientName) {
        this.clientName = clientName;
    }

    public int getProtocolVersion() {
        return protocolVersion;
    }

    public void setProtocolVersion(int protocolVersion) {
        this.protocolVersion = protocolVersion;
    }

    public boolean isPlaying() {
        return playing;
    }

    public void setPlaying(boolean playing) {
        this.playing = playing;
    }

    public String getStage() {
        return stage;
    }

    public void setStage(String stage) {
        this.stage = stage;
    }

    public long getConnectedAt() {
        return connectedAt;
    }

    public void setConnectedAt(long connectedAt) {
        this.connectedAt = connectedAt;
    }

    public long getDurationSeconds() {
        return durationSeconds;
    }

    public void setDurationSeconds(long durationSeconds) {
        this.durationSeconds = durationSeconds;
    }
}
