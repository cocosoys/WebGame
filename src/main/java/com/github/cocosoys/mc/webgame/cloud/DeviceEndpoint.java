package com.github.cocosoys.mc.webgame.cloud;

/**
 * 一台云游戏设备的网络端点（不可变值对象）。
 *
 * <p>存在的意义只有一个：把“设备地址”从散落的 {@code ip + ":" + port} 拼接收成一个类型。
 * 当前实现仍然只表达 {@code scheme://host:port}，与改造前的输出逐字节一致；将来要支持
 * 域名、带路径前缀的代理地址时，只需要在这里扩展，调用方不用再改一遍。</p>
 *
 * <p><b>行为兼容约定</b>：</p>
 * <ul>
 *   <li>{@link #address()} 与旧的 {@code host + ":" + port} 完全一致；host 为空或 port
 *       非法时返回空串（旧 {@code CloudClient.address()} 的判据）。</li>
 *   <li>{@link #pageUrl()} 与旧的 {@code (tls ? "https://" : "http://") + address + "/"}
 *       完全一致；地址为空时返回空串。</li>
 *   <li>{@link #baseUrl()} 不做空值保护 —— 旧 {@code agentBase()} 就是无条件拼
 *       {@code http://host:port}，这里保持同样的“畸形但一致”的输出。</li>
 * </ul>
 */
public final class DeviceEndpoint {

    /** 端点来源，仅用于诊断/未来选路，不参与任何判定。 */
    public static final String SOURCE_DERIVED = "derived";
    public static final String SOURCE_REPORTED = "reported";
    public static final String SOURCE_MANUAL = "manual";

    private final String scheme;
    private final String host;
    private final int port;
    /** 预留：反向代理挂在路径前缀下时使用（空串 = 无前缀）。当前恒为空。 */
    private final String pathPrefix;
    private final String source;

    private DeviceEndpoint(String scheme, String host, int port, String pathPrefix, String source) {
        this.scheme = scheme == null || scheme.isEmpty() ? "http" : scheme;
        this.host = host == null ? "" : host;
        this.port = port;
        this.pathPrefix = normalizePrefix(pathPrefix);
        this.source = source == null || source.isEmpty() ? SOURCE_DERIVED : source;
    }

    /** 玩家侧入口（媒体面）：按 tls 选 scheme，行为等同旧的 {@code pageUrl()} 前半段。 */
    public static DeviceEndpoint of(String host, int port, boolean tls) {
        return new DeviceEndpoint(tls ? "https" : "http", host, port, "", SOURCE_DERIVED);
    }

    /** 控制面入口（会话代理）：旧 {@code agentBase()} 固定用 http。 */
    public static DeviceEndpoint control(String host, int port) {
        return new DeviceEndpoint("http", host, port, "", SOURCE_DERIVED);
    }

    /** 显式指定 scheme / 路径前缀（当前没有调用方，留给网络化接入）。 */
    public static DeviceEndpoint parse(String scheme, String host, int port, String pathPrefix, String source) {
        return new DeviceEndpoint(scheme, host, port, pathPrefix, source);
    }

    public String scheme() {
        return scheme;
    }

    public String host() {
        return host;
    }

    public int port() {
        return port;
    }

    public String pathPrefix() {
        return pathPrefix;
    }

    public String source() {
        return source;
    }

    public boolean isTls() {
        return "https".equalsIgnoreCase(scheme);
    }

    /** 地址是否可用：与旧 {@code address()} 的空值判据一致。 */
    public boolean isEmpty() {
        return host.isEmpty() || port <= 0;
    }

    /** {@code host:port}；不可用时返回空串。 */
    public String address() {
        return isEmpty() ? "" : host + ":" + port;
    }

    /**
     * {@code scheme://host:port}，<b>不</b>做空值保护。
     * <p>旧 {@code agentBase()} 在 ip 为空时也会拼出 {@code http://:8090}，这里保持一致，
     * 避免把“配置缺失”从“请求失败”变成“空指针”。</p>
     */
    public String baseUrl() {
        return scheme + "://" + host + ":" + port;
    }

    /** 玩家入口：{@code scheme://host:port/}；不可用时返回空串。 */
    public String pageUrl() {
        return isEmpty() ? "" : baseUrl() + "/";
    }

    /** 拼一条具体路径（{@code path} 必须以 {@code /} 开头）。 */
    public String resolve(String path) {
        String p = path == null || path.isEmpty() ? "/" : path;
        if (!p.startsWith("/")) {
            p = "/" + p;
        }
        return baseUrl() + pathPrefix + p;
    }

    @Override
    public String toString() {
        return baseUrl() + pathPrefix;
    }

    private static String normalizePrefix(String raw) {
        if (raw == null) {
            return "";
        }
        String v = raw.trim();
        if (v.isEmpty() || "/".equals(v)) {
            return "";
        }
        if (!v.startsWith("/")) {
            v = "/" + v;
        }
        while (v.endsWith("/")) {
            v = v.substring(0, v.length() - 1);
        }
        return v;
    }
}
