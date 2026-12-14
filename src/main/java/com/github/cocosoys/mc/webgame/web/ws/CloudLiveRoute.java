package com.github.cocosoys.mc.webgame.web.ws;

/**
 * 云游戏「同端口转播」的 WS 隧道解析点。
 *
 * <p>背景：SOYS 的 upstream 转播是 <b>HTTP 代理</b>，它能把
 * {@code /web/plugins/WebGame/cloud/<id>/live/<seg>/...} 的普通 GET 转发到云机的
 * stream-server，但<b>不处理 WebSocket 升级</b>——升级请求会被当成普通 HTTP 落到
 * 下游 SPA 处理器上返回 200 text/html，浏览器侧表现为 {@code close code=1006}，
 * 玩家于是"进得去游戏、看不到画面"。</p>
 *
 * <p>因此 WS 这一条通道由 WebGame 自己接管：{@link WsSnifferHandler} 认出该前缀后，
 * 直接把字节流隧道到云机 stream-server（见 {@link CloudLiveTunnelHandler}），
 * 普通 HTTP 仍然交给 SOYS 的 upstream。</p>
 *
 * <p>路由不做硬编码：网关不认识 IP 和端口，授权与目标地址都由调用方注入
 * （{@link com.github.cocosoys.mc.webgame.shttp.CloudClientPages} 在开会话时注入，
 * 会校验「该客户端此刻确实有一条带 seg 的活会话」），换设备/换端口不需要改这里。</p>
 */
public final class CloudLiveRoute {

    /** 解析结果：上游基地址（如 {@code https://192.168.59.130:8080}）。 */
    public interface Locator {
        /**
         * @param clientId 路径里的云客户端 id
         * @param seg      路径里的一次性会话段
         * @return 上游基地址；返回 null 表示不放行（无会话 / 段不匹配 / 客户端不存在）
         */
        String baseOf(String clientId, String seg);
    }

    /** 路径前缀（与 CloudClientPages 注册的 livePrefix 保持同一形状）。 */
    static final String LIVE_MARK = "/live/";

    private static volatile Locator locator;

    private CloudLiveRoute() {
    }

    public static void setLocator(Locator l) {
        locator = l;
    }

    /**
     * 解析 {@code /web/plugins/WebGame/cloud/<id>/live/<seg>/<rest>}。
     *
     * @return 三元组 {clientId, seg, 上游路径（含 query）}；不是直播路径返回 null
     */
    static String[] parse(String path) {
        if (path == null || !path.contains(LIVE_MARK)) {
            return null;
        }
        int i = path.indexOf(LIVE_MARK);
        if (i <= 0) {
            return null;
        }
        // 前缀形如 /web/plugins/WebGame/cloud/<id>，最后一段必须非空
        String head = path.substring(0, i);
        int slash = head.lastIndexOf('/');
        String clientId = slash >= 0 ? head.substring(slash + 1) : head;
        if (clientId.isEmpty()) {
            return null;
        }
        String tail = path.substring(i + LIVE_MARK.length());
        int sep = tail.indexOf('/');
        String seg = sep >= 0 ? tail.substring(0, sep) : tail;
        if (seg.isEmpty()) {
            return null;
        }
        String upstream = sep >= 0 ? tail.substring(sep) : "/";
        if (upstream.isEmpty()) {
            upstream = "/";
        }
        return new String[]{clientId, seg, upstream};
    }

    /** 解析上游基地址；不可放行返回 null。 */
    static String baseOf(String clientId, String seg) {
        Locator l = locator;
        if (l == null) {
            return null;
        }
        try {
            return l.baseOf(clientId, seg);
        } catch (Throwable t) {
            return null;
        }
    }
}
