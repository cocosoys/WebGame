package com.github.cocosoys.mc.webgame.spring.support;

import org.bukkit.plugin.Plugin;

import java.io.File;

/**
 * WebGame 出站访问云机（健康探针 / outbox / 管理控制通道 / 重启）统一使用的 TLS 策略。
 *
 * <p>以前 {@code CloudClientServiceImpl}、{@code CloudBindingServiceImpl}、
 * {@code CloudPlayService} 各自复制了四份读配置的方法（trustAllCerts / trustStorePath /
 * trustStorePassword / trustStoreType），改一个默认值或加一个键就要改三处。这里收口为一份：
 * {@link #from(Plugin)} 每次读当前 {@code config.yml}（保持"改配置即生效、不需要重启"），
 * 解析失败退回默认值（与原来各方法里的 {@code catch → 默认} 完全一致）。</p>
 */
public final class CloudTlsConfig {

    /** 默认值：云机自签证书 SAN 不含内网 IP，所以默认放行；写独立信任库或按证书 pin 时才严格校验。 */
    public static final boolean DEFAULT_TRUST_ALL = true;
    public static final String DEFAULT_TRUST_STORE_PATH = "";
    public static final String DEFAULT_TRUST_STORE_PASSWORD = "";
    public static final String DEFAULT_TRUST_STORE_TYPE = "JKS";

    private final boolean trustAll;
    private final String trustStorePath;
    private final String trustStorePassword;
    private final String trustStoreType;

    public CloudTlsConfig(boolean trustAll, String trustStorePath, String trustStorePassword, String trustStoreType) {
        this.trustAll = trustAll;
        this.trustStorePath = trustStorePath == null ? "" : trustStorePath;
        this.trustStorePassword = trustStorePassword == null ? "" : trustStorePassword;
        this.trustStoreType = trustStoreType == null || trustStoreType.trim().isEmpty()
                ? DEFAULT_TRUST_STORE_TYPE : trustStoreType.trim();
    }

    /**
     * 按当前插件配置构造 TLS 策略：{@code cloud.probe.trust-all}、{@code cloud.probe.trust-store}、
     * {@code cloud.probe.trust-store-password}、{@code cloud.probe.trust-store-type}。
     * 相对 truststore 路径按服务端根目录（插件目录上两级：{@code plugins/WebGame} → 服务端根）解析。
     */
    public static CloudTlsConfig from(Plugin plugin) {
        boolean trustAll = DEFAULT_TRUST_ALL;
        String path = DEFAULT_TRUST_STORE_PATH;
        String password = DEFAULT_TRUST_STORE_PASSWORD;
        String type = DEFAULT_TRUST_STORE_TYPE;
        try {
            trustAll = plugin.getConfig().getBoolean("cloud.probe.trust-all", DEFAULT_TRUST_ALL);
        } catch (Throwable ignored) {
        }
        try {
            String raw = plugin.getConfig().getString("cloud.probe.trust-store", "");
            if (raw != null && !raw.trim().isEmpty()) {
                File f = new File(raw.trim());
                if (!f.isAbsolute()) {
                    File serverRoot = plugin.getDataFolder().getParentFile().getParentFile();
                    f = new File(serverRoot, raw.trim());
                }
                path = f.getAbsolutePath();
            }
        } catch (Throwable ignored) {
        }
        try {
            String v = plugin.getConfig().getString("cloud.probe.trust-store-password", "");
            password = v == null ? "" : v;
        } catch (Throwable ignored) {
        }
        try {
            String v = plugin.getConfig().getString("cloud.probe.trust-store-type", DEFAULT_TRUST_STORE_TYPE);
            type = v == null || v.trim().isEmpty() ? DEFAULT_TRUST_STORE_TYPE : v.trim();
        } catch (Throwable ignored) {
        }
        return new CloudTlsConfig(trustAll, path, password, type);
    }

    public boolean isTrustAll() {
        return trustAll;
    }

    public String getTrustStorePath() {
        return trustStorePath;
    }

    public String getTrustStorePassword() {
        return trustStorePassword;
    }

    public String getTrustStoreType() {
        return trustStoreType;
    }
}