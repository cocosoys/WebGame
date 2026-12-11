package com.github.cocosoys.mc.webgame.web.ws;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.util.ReferenceCountUtil;

import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * WebSocket 帧处理器：接管已判定为 {@code Upgrade: websocket} 的连接。
 *
 * <ol>
 *   <li>收到 Upgrade 请求后回 101（Sec-WebSocket-Accept）；</li>
 *   <li>解码 RFC6455 帧；ping→pong、close→回显并清理、binary→EaglerX 握手/PLAY 透传；</li>
 *   <li>EaglerX 握手状态机（CLIENT_VERSION→SERVER_VERSION→REQUEST_LOGIN→ALLOW_LOGIN→
 *       PROFILE_DATA→FINISH_LOGIN→SERVER_FINISH_LOGIN）；</li>
 *   <li>FINISH_LOGIN 后创建 {@link McLoopbackClient}，WS 二进制帧 ⇄ MC 包双向透传。</li>
 * </ol>
 */
public final class WsFrameHandler extends SimpleChannelInboundHandler<ByteBuf> {

    private static final Logger LOG = Logger.getLogger(WsFrameHandler.class.getName());

    private final WsGateway gateway;
    private final String wsPath;
    private final NioEventLoopGroup loopbackGroup;
    /** 归属的客户端版本 id（WS 子路径 /eagler/&lt;id&gt; 或 Referer 兜底）。 */
    private final String clientId;

    private final ByteBuf frameBuffer = Unpooled.buffer(4096);
    private boolean httpParsed = false;
    private boolean handshakeStarted = false;

    private int clientProtocolVersion = 3;
    private String username;
    private java.util.UUID offlineUuid;
    /** 来源 IP（设备维度，用于 max-connections-per-device 限制）。 */
    private volatile String deviceIp = "unknown";
    /** 连接建立时刻（epoch millis），供 ERP 会话列表计算在线时长。 */
    private volatile long connectedAtMillis;
    /** 会话短 ID（Netty channel id），供 ERP 会话列表标识。 */
    private volatile String sessionId = "";

    /** PLAY 阶段：true 后二进制帧直接透传回环。 */
    private volatile boolean playing = false;
    private volatile McLoopbackClient loopback;
    /** cleanup 幂等标记：exceptionCaught 与 channelInactive 可能先后触发。 */
    private boolean cleaned;

    /** close reason 前缀：会话已真正结束（进过游戏）→ 网页回选择界面。 */
    private static final String REASON_END = "WG_END ";
    /** close reason 前缀：登录前失败/被拒 → 网页只报错、不跳转。 */
    private static final String REASON_FAIL = "WG_FAIL ";

