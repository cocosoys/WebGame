package com.github.cocosoys.mc.webgame.spring.controller;

import com.github.cocosoys.mc.soyshttpovermc.web.ApiRequestContext;

import java.util.Map;

/**
 * 云机匿名端点共用的请求头读取工具。
 *
 * <p>{@code WebGameCloudBindingController} 与 {@code WebGameCloudReportController} 以前各自
 * 复制了一份 {@code headerCloudKey()}（14 行 × 2）。这里收口成一份，统一按 {@code X-Cloud-Key}
 * 读取（大小写不敏感，取首尾空白）；没有请求上下文/没带时返回空串。</p>
 */
final class CloudRequestHeaders {

    /** 云机共享密钥请求头（与 stream-server 的 {@code auth_token} 同值）。 */
    static final String HEADER_CLOUD_KEY = "X-Cloud-Key";

    private CloudRequestHeaders() {
    }

    static String cloudKey() {
        ApiRequestContext ctx = ApiRequestContext.current();
        if (ctx == null) {
            return "";
        }
        Map<String, String> headers = ctx.getHeaders();
        if (headers == null || headers.isEmpty()) {
            return "";
        }
        String direct = headers.get(HEADER_CLOUD_KEY);
        if (direct != null) {
            return direct.trim();
        }
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() != null && HEADER_CLOUD_KEY.equalsIgnoreCase(e.getKey().trim())) {
                return e.getValue() == null ? "" : e.getValue().trim();
            }
        }
        return "";
    }
}