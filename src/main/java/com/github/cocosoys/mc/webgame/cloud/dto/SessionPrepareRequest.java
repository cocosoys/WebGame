package com.github.cocosoys.mc.webgame.cloud.dto;

import com.github.cocosoys.mc.webgame.cloud.Json;

/**
 * {@code session.prepare} v1：平台 → 云游戏设备的“准备一个会话”请求。
 *
 * <p>字段与顺序等同改造前 {@code CloudPlayService} 里手工拼出的 JSON，逐字节一致；
 * 区别只是现在有了类型，未来加字段（例如 {@code gameServer}）不会再靠字符串拼接。</p>
 */
public final class SessionPrepareRequest {

    public final String sessionId;
    public final String player;
    public final String clientVersion;
    public final String clientUrl;
    public final String clientSha256;
    public final String clientTargetDir;

    public SessionPrepareRequest(String sessionId, String player, String clientVersion,
                                 String clientUrl, String clientSha256, String clientTargetDir) {
        this.sessionId = nz(sessionId);
        this.player = nz(player);
        this.clientVersion = nz(clientVersion);
        this.clientUrl = nz(clientUrl);
        this.clientSha256 = nz(clientSha256);
        this.clientTargetDir = nz(clientTargetDir);
    }

    /** 保持改造前的转义范围：只有四个 client* 字段被转义，sessionId/player 原样输出。 */
    public String toJson() {
        return "{\"sessionId\":\"" + sessionId + "\",\"player\":\"" + player + "\""
                + ",\"clientVersion\":\"" + Json.escape(clientVersion) + "\""
                + ",\"clientUrl\":\"" + Json.escape(clientUrl) + "\""
                + ",\"clientSha256\":\"" + Json.escape(clientSha256) + "\""
                + ",\"clientTargetDir\":\"" + Json.escape(clientTargetDir) + "\"}";
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
