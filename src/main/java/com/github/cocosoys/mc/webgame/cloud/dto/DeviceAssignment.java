package com.github.cocosoys.mc.webgame.cloud.dto;

import java.util.Collections;
import java.util.List;

/**
 * {@code device.assignment} v1：平台 → 设备的归属与可用服列表。
 *
 * <p>当前没有运行时消费方（内网形态下归属就是“唯一那台服”），先把契约固定下来，
 * 供后续“设备主动连出 / 多租户 / 按订单分配”使用。加这个类不会改变任何现有行为。</p>
 */
public final class DeviceAssignment {

    public final String deviceId;
    public final String tenant;
    public final String pool;
    /** 允许该设备进入的游戏服地址（host 或 host:port），空 = 不限制。 */
    public final List<String> allowedServers;

    public DeviceAssignment(String deviceId, String tenant, String pool, List<String> allowedServers) {
        this.deviceId = deviceId == null ? "" : deviceId;
        this.tenant = tenant == null ? "" : tenant;
        this.pool = pool == null ? "" : pool;
        this.allowedServers = allowedServers == null
                ? Collections.<String>emptyList() : Collections.unmodifiableList(allowedServers);
    }
}
