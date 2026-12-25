package com.github.cocosoys.mc.webgame.cloud.dto;

import com.github.cocosoys.mc.webgame.cloud.Json;

/**
 * {@code session.prepare} v1：平台 → 云游戏设备的“准备一个会话”请求。
 *
 * <p>字段与顺序等同改造前 {@code CloudPlayService} 里手工拼出的 JSON，逐字节一致；
 * 区别只是现在有了类型，未来加字段（例如 {@code gameServer}、{@code display*}）不会再靠
 * 字符串拼接。</p>
 */
public final class SessionPrepareRequest {

    public final String sessionId;
    public final String player;
    public final String clientVersion;
    public final String clientUrl;
    public final String clientSha256;
    public final String clientTargetDir;
    /** 玩家该连的 {@code host:port}，由发起这次会话的游戏服自己算（空 = 云机沿用配置）。 */
    public final String gameServer;
    /**
     * 显示参数片段（{@code "displayModel":"exclusive","displayWidth":0,...}），
     * 由 {@code CloudDisplayService#prepareJson} 生成；空 = 云机沿用上次/配置里的值。
     *
     * <p>用扁平键而不是嵌套对象，是为了让云机 agent 那边的 C# 解析保持"按名字取一个
     * 字符串"的老写法，不用引入嵌套 JSON 解析。语义上它们仍是一组，一起出现一起生效。</p>
     */
    public final String displayJson;
    /** 运行参数片段（javaMajor/heapMb/jvmArgs/gameArgs/optRenderDistance 等），不带前导逗号。 */
    public final String runtimeJson;

    public SessionPrepareRequest(String sessionId, String player, String clientVersion,
                                 String clientUrl, String clientSha256, String clientTargetDir,
                                 String gameServer, String displayJson) {
        this(sessionId, player, clientVersion, clientUrl, clientSha256, clientTargetDir,
                gameServer, displayJson, "");
    }

    public SessionPrepareRequest(String sessionId, String player, String clientVersion,
                                 String clientUrl, String clientSha256, String clientTargetDir,
                                 String gameServer, String displayJson, String runtimeJson) {
        this.sessionId = nz(sessionId);
        this.player = nz(player);
        this.clientVersion = nz(clientVersion);
        this.clientUrl = nz(clientUrl);
        this.clientSha256 = nz(clientSha256);
        this.clientTargetDir = nz(clientTargetDir);
        this.gameServer = nz(gameServer);
        this.displayJson = nz(displayJson).trim();
        this.runtimeJson = nz(runtimeJson).trim();
    }

    /** 保持改造前的转义范围：只有四个 client* 字段被转义，sessionId/player 原样输出。 */
    public String toJson() {
        String head = "{\"sessionId\":\"" + sessionId + "\",\"player\":\"" + player + "\""
                + ",\"clientVersion\":\"" + Json.escape(clientVersion) + "\""
                + ",\"clientUrl\":\"" + Json.escape(clientUrl) + "\""
                + ",\"clientSha256\":\"" + Json.escape(clientSha256) + "\""
                + ",\"clientTargetDir\":\"" + Json.escape(clientTargetDir) + "\""
                + ",\"gameServer\":\"" + Json.escape(gameServer) + "\"";
        StringBuilder sb = new StringBuilder(head);
        if (!displayJson.isEmpty()) {
            sb.append(',').append(displayJson);
        }
        if (!runtimeJson.isEmpty()) {
            sb.append(',').append(runtimeJson);
        }
        return sb.append('}').toString();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
