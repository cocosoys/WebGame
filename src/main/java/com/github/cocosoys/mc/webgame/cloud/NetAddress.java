package com.github.cocosoys.mc.webgame.cloud;

import java.util.Locale;

/**
 * 地址归一化与比较（从 {@code CloudPlayService} 原样搬出，逐行保持语义）。
 *
 * <p>注意：这里的“归一化”只服务于<b>进服来源比对</b>——去掉 {@code /}、端口、IPv6
 * 方括号、区域后缀，并把 IPv4-mapped IPv6 折回 IPv4。它不是通用的 URI 解析器。</p>
 */
public final class NetAddress {

    private NetAddress() {
    }

    /** 归一化地址：去掉 {@code /}、端口与 IPv6 方括号，IPv4 映射地址折回 IPv4。 */
    public static String normalizeIp(String raw) {
        String v = raw == null ? "" : raw.trim();
        if (v.isEmpty()) {
            return "";
        }
        if (v.startsWith("/")) {
            v = v.substring(1);
        }
        int pct = v.indexOf('%');
        if (pct > 0) {
            v = v.substring(0, pct);
        }
        if (v.startsWith("[") && v.contains("]")) {
            v = v.substring(1, v.indexOf(']'));
        } else if (v.indexOf(':') == v.lastIndexOf(':') && v.contains(":")) {
            // host:port（IPv4 只有一个冒号）
            v = v.substring(0, v.indexOf(':'));
        }
        String lower = v.toLowerCase(Locale.ROOT);
        if ("::1".equals(lower) || "0:0:0:0:0:0:0:1".equals(lower)) {
            return "127.0.0.1";
        }
        if (lower.startsWith("::ffff:")) {
            v = v.substring(7);
        }
        return v;
    }

    public static boolean isLoopback(String ip) {
        String v = normalizeIp(ip);
        return v.isEmpty() || "127.0.0.1".equals(v) || v.startsWith("127.");
    }

    public static boolean sameHost(String a, String b) {
        String x = normalizeIp(a);
        String y = normalizeIp(b);
        return !x.isEmpty() && x.equalsIgnoreCase(y);
    }
}
