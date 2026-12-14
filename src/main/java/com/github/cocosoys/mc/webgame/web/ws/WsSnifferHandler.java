package com.github.cocosoys.mc.webgame.web.ws;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.util.ReferenceCountUtil;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 连接嗅探器：位于 SOYSHTTPOverMC 嗅探器之前（WsGateway addFirst）。
 *
 * <p>分类规则（每个 HTTP 请求裁决一次，而非仅首包）：</p>
 * <ul>
 *   <li>{@code GET ... Upgrade: websocket} 且路径为 WS 路径 → 接管：
 *       移除自身、插入 {@link WsFrameHandler}、重放缓冲；</li>
 *   <li>普通 HTTP 请求 → 放行但<b>保留自身</b>（keep-alive 连接上的后续
 *       升级请求仍能被接管）；</li>
 *   <li>TLS ClientHello → 放行但<b>保留自身</b>：SOYS 在管道最前插入
 *       SslHandler 就地解密，本嗅探器随后能看到解密后的 HTTP/WS 请求；</li>
 *   <li>非 HTTP 且非 TLS（MC 流量）→ 一次性放行并移除自身。</li>
 * </ul>
 */
public final class WsSnifferHandler extends ChannelInboundHandlerAdapter {

    private static final Logger LOG = Logger.getLogger(WsSnifferHandler.class.getName());

    /**
     * 已打过 WARN 的拒绝/回退键。每个连接都会新建一个嗅探器实例，所以缓存必须
     * 是静态的：同一个老页面反复重连时只留一条 WARN，之后降到 FINE，不刷屏。
     */
    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();

    /** 同一键只打一次 WARN，之后降到 FINE（保留可追溯性又不淹没日志）。 */
    private static void warnOnce(String key, Level level, String message) {
        if (WARNED.add(key)) {
            LOG.log(level, message);
        } else {
            LOG.log(Level.FINE, message);
        }
    }

    private final WsGateway gateway;
    private ByteBuf buffer;
    private boolean decided = false;