    public WsFrameHandler(WsGateway gateway, String wsPath, NioEventLoopGroup loopbackGroup, String clientId) {
        this.gateway = gateway;
        this.wsPath = wsPath;
        this.loopbackGroup = loopbackGroup;
        this.clientId = clientId == null || clientId.isEmpty() ? gateway.getBuiltinClientId() : clientId;
    }

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) {
        connectedAtMillis = System.currentTimeMillis();
        try {
            sessionId = ctx.channel().id().asShortText();
        } catch (Throwable ignored) {
        }
        try {
            if (ctx.channel().remoteAddress() instanceof java.net.InetSocketAddress) {
                deviceIp = ((java.net.InetSocketAddress) ctx.channel().remoteAddress())
                        .getAddress().getHostAddress();
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void channelRead0(ChannelHandlerContext ctx, ByteBuf msg) {
        frameBuffer.writeBytes(msg);
        processBuffer(ctx);
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        cleanup(ctx);
        ctx.fireChannelInactive();
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        LOG.log(Level.FINE, "ws frame handler error: " + cause);
        cleanup(ctx);
        ctx.close();
    }

    private void processBuffer(ChannelHandlerContext ctx) {
        while (frameBuffer.isReadable()) {
            if (!httpParsed) {
                if (!parseAndRespondUpgrade(ctx)) {
                    return; // 等更多数据或已处理
                }
                httpParsed = true;
                removeMcReadTimeout(ctx);
                // 升级成功即登记会话（握手阶段也可见，便于 ERP 排查连不上/卡握手问题）
                gateway.addSession(ctx.channel(), this);
                continue;
            }
            EaglerXProtocol.WsFrame frame = EaglerXProtocol.decodeFrame(frameBuffer);
            if (frame == null) {
                return; // 帧不完整，等待更多数据
            }
            handleFrame(ctx, frame);
        }
    }

    // ===== HTTP 升级 =====

    /** 解析 Upgrade 请求并回 101；请求不完整返回 false（等更多数据）。 */
    private boolean parseAndRespondUpgrade(ChannelHandlerContext ctx) {
        String head = frameBuffer.toString(java.nio.charset.StandardCharsets.US_ASCII);
        int headerEnd = head.indexOf("\r\n\r\n");
        if (headerEnd < 0) {
            if (frameBuffer.readableBytes() > 16384) {
                ctx.close();
            }
            return false;
        }
        String key = null;
        String[] lines = head.split("\r\n");
        if (lines.length > 0 && !lines[0].startsWith("GET ")) {
            ctx.close();
            return false;
        }
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            int c = line.indexOf(':');
            if (c <= 0) {
                continue;
            }
            String name = line.substring(0, c).trim().toLowerCase();
            String value = line.substring(c + 1).trim();
            if ("sec-websocket-key".equals(name)) {
                key = value;
            }
        }
        if (key == null || key.isEmpty()) {
            ctx.close();
            return false;
        }
        // 消费 HTTP 头（含 \r\n\r\n），剩余即 WS 帧
        frameBuffer.skipBytes(headerEnd + 4);
        ctx.writeAndFlush(EaglerXProtocol.build101Response(key)).addListener(f -> {
            if (!f.isSuccess()) {
                gateway.getPlugin().getLogger().warning("[WSS] 101 写入失败: " + f.cause());
            }
        });
        return true;
    }

    // ===== WS 帧处理 =====

    /**
     * WS 升级成功后，移除 craftbukkit 对该连接挂载的 ReadTimeoutHandler（名称 "timeout"）。
     * 原因：WS 连接的 MC 字节流由 WebGame 消费转发，craftbukkit 的 NetworkManager 在
     * 该连接上 30 秒读不到任何 MC 数据，ReadTimeoutHandler 会关闭连接（表现：约 30 秒
     * 整断线）。移除后该连接由 WebGame 全权管理。
     */
    private void removeMcReadTimeout(ChannelHandlerContext ctx) {
        try {
            io.netty.channel.ChannelPipeline cp = ctx.pipeline();
            io.netty.channel.ChannelHandler h = cp.get("timeout");
            if (h != null) {
                cp.remove(h);
            }
        } catch (Throwable t) {
            LOG.log(Level.FINE, "remove timeout handler failed: " + t);
        }
    }

    private void handleFrame(ChannelHandlerContext ctx, EaglerXProtocol.WsFrame frame) {
        switch (frame.opcode) {
            case EaglerXProtocol.WS_BINARY:
                if (!playing) {
                    handleHandshake(ctx, frame.payload);
                } else {
                    forwardToLoopback(frame.payload);
                }
                return;
            case EaglerXProtocol.WS_TEXT:
                // Eaglercraft 客户端极少发 text；忽略
                return;
            case EaglerXProtocol.WS_PING:
                ctx.writeAndFlush(EaglerXProtocol.encodeFrame(EaglerXProtocol.WS_PONG, frame.payload));
                return;
            case EaglerXProtocol.WS_PONG:
                return;
            case EaglerXProtocol.WS_CLOSE:
                ctx.writeAndFlush(EaglerXProtocol.encodeFrame(EaglerXProtocol.WS_CLOSE, frame.payload));
                cleanup(ctx);
                ctx.close();
                return;
            default:
                ctx.close();
        }
    }

    // ===== EaglerX 握手 =====

    private void handleHandshake(ChannelHandlerContext ctx, byte[] payload) {
        ByteBuf buf = Unpooled.wrappedBuffer(payload);
        try {
            if (!buf.isReadable()) {
                return;
            }
            int op = buf.getUnsignedByte(buf.readerIndex());
            switch (op) {
                case EaglerXProtocol.CLIENT_VERSION: {
                    if (handshakeStarted) {
                        return;
                    }
                    handshakeStarted = true;
                    buf.skipBytes(1);
                    EaglerXProtocol.ClientVersion cv = EaglerXProtocol.parseClientVersion(buf);
                    if (cv == null) {
                        sendErrorClose(ctx, "Invalid client version");
                        return;
                    }
                    int[] neg = EaglerXProtocol.negotiate(cv, gateway.isAllowV3(), gateway.isAllowV4(),
                            gateway.getMinMcProtocol(), gateway.getMaxMcProtocol());
                    gateway.getPlugin().getLogger().info("EaglerX CLIENT_VERSION brand=" + cv.brand
                            + " ver=" + cv.version + " authUser=" + cv.authUsername
                            + " prot=" + java.util.Arrays.toString(cv.protVersions));
                    if (neg == null) {
                        byte[] mm = EaglerXProtocol.buildVersionMismatch(gateway.isAllowV3(), gateway.isAllowV4(),
                                gateway.getMinMcProtocol(), gateway.getMaxMcProtocol(), "Unsupported Client Version");
                        ctx.writeAndFlush(EaglerXProtocol.encodeFrame(EaglerXProtocol.WS_BINARY, mm));
                        cleanup(ctx);
                        ctx.close();
                        return;
                    }
                    clientProtocolVersion = neg[0];
                    int gameProtocol = neg[1];
                    byte[] sv = EaglerXProtocol.buildServerVersion(clientProtocolVersion, gameProtocol,
                            gateway.getServerBrand(), gateway.getServerVersion());
                    ctx.writeAndFlush(EaglerXProtocol.encodeFrame(EaglerXProtocol.WS_BINARY, sv));
                    return;
                }
                case EaglerXProtocol.CLIENT_REQUEST_LOGIN: {
                    if (!handshakeStarted) {
                        return;
                    }
                    buf.skipBytes(1);
                    EaglerXProtocol.RequestLogin rl = EaglerXProtocol.parseRequestLogin(buf, clientProtocolVersion);
                    if (rl == null) {
                        sendErrorClose(ctx, "Invalid login request");
                        return;
                    }
                    String name = rl.username;
                    if (name == null || !name.matches("[A-Za-z0-9_]+") || name.length() < 3 || name.length() > 16) {
                        byte[] deny = EaglerXProtocol.buildDenyLogin(name == null ? "" : name,
                                "Invalid username");
                        ctx.writeAndFlush(EaglerXProtocol.encodeFrame(EaglerXProtocol.WS_BINARY, deny));
                        cleanup(ctx);
                        ctx.close();
                        return;
                    }
                    username = name;
                    offlineUuid = EaglerXProtocol.offlineUuid(username);
                    gateway.getPlugin().getLogger().info("EaglerX REQUEST_LOGIN user=" + username
                            + " server=" + rl.server + " -> offline uuid " + offlineUuid);
                    byte[] allow = EaglerXProtocol.buildAllowLogin(username, offlineUuid);
                    ctx.writeAndFlush(EaglerXProtocol.encodeFrame(EaglerXProtocol.WS_BINARY, allow));
                    return;
                }
                case EaglerXProtocol.CLIENT_PROFILE_DATA: {
                    if (!handshakeStarted || username == null) {
                        return;
                    }
                    buf.skipBytes(1);
                    EaglerXProtocol.skipProfileData(buf); // 忽略内容
                    return;
                }
                case EaglerXProtocol.CLIENT_FINISH_LOGIN: {
                    if (!handshakeStarted || username == null) {
                        return;
                    }
                    // 同一设备（按来源 IP）并发进服限制：超过 max-connections-per-device 拒绝
                    if (!gateway.tryAcquireDeviceSlot(deviceIp)) {
                        gateway.getPlugin().getLogger().info("EaglerX 设备限制拒绝 user=" + username
                                + " ip=" + deviceIp + " 超过每设备上限 " + gateway.getMaxConnectionsPerDevice());
                        sendErrorClose(ctx, "本设备同时进入游戏的浏览器已达上限");
                        return;
                    }
                    // 同名冲突：服务器已有同名在线玩家则拒绝，避免 craftbukkit 踢掉先登录者
                    try {
                        boolean nameOnline = false;
                        for (org.bukkit.entity.Player p : com.github.cocosoys.mc.webgame.util.OnlinePlayers.get()) {
                            if (p.getName().equalsIgnoreCase(username)) {
                                nameOnline = true;
                                break;
                            }
                        }
                        if (nameOnline) {
                            gateway.releaseDeviceSlot(deviceIp);
                            gateway.getPlugin().getLogger().info("EaglerX 同名拒绝 user=" + username
                                    + " 该玩家已在线");
                            sendErrorClose(ctx, "该玩家已在线，请更换用户名");
                            return;
                        }
                    } catch (Throwable t) {
                        // Bukkit 查询失败不阻断进服
                    }
                    byte[] fin = new byte[]{EaglerXProtocol.SERVER_FINISH_LOGIN};
                    ctx.writeAndFlush(EaglerXProtocol.encodeFrame(EaglerXProtocol.WS_BINARY, fin));
                    playing = true;
                    startLoopback(ctx);
                    return;
                }
                default:
                    sendErrorClose(ctx, "Unknown packet #" + op);
            }
        } finally {
            buf.release();
        }
    }

    private void startLoopback(ChannelHandlerContext ctx) {
        String name = username;
        if (name == null || name.isEmpty()) {
            name = "WebPlayer";
        }
        final String finalName = name;
        McLoopbackClient mc = new McLoopbackClient(loopbackGroup,
                gateway.getLoopbackHost(), gateway.getLoopbackPort(), finalName,
                new McLoopbackClient.Listener() {
                    @Override
                    public void onPlay() {
                        // 登录成功，保持透传
                    }

                    @Override
                    public void onDisconnect(String reason) {
                        String msg = reason == null ? "Disconnected" : reason;
                        gateway.getPlugin().getLogger().info("回环登录被拒 " + finalName + ": " + msg);
                        sendWsClose(ctx, 1011, REASON_FAIL + msg);
                        cleanup(ctx);
                        ctx.close();
                    }

                    @Override
                    public void onEncryptionRequired() {
                        gateway.getPlugin().getLogger().warning(
                                "回环服务器要求正版验证（online-mode=true），离线登录无法完成 " + finalName);
                        sendWsClose(ctx, 1011, REASON_FAIL + "服务器要求正版登录（online-mode），请配置 offline-mode=true");
                        cleanup(ctx);
                        ctx.close();
                    }

                    @Override
                    public void onSessionEnd(String reason) {
                        if (cleaned) {
                            return;
                        }
                        String msg = (reason == null || reason.trim().isEmpty())
                                ? "你已离开服务器" : reason.trim();
                        // 已经真正进入游戏 → WG_END，页面据此回到选择界面；否则仍按失败处理，保留现场。
                        boolean ended = playing;
                        gateway.getPlugin().getLogger().info("EaglerX 会话结束 user=" + finalName
                                + " playing=" + ended + " reason=" + msg);
                        sendWsClose(ctx, ended ? 1000 : 1011, (ended ? REASON_END : REASON_FAIL) + msg);
                        cleanup(ctx);
                        ctx.close();
                    }

                    @Override
                    public void onPacket(byte[] packet) {
                        ctx.writeAndFlush(EaglerXProtocol.encodeFrame(EaglerXProtocol.WS_BINARY, packet));
                    }
                });
        loopback = mc;
        mc.connect();
    }

    private void forwardToLoopback(byte[] payload) {
        McLoopbackClient mc = loopback;
        if (mc != null) {
            mc.sendToServer(payload);
        }
    }

    // ===== 工具 =====

    private void sendErrorClose(ChannelHandlerContext ctx, String msg) {
        byte[] err = new byte[2 + msg.length()];
        err[0] = (byte) EaglerXProtocol.SERVER_ERROR;
        err[1] = (byte) msg.length();
        System.arraycopy(msg.getBytes(java.nio.charset.StandardCharsets.US_ASCII), 0, err, 2, msg.length());
        ctx.writeAndFlush(EaglerXProtocol.encodeFrame(EaglerXProtocol.WS_BINARY, err));
        cleanup(ctx);
        ctx.close();
    }

    /**
     * WS close 帧。reason 用前缀告诉网页该做什么：
     * <ul>
     *   <li>{@code WG_END}：会话已经真正结束（进过游戏后被踢/服务器停服/主动断开）→ 网页回选择界面；</li>
     *   <li>{@code WG_FAIL}：登录前就失败或被拒 → 网页只显示错误，不自动跳转，保留现场便于排查。</li>
     * </ul>
     */
    private void sendWsClose(ChannelHandlerContext ctx, int code, String reason) {
        try {
            if (!ctx.channel().isActive()) {
                return;
            }
            byte[] reasonBytes = utf8Cut(reason, 123);
            byte[] closePayload = new byte[2 + reasonBytes.length];
            closePayload[0] = (byte) ((code >> 8) & 0xFF);
            closePayload[1] = (byte) (code & 0xFF);
            System.arraycopy(reasonBytes, 0, closePayload, 2, reasonBytes.length);
            ctx.writeAndFlush(EaglerXProtocol.encodeFrame(EaglerXProtocol.WS_CLOSE, closePayload));
        } catch (Exception e) {
            ctx.writeAndFlush(EaglerXProtocol.encodeFrame(EaglerXProtocol.WS_CLOSE, new byte[0]));
        }
    }

    /** 按 UTF-8 边界把文本截到 max 字节以内（close reason 上限 123 字节，中文 3 字节/字）。 */
    private static byte[] utf8Cut(String text, int max) {
        byte[] all = (text == null ? "" : text).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (all.length <= max) {
            return all;
        }
        int end = max;
        while (end > 0 && (all[end] & 0xC0) == 0x80) {
            end--;
        }
        byte[] cut = new byte[end];
        System.arraycopy(all, 0, cut, 0, end);
        return cut;
    }

    // ===== ERP 会话快照（只读 getter） =====

    public String getSessionId() {
        return sessionId == null ? "" : sessionId;
    }

    public String getUsername() {
        return username;
    }

    public java.util.UUID getOfflineUuid() {
        return offlineUuid;
    }

    public String getDeviceIp() {
        return deviceIp;
    }

    /** 归属的客户端版本 id（/eagler/&lt;id&gt; 或 Referer 兜底，无法判定时为内置版本）。 */
    public String getClientId() {
        return clientId;
    }

    /** 握手前返回 0，避免把默认值误报为已协商版本。 */
    public int getClientProtocolVersion() {
        return handshakeStarted ? clientProtocolVersion : 0;
    }

    public boolean isPlaying() {
        return playing;
    }

    public long getConnectedAtMillis() {
        return connectedAtMillis;
    }

    private synchronized void cleanup(ChannelHandlerContext ctx) {
        if (cleaned) {
            return;
        }
        cleaned = true;
        McLoopbackClient mc = loopback;
        if (mc != null) {
            mc.close();
            loopback = null;
        }
        if (frameBuffer.refCnt() > 0) {
            ReferenceCountUtil.safeRelease(frameBuffer);
        }
        if (playing && deviceIp != null) {
            gateway.releaseDeviceSlot(deviceIp);
        }
        gateway.removeSession(this);
    }
}
