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

    /**
     * 从 outbox 里的 {@code report} 对象原文解析（P2 拉取路径用）。
     *
     * <p>不做通用 JSON 解析：字段集固定且由 cloud-stream 自己序列化（紧凑、无
     * 多余空格），这里按字段名逐个取值并还原转义即可，省掉在 Spigot 运行时不保证
     * 存在的 JSON 库。解析失败按"空上报"处理，由调用方判 {@link #hasValidAddress()}。</p>
     */
    public static DeviceReport fromJson(String json) {
        if (json == null || json.trim().isEmpty()) {
            return from(null);
        }
        return new DeviceReport(
                token(json, "ip").trim(),
                toInt(token(json, "port"), 0),
                token(json, "name").trim(),
                token(json, "version").trim(),
                token(json, "mcVersion").trim(),
                toBool(token(json, "tls")),
                token(json, "cert_pem").trim(),
                token(json, "cert_sha256").trim(),
                token(json, "report_base").trim());
    }

    /** 取一个字段的原始 token 并还原转义；字符串返回去引号内容，数字/布尔返回文本，缺失返回空串。 */
    private static String token(String json, String key) {
        int i = json.indexOf("\"" + key + "\"");
        if (i < 0) {
            return "";
        }
        int p = i + key.length() + 2;
        while (p < json.length()) {
            char c = json.charAt(p);
            if (c == ' ' || c == ':' || c == '\t' || c == '\n' || c == '\r') {
                p++;
                continue;
            }
            break;
        }
        if (p >= json.length()) {
            return "";
        }
        if (json.charAt(p) != '"') {
            int start = p;
            while (p < json.length() && ",}".indexOf(json.charAt(p)) < 0) {
                p++;
            }
            return json.substring(start, p).trim();
        }
        StringBuilder sb = new StringBuilder();
        for (p = p + 1; p < json.length(); p++) {
            char c = json.charAt(p);
            if (c == '\\' && p + 1 < json.length()) {
                char n = json.charAt(++p);
                switch (n) {
                    case 'n': sb.append('\n'); break;
                    case 't': sb.append('\t'); break;
                    case 'r': sb.append('\r'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'u':
                        if (p + 4 < json.length()) {
                            try {
                                sb.append((char) Integer.parseInt(json.substring(p + 1, p + 5), 16));
                                p += 4;
                            } catch (NumberFormatException ignored) {
                            }
                        }
                        break;
                    default: sb.append(n); break;
                }
            } else if (c == '"') {
                break;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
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
