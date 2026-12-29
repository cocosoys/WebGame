package com.github.cocosoys.mc.webgame.cloud;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 服务端出站 HTTP 调用共用的小工具。
 *
 * <p>{@code CloudClientProbe}、{@code CloudControlClient}、{@code HttpControlTransport}
 * 以前各自写了一份 IPv6 方括号拼接、响应体读取（其中两份还分别限长/丢换行）与正则取组。
 * 这里收口成一份，行为取三者的安全交集：UTF-8、最多读 64KB（防自家端点异常时把堆撑爆）、
 * 保留原文换行（正则解析不依赖换行，但控制通道会原样回.body）。</p>
 */
public final class CloudHttp {

    /** 出站响应体默认读取上限：64KB（自家端点不会更大）。 */
    public static final int DEFAULT_MAX_BYTES = 64 * 1024;

    private CloudHttp() {
    }

    /** IPv6 字面量必须加方括号才能拼进 URL；空串/普通主机名（去首尾空白后）原样返回。 */
    public static String bracket(String host) {
        String h = host == null ? "" : host.trim();
        if (h.isEmpty()) {
            return "";
        }
        if (h.startsWith("[") || h.indexOf(':') < 0) {
            return h;
        }
        return "[" + h + "]";
    }

    /**
     * 把响应流按 UTF-8 读成字符串（流由本方法负责关闭）。
     *
     * @param maxBytes 最多读取的字节数；{@code <= 0} 表示不限制
     */
    public static String readAll(InputStream in, int maxBytes) throws Exception {
        if (in == null) {
            return "";
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream is = in) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (maxBytes > 0 && out.size() >= maxBytes) {
                    break;
                }
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    /** 取正则第 1 组的首个匹配；无匹配/输入为空返回空串。 */
    public static String firstGroup(Pattern p, String body) {
        if (p == null) {
            return "";
        }
        Matcher m = p.matcher(body == null ? "" : body);
        return m.find() ? m.group(1) : "";
    }
}