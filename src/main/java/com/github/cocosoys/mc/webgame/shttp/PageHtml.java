package com.github.cocosoys.mc.webgame.shttp;

/**
 * 云游戏/云客户端自带页面共用的小工具（HTML 转义、JS 字符串字面量、URL 查询参数编码）。
 *
 * <p>{@code CloudClientPages} 与 {@code WebGameClientPages} 以前各复制了一份逐字节相同的
 * {@code escape / js / urlEncode}。这里合并成一份，行为保持完全一致（null 安全）。</p>
 */
public final class PageHtml {

    private PageHtml() {
    }

    /** HTML 文本/属性转义：{@code & < > " '} 全部实体化。 */
    public static String escape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    /** JS 字符串字面量（仅用于内联跳转，路径不含引号/反斜杠）。 */
    public static String js(String s) {
        if (s == null) {
            return "\"\"";
        }
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /** URL 查询参数编码（UTF-8）。 */
    public static String urlEncode(String s) {
        try {
            return java.net.URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }
}