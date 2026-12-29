package com.github.cocosoys.mc.webgame.cloud;

import java.util.ArrayList;
import java.util.List;

/**
 * 请求体 / JSON 字段类型转换的共用实现。
 *
 * <p>以前 {@code CloudClientServiceImpl}、{@code WebGameClientServiceImpl}、
 * {@code CloudRuntimeServiceImpl}、{@code ClientPackageServiceImpl}、{@code DeviceReport}
 * 与若干 controller 各复制了一份 {@code str/toInt/toBool}，语义还有细微漂移
 * （有的认数字 0/1，有的只认字符串 "true"/"false"）。这里统一成一份：</p>
 * <ul>
 *   <li>{@link #str(Object)}：null → 空串，其余 {@code String.valueOf}（不去空白，调用方自己 trim）；</li>
 *   <li>{@link #toInt(Object, int)}：Number 取 intValue，字符串按 trim 后 parseInt，失败回退；</li>
 *   <li>{@link #toLong(Object, long)}：同上，long 版本；</li>
 *   <li>{@link #toBool(Object)}：三态版本（Boolean、字符串 true/false → 布尔，其余 null）；</li>
 *   <li>{@link #toBool(Object, boolean)}：带兜底版本，额外把数字非 0 与 "1"/"0" 当作布尔。</li>
 * </ul>
 */
public final class Values {

    private Values() {
    }

    public static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    public static Boolean toBool(Object o) {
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

    /** 带兜底的布尔解析：Boolean / true|false / 数字（非 0 为真）/ 1|0；其余回退 {@code fallback}。 */
    public static boolean toBool(Object o, boolean fallback) {
        if (o instanceof Boolean) {
            return (Boolean) o;
        }
        if (o instanceof Number) {
            return ((Number) o).intValue() != 0;
        }
        if (o != null) {
            String s = String.valueOf(o).trim();
            if ("true".equalsIgnoreCase(s) || "1".equals(s)) {
                return true;
            }
            if ("false".equalsIgnoreCase(s) || "0".equals(s)) {
                return false;
            }
        }
        return fallback;
    }

    public static int toInt(Object o, int fallback) {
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

    public static long toLong(Object o, long fallback) {
        if (o instanceof Number) {
            return ((Number) o).longValue();
        }
        if (o != null) {
            try {
                return Long.parseLong(String.valueOf(o).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }

    /**
     * 取 ERP 排序请求里的 {@code ids} 列表（忽略 null 项并转成 String）。
     * 入参不是 List 时返回 null，调用方据此回「缺少排序列表」。
     */
    public static List<String> idList(Object ids) {
        if (!(ids instanceof List)) {
            return null;
        }
        List<String> list = new ArrayList<>();
        for (Object o : (List<?>) ids) {
            if (o != null) {
                list.add(String.valueOf(o));
            }
        }
        return list;
    }
}