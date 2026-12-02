package com.github.cocosoys.mc.webgame.cloud;

/**
 * 最小 JSON 字符串转义。
 *
 * <p>与改造前 {@code CloudPlayService.jsonEscape} 完全一致：只处理反斜杠、双引号与换行，
 * 不做 Unicode 转义。保持这个“不够通用”的实现是有意的——它决定了发给会话代理的字节，
 * 换实现就可能在边界字符上改变行为。</p>
 */
public final class Json {

    private Json() {
    }

    public static String escape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "");
    }
}