    public WsSnifferHandler(WsGateway gateway) {
        this.gateway = gateway;
    }

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) {
        buffer = ctx.alloc().buffer(1024);
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        if (decided) {
            ctx.fireChannelRead(msg);
            return;
        }
        if (!(msg instanceof ByteBuf)) {
            ctx.fireChannelRead(msg);
            return;
        }
        ByteBuf in = (ByteBuf) msg;
        buffer.writeBytes(in);
        in.release();

        if (!decided) {
            decide(ctx);
        }
    }

    private void decide(ChannelHandlerContext ctx) {
        int len = buffer.readableBytes();
        if (len == 0) {
            return;
        }
        // TLS ClientHello：不能在这里放行并移除自身。SOYS 会在管道最前插入
        // SslHandler 就地解密，之后本嗅探器位于 ssl 之后，能看到解密后的 HTTP/WS
        // 请求；若此时移除自身，WSS 升级请求会被 SOYS 当普通 HTTP 处理（404）。
        int first = buffer.getUnsignedByte(buffer.readerIndex());
        if (first == 0x16) {
            // 首包只到 0x16 时先等后续字节，不能当 MC 放行并移除自身。
            if (len < 3) {
                return;
            }
            if (buffer.getUnsignedByte(buffer.readerIndex() + 1) == 0x03) {
                passKeep(ctx);
                return;
            }
        }
        // 快速预判：必须是以 GET 开头的 HTTP 请求
        if (first != 'G' && first != 'P' && first != 'H' && first != 'D' && first != 'O' && first != 'C' && first != 'T') {
            releaseAndRemove(ctx);
            return;
        }
        // 尝试解析 HTTP 头
        String head = buffer.toString(StandardCharsets.US_ASCII);
        int headerEnd = head.indexOf("\r\n\r\n");
        if (headerEnd < 0) {
            if (len > 16384) {
                releaseAndRemove(ctx); // 太大且无完整头 → 非 WS
            }
            return; // 等待完整请求
        }
        String[] lines = head.split("\r\n");
        boolean isGet = lines.length > 0 && lines[0].startsWith("GET ");
        boolean upgradeWs = false;
        String path = null;
        String referer = null;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (i == 0) {
                int sp = line.indexOf(' ');
                if (sp > 0) {
                    int sp2 = line.indexOf(' ', sp + 1);
                    path = sp2 > 0 ? line.substring(sp + 1, sp2) : line.substring(sp + 1);
                    // 反向代理/网关（nginx、Envoy 一类）可能发 absolute-form：
                    //   GET http://host:port/eagler HTTP/1.1
                    // 直接拿去和 /eagler 比前缀必然不匹配，于是被当普通 HTTP 送下游 404，
                    // 客户端 20 秒后自己报"握手超时"——和版本缺失是同一个症状、完全不同的成因。
                    path = normalizePath(path);
                    // 剥离 query string：浏览器 WS 地址可携带 ?user=xxx
                    int q = path.indexOf('?');
                    if (q >= 0) {
                        path = path.substring(0, q);
                    }
                }
                continue;
            }
            int c = line.indexOf(':');
            if (c <= 0) {
                continue;
            }
            String name = line.substring(0, c).trim().toLowerCase();
            String value = line.substring(c + 1).trim();
            if ("upgrade".equals(name) && value.toLowerCase().contains("websocket")) {
                upgradeWs = true;
            } else if ("referer".equals(name)) {
                referer = value;
            }
        }
        // 云游戏直播前缀先裁决：SOYS 的 upstream 转播是 HTTP 代理，不认 WS 升级，
        // 这里必须由 WebGame 自己把字节流隧道到云机，否则玩家"进得去游戏、看不到画面"。
        if (isGet && upgradeWs && path != null) {
            String[] live = CloudLiveRoute.parse(path);
            if (live != null) {
                String base = CloudLiveRoute.baseOf(live[0], live[1]);
                if (base != null) {
                    if (takeOverLive(ctx, base, live[2])) {
                        return;
                    }
                } else {
                    warnOnce("live-refuse:" + live[0], Level.WARNING,
                            "云直播 WS 被拒（无进行中的会话或段不匹配）：client=" + live[0]
                                    + " path=" + path + " -> 交给下游按普通 HTTP 处理");
                }
            }
        }

        String wsPath = gateway.getWsPath();
        boolean pathMatch = path != null && (path.equals(wsPath) || path.startsWith(wsPath + "/"));
        if (!isGet || !upgradeWs || path == null) {
            passKeep(ctx);
            return;
        }
        if (!pathMatch) {
            passKeep(ctx);
            return;
        }
        String requested = resolveClientId(path, wsPath, referer);
        String clientId = gateway.admitClient(requested);
        if (clientId == null) {
            // 管理员关闭了该版本或客户端文件缺失：不接管，交给下游按普通 HTTP 处理。
            // 必须留痕，否则客户端只会在 25 秒后自己报「连接超时」，服务端毫无线索。
            warnOnce("refuse:" + requested, Level.WARNING,
                    "Eagler 握手被网关拒绝（版本已关闭或文件缺失）：id=" + requested
                            + " path=" + path + " referer=" + referer
                            + " -> 该请求按普通 HTTP 处理，客户端会看到 404/握手失败");
            passKeep(ctx);
            return;
        }
        if (!clientId.equals(requested)) {
            if (gateway.isKnownClientReference(requested)) {
                // 别名归一化（1.12.2 / 1122 → 1）：数据里登记过的旧地址，属于正常路径
                LOG.log(Level.INFO, "Eagler 握手按别名归一化：请求 " + requested + " -> 使用 " + clientId
                        + " path=" + path + " referer=" + referer);
            } else {
                warnOnce("fallback:" + requested + "->" + clientId, Level.WARNING,
                        "Eagler 握手版本回退：请求 id=" + requested + "（页面可能来自浏览器缓存或已退役的版本地址，"
                                + "数据里没有这条记录）实际使用 id=" + clientId
                                + " path=" + path + " referer=" + referer);
            }
        }
        takeOverEagler(ctx, clientId);
    }

    /**
     * 把请求行里的 target 归一化成 origin-form（以 {@code /} 开头的路径）。
     *
     * <p>RFC 7230 允许客户端发 absolute-form，反向代理也常这么干（把它当成"到上游的完整
     * URL"）。本网关只认路径前缀，所以两种形态必须收敛到同一种。这里不做 URL 解码、
     * 不改大小写，避免把本来合法的路径改坏；只剥 {@code scheme://authority}。</p>
     */
    static String normalizePath(String raw) {
        if (raw == null || raw.isEmpty()) {
            return raw;
        }
        String target = raw;
        int sep = target.indexOf("://");
        if (sep > 0) {
            String scheme = target.substring(0, sep);
            boolean httpLike = "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)
                    || "ws".equalsIgnoreCase(scheme) || "wss".equalsIgnoreCase(scheme);
            if (httpLike) {
                int slash = target.indexOf('/', sep + 3);
                String authority = slash >= 0 ? target.substring(0, slash) : target;
                target = slash >= 0 ? target.substring(slash) : "/";
                // 每条连接都会新建嗅探器，用静态缓存保证一个上游只留一条日志
                warnOnce("absolute-form:" + authority, Level.INFO,
                        "Eagler 握手请求行为 absolute-form，已归一化为 origin-form：" + raw + " -> " + target);
            }
        }
        if (target != null && !target.isEmpty() && target.charAt(0) != '/') {
            target = "/" + target;
        }
        return target;
    }

    /**
     * 归属客户端版本：WS 子路径（{@code /eagler/<id>}）优先，其次 Referer 中的
     * {@code /eagler/<id>/}，都无法判定时归内置版本（兼容内置客户端的 {@code /eagler}）。
     */
    private String resolveClientId(String path, String wsPath, String referer) {
        if (path.length() > wsPath.length()) {
            String sub = path.substring(wsPath.length() + 1);
            if (!sub.isEmpty() && sub.indexOf('/') < 0) {
                return sub;
            }
        }
        String fromReferer = parseRefererClient(referer);
        if (fromReferer != null) {
            return fromReferer;
        }
        return gateway.getBuiltinClientId();
    }

    /** 从 Referer（…/eagler/&lt;id&gt;/…）中提取版本 id。 */
    private static String parseRefererClient(String referer) {
        if (referer == null || referer.isEmpty()) {
            return null;
        }
        int i = referer.indexOf("/eagler/");
        if (i < 0) {
            return null;
        }
        String rest = referer.substring(i + "/eagler/".length());
        int slash = rest.indexOf('/');
        if (slash >= 0) {
            rest = rest.substring(0, slash);
        }
        if (rest.isEmpty() || "index.html".equals(rest)) {
            return null;
        }
        return rest;
    }

    /** 接管 EaglerX 通道：插入 WS 帧处理器、移除自身、重放缓冲。 */
    private void takeOverEagler(ChannelHandlerContext ctx, String clientId) {
        decided = true;
        ctx.pipeline().addAfter(ctx.name(), "webgame-ws-frame",
                new WsFrameHandler(gateway, gateway.getWsPath(), gateway.getLoopbackGroup(), clientId));
        replay(ctx);
    }

    private void replay(ChannelHandlerContext ctx) {
        // 不能 pipeline().fireChannelRead（会从 head 重新经过 SslHandler），
        // 也不能 next.fireChannelRead（会跳过刚插入的 WsFrameHandler）。
        // 正确做法：先从自身 ctx 向后 fire，命中 WsFrameHandler，再移除自身。
        ByteBuf replay = buffer;
        buffer = null;
        ctx.fireChannelRead(replay);
        ctx.pipeline().remove(this);
    }

    /**
     * 接管云直播 WS：把请求行改写成上游路径后，整条连接隧道到云机 stream-server。
     *
     * @param base         上游基地址（http(s)://host:port）
     * @param upstreamPath 去掉本地前缀后的上游路径（含 query）
     * @return true 表示已接管
     */
    private boolean takeOverLive(ChannelHandlerContext ctx, String base, String upstreamPath) {
        java.net.URI uri;
        try {
            uri = new java.net.URI(base);
        } catch (Throwable t) {
            return false;
        }
        String host = uri.getHost();
        if (host == null || host.isEmpty()) {
            return false;
        }
        boolean tls = !"http".equalsIgnoreCase(uri.getScheme());
        int port = uri.getPort() > 0 ? uri.getPort() : (tls ? 443 : 80);

        byte[] raw = new byte[buffer.readableBytes()];
        buffer.getBytes(buffer.readerIndex(), raw);
        byte[] rewritten = rewriteRequestLine(raw, upstreamPath);
        if (rewritten == null) {
            return false;
        }
        decided = true;
        LOG.log(Level.INFO, "云直播 WS 接管：" + host + ":" + port + upstreamPath
                + (tls ? "（TLS，内网自签按放宽校验）" : ""));
        ctx.pipeline().addAfter(ctx.name(), "webgame-cloud-live",
                new CloudLiveTunnelHandler(host, port, tls, rewritten));
        ReferenceCountUtil.safeRelease(buffer);
        buffer = null;
        ctx.pipeline().remove(this);
        return true;
    }

    /** 把请求行里的 target 换成上游路径，其余头部与 body 原样保留。 */
    private static byte[] rewriteRequestLine(byte[] raw, String upstreamPath) {
        int lineEnd = -1;
        for (int i = 0; i + 1 < raw.length; i++) {
            if (raw[i] == '\r' && raw[i + 1] == '\n') {
                lineEnd = i;
                break;
            }
        }
        if (lineEnd <= 0) {
            return null;
        }
        String first = new String(raw, 0, lineEnd, StandardCharsets.US_ASCII);
        int sp1 = first.indexOf(' ');
        if (sp1 <= 0) {
            return null;
        }
        int sp2 = first.indexOf(' ', sp1 + 1);
        String method = first.substring(0, sp1);
        String version = sp2 > 0 ? first.substring(sp2 + 1) : "HTTP/1.1";
        byte[] head = (method + " " + upstreamPath + " " + version + "\r\n").getBytes(StandardCharsets.US_ASCII);
        byte[] out = new byte[head.length + raw.length - lineEnd - 2];
        System.arraycopy(head, 0, out, 0, head.length);
        System.arraycopy(raw, lineEnd + 2, out, head.length, raw.length - lineEnd - 2);
        return out;
    }

    /**
     * 放行 HTTP 请求但保留自身：keep-alive 连接上的后续升级请求仍可被接管。
     * fire 全部缓冲（含请求体）后重新分配缓冲，继续裁决下一请求。
     */
    private void passKeep(ChannelHandlerContext ctx) {
        ByteBuf replay = buffer;
        buffer = ctx.alloc().buffer(1024);
        ctx.fireChannelRead(replay);
    }

    /** 彻底放行（TLS / MC 流量 / 无法识别的连接）：fire 缓冲 + 移除自身，不再裁决。 */
    private void releaseAndRemove(ChannelHandlerContext ctx) {
        decided = true;
        ByteBuf replay = buffer;
        buffer = null;
        ctx.pipeline().remove(this);
        ctx.fireChannelRead(replay);
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        if (buffer != null) {
            ReferenceCountUtil.safeRelease(buffer);
            buffer = null;
        }
        ctx.fireChannelInactive();
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        if (decided) {
            ctx.fireExceptionCaught(cause);
        } else {
            ctx.close();
        }
    }
}
