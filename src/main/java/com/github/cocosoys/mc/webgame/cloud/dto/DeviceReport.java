package com.github.cocosoys.mc.webgame.cloud.dto;

import java.util.Collections;
import java.util.Map;

/**
 * {@code device.report} v1：云游戏设备 → 平台的启动上报。
 *
 * <p>字段名与解析规则与改造前 {@code CloudClientServiceImpl.report} 完全一致，包括：
 * {@code mcVersion}/{@code mc-version}、{@code tls}/{@code https}、
 * {@code cert_pem}/{@code certPem}、{@code report_base}/{@code reportBase} 的双写法，
 * 以及 {@code tls} 的“缺省为 null（沿用条目原值）”语义。</p>
 *
 * <p>本类只负责把 Map 变成类型，不做校验与落库；{@link #hasValidAddress()} 是唯一
 * 提取出来的判据（等价于原来的 {@code ip 非空 && 0 < port <= 65535}）。</p>
 */
public final class DeviceReport {

    public final String ip;
    public final int port;
    public final String name;
    public final String version;
    public final String mcVersion;
    /** null = 上报里没带，沿用条目原值。 */
    public final Boolean tls;
    public final String certPem;
    public final String certSha256;
    public final String reportBase;

    private DeviceReport(String ip, int port, String name, String version, String mcVersion,
                         Boolean tls, String certPem, String certSha256, String reportBase) {
        this.ip = ip;
        this.port = port;
        this.name = name;
        this.version = version;
        this.mcVersion = mcVersion;
        this.tls = tls;
        this.certPem = certPem;
        this.certSha256 = certSha256;
        this.reportBase = reportBase;
    }

    public static DeviceReport from(Map<String, Object> body) {
        Map<String, Object> b = body == null ? Collections.<String, Object>emptyMap() : body;
        return new DeviceReport(
                str(b.get("ip")).trim(),
                toInt(b.get("port"), 0),
                str(b.get("name")).trim(),
                str(b.get("version")).trim(),
                str(firstNonNull(b.get("mcVersion"), b.get("mc-version"))).trim(),
                toBool(firstNonNull(b.get("tls"), b.get("https"))),
                str(firstNonNull(b.get("cert_pem"), b.get("certPem"))).trim(),
                str(firstNonNull(b.get("cert_sha256"), b.get("certSha256"))).trim(),
                str(firstNonNull(b.get("report_base"), b.get("reportBase"))).trim());
    }

    public boolean hasValidAddress() {
        return !ip.isEmpty() && port > 0 && port <= 65535;
    }

    private static Object firstNonNull(Object a, Object b) {
        return a != null ? a : b;
    }

    private static Boolean toBool(Object o) {
        if (o instanceof Boolean) {
            return (Boolean) o;
        }
        if (o != null) {
            String s = String.valueOf(o).trim();
            if ("true".equalsIgnoreCase(s)) {
                return Boolean.TRUE;
            }
            if ("false".equalsIgnoreCase(s)) {
                return Boolean.FALSE;
            }
        }
        return null;
    }

    private static int toInt(Object o, int fallback) {
        if (o instanceof Number) {
            return ((Number) o).intValue();
        }
        if (o != null) {
            try {
                return Integer.parseInt(String.valueOf(o).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
