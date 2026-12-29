package com.github.cocosoys.mc.webgame.spring.support;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Locale;

/**
 * 把 {@link CloudTlsConfig} 落到 {@link HttpsURLConnection} 上的唯一实现。
 *
 * <p>以前 {@code CloudClientProbe}（内联一份 + {@code applyTls} 再加一份）与
 * {@code CloudControlClient} 各写了一套 trust-all 的 {@code SSLContext}、匿名
 * {@code HostnameVerifier} 与"trust-all / 独立 truststore"分支，三处实现容易漂移
 * （例如探针里支持按证书 pin，控制通道不支持）。这里统一收口：</p>
 * <ul>
 *   <li>按证书 pin（仅探针/outbox 传 PEM 时）：优先，只信任该设备登记的证书；</li>
 *   <li>{@code trustAll=true}：全放行 + 接受任意主机名（云机自签证书 SAN 不含内网 IP）；</li>
 *   <li>否则：独立 truststore（未配置时返回 null，交回 JVM 默认信任库并保持默认主机名校验）。</li>
 * </ul>
 *
 * <p>{@code apply} 声明 {@code throws Exception} 是透传 {@link CloudTrustStore#factory} 的异常：
 * 独立信任库文件缺失等错误由调用方的 {@code try/catch Throwable} 落进同一条"不可达/TLS 失败"路径
 * （与改造前一致，不能静默吞掉改成"沿用默认信任库"）。</p>
 */
public final class CloudTls {

    /** 全放行 truststore；初始化失败返回 null（此时 HTTPS 会退化为握手失败，不会静默放行）。 */
    private static final SSLSocketFactory TRUST_ALL = buildTrustAll();

    /** 接受任意主机名（只在 trust-all 时使用；自签证书的 CN/SAN 未必等于管理员填的地址）。 */
    private static final HostnameVerifier TRUST_ALL_HOST = new HostnameVerifier() {
        @Override
        public boolean verify(String hostname, SSLSession session) {
            return true;
        }
    };

    private CloudTls() {
    }

    /** 控制通道用：trust-all 或独立 truststore（不做按证书 pin）。 */
    public static void apply(HttpsURLConnection https, CloudTlsConfig cfg) throws Exception {
        apply(https, cfg, "", "");
    }

    /**
     * 探针 / outbox 用：按证书 pin > trust-all > 独立/默认 truststore。
     *
     * @param pinnedCertPem 该设备上报时登记的证书 PEM；空=没有 pin，走 trust-all/信任库
     * @param pinnedSha256  该设备上报时登记的 DER SHA-256；空=从 PEM 现算
     */
    public static void apply(HttpsURLConnection https, CloudTlsConfig cfg,
                             String pinnedCertPem, String pinnedSha256) throws Exception {
        boolean pinned = false;
        if (pinnedCertPem != null && !pinnedCertPem.trim().isEmpty()) {
            SSLSocketFactory factory = CloudPinnedCert.factory(pinnedCertPem, pinnedSha256);
            if (factory != null) {
                String pin = CloudPinnedCert.normalizePin(pinnedSha256);
                if (pin.isEmpty()) {
                    pin = CloudPinnedCert.sha256(pinnedCertPem);
                }
                https.setSSLSocketFactory(factory);
                https.setHostnameVerifier(CloudPinnedCert.hostnameVerifier(pin));
                pinned = true;
            }
        }
        if (!pinned && cfg != null && cfg.isTrustAll()) {
            if (TRUST_ALL != null) {
                https.setSSLSocketFactory(TRUST_ALL);
            }
            https.setHostnameVerifier(TRUST_ALL_HOST);
        } else if (!pinned) {
            SSLSocketFactory factory = CloudTrustStore.factory(
                    cfg == null ? "" : cfg.getTrustStorePath(),
                    cfg == null ? "" : cfg.getTrustStorePassword(),
                    cfg == null ? CloudTlsConfig.DEFAULT_TRUST_STORE_TYPE : cfg.getTrustStoreType());
            if (factory != null) {
                https.setSSLSocketFactory(factory);
                // 不覆盖 HostnameVerifier：证书 SAN 仍必须匹配 ip/域名。
            }
        }
        // trust-all=false 且未配置独立 truststore：不覆盖任何 SSL 设置 —— 交给 JVM 默认信任库。
    }

    /**
     * 出站异常摘要（统一探针/outbox/控制通道的措辞）。
     *
     * <p>证书问题与"网络不通"必须能分辨：前者要检查 pin/信任库，后者查网线/防火墙。</p>
     */
    public static String errorSummary(Throwable t) {
        String msg = t.getClass().getSimpleName();
        if (t.getMessage() != null && !t.getMessage().isEmpty()) {
            msg = msg + ": " + t.getMessage();
        }
        String lower = msg.toLowerCase(Locale.ROOT);
        if (lower.contains("pinned certificate")) {
            return "TLS 证书 pin 不匹配：" + msg;
        }
        if (t instanceof SSLHandshakeException
                || t instanceof CertificateException
                || msg.contains("PKIX")
                || lower.contains("certificate")) {
            return "TLS 证书校验失败：" + msg;
        }
        return msg;
    }

    private static SSLSocketFactory buildTrustAll() {
        try {
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{new X509TrustManager() {
                @Override
                public void checkClientTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public void checkServerTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            }}, new SecureRandom());
            return ctx.getSocketFactory();
        } catch (Throwable t) {
            return null;
        }
    }
}