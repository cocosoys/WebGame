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

    /** 完整 JSON 字符串转义（保留换行、回车、制表符等控制字符的转义序列）。 */
    public static String escapeFull(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\':
                    sb.append("\\\\");
                    break;
                case '"':
                    sb.append("\\\"");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                default:
                    if (c < 0x20) {
                        String hex = Integer.toHexString(c);
                        sb.append("\\u");
                        for (int k = hex.length(); k < 4; k++) {
                            sb.append('0');
                        }
                        sb.append(hex);
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    /**
     * 最小自包含 JSON 解析器（不依赖 Gson/Jackson，避免插件类加载器隔离问题）。
     * 对象返回 {@code Map<String, Object>}（LinkedHashMap），数组返回 {@code List<Object>}，
     * 整数返回 {@code Long}，小数返回 {@code Double}，布尔返回 {@code Boolean}，null 返回 {@code null}。
     * 解析失败抛出 {@code IllegalArgumentException}。
     */
    public static Object parse(String text) {
        Parser p = new Parser(text == null ? "" : text);
        p.skipWs();
        Object v = p.readValue();
        p.skipWs();
        if (p.pos < p.s.length()) {
            throw new IllegalArgumentException("JSON 末尾存在多余字符（位置 " + p.pos + "）");
        }
        return v;
    }

    /** 解析 JSON 对象；非对象或解析失败返回 null。 */
    @SuppressWarnings("unchecked")
    public static java.util.Map<String, Object> parseObject(String text) {
        try {
            Object v = parse(text);
            return v instanceof java.util.Map ? (java.util.Map<String, Object>) v : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static final class Parser {
        final String s;
        int pos;

        Parser(String s) {
            this.s = s;
        }

        void skipWs() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) {
                pos++;
            }
        }

        Object readValue() {
            skipWs();
            if (pos >= s.length()) {
                throw new IllegalArgumentException("JSON 意外结束");
            }
            char c = s.charAt(pos);
            if (c == '{') {
                return readObject();
            }
            if (c == '[') {
                return readArray();
            }
            if (c == '"') {
                return readString();
            }
            if (s.startsWith("true", pos)) {
                pos += 4;
                return Boolean.TRUE;
            }
            if (s.startsWith("false", pos)) {
                pos += 5;
                return Boolean.FALSE;
            }
            if (s.startsWith("null", pos)) {
                pos += 4;
                return null;
            }
            return readNumber();
        }

        java.util.Map<String, Object> readObject() {
            java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
            pos++;
            skipWs();
            if (pos < s.length() && s.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (pos < s.length()) {
                skipWs();
                if (s.charAt(pos) != '"') {
                    throw new IllegalArgumentException("JSON 对象键必须是双引号字符串（位置 " + pos + "）");
                }
                String key = readString();
                skipWs();
                if (pos >= s.length() || s.charAt(pos) != ':') {
                    throw new IllegalArgumentException("JSON 对象缺少冒号（位置 " + pos + "）");
                }
                pos++;
                map.put(key, readValue());
                skipWs();
                if (pos < s.length() && s.charAt(pos) == ',') {
                    pos++;
                    continue;
                }
                if (pos < s.length() && s.charAt(pos) == '}') {
                    pos++;
                    return map;
                }
                throw new IllegalArgumentException("JSON 对象缺少逗号或右括号（位置 " + pos + "）");
            }
            throw new IllegalArgumentException("JSON 对象未闭合");
        }

        java.util.List<Object> readArray() {
            java.util.List<Object> list = new java.util.ArrayList<>();
            pos++;
            skipWs();
            if (pos < s.length() && s.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (pos < s.length()) {
                list.add(readValue());
                skipWs();
                if (pos < s.length() && s.charAt(pos) == ',') {
                    pos++;
                    continue;
                }
                if (pos < s.length() && s.charAt(pos) == ']') {
                    pos++;
                    return list;
                }
                throw new IllegalArgumentException("JSON 数组缺少逗号或右括号（位置 " + pos + "）");
            }
            throw new IllegalArgumentException("JSON 数组未闭合");
        }

        String readString() {
            StringBuilder sb = new StringBuilder();
            pos++;
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= s.length()) {
                        break;
                    }
                    char esc = s.charAt(pos++);
                    switch (esc) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (pos + 4 > s.length()) {
                                throw new IllegalArgumentException("非法 unicode 转义");
                            }
                            sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                            pos += 4;
                            break;
                        default:
                            throw new IllegalArgumentException("未知转义字符 \\" + esc);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("JSON 字符串未闭合");
        }

        Object readNumber() {
            int start = pos;
            boolean decimal = false;
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == '-' || c == '+') {
                    pos++;
                } else if (c >= '0' && c <= '9') {
                    pos++;
                } else if (c == '.' || c == 'e' || c == 'E') {
                    decimal = true;
                    pos++;
                } else {
                    break;
                }
            }
            if (pos == start) {
                throw new IllegalArgumentException("无法识别的 JSON 值（位置 " + start + "）");
            }
            String num = s.substring(start, pos);
            if (decimal) {
                return Double.parseDouble(num);
            }
            return Long.parseLong(num);
        }
    }
}
