package com.github.cocosoys.mc.webgame.spring.support;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * WebGame 出站 TLS 使用的独立信任库（cloud-stream 自签证书专用）。
 *
 * <p>与 {@code -Djavax.net.ssl.trustStore} 的区别：只影响本插件主动访问云机的
 * 探针和控制指令，不需要改任何启动脚本，也不会把云机自签证书塞进 JDK 全局信任库。</p>
 *
 * <p>缓存按「路径 + 口令 + 类型 + 文件 mtime + 文件大小」失效：管理员往 JKS 里
 * 导入了新云机证书后，下一次探测会自动重新加载，不必重启 MC 服务。主机名校验
 * 仍由 {@link javax.net.ssl.HttpsURLConnection} 默认实现完成，SAN 必须匹配。</p>
 */
public final class CloudTrustStore {

    private static final Logger LOG = Logger.getLogger(CloudTrustStore.class.getName());
    private static final Object LOCK = new Object();

    private static volatile Loaded loaded;

    private CloudTrustStore() {
    }

    /**
     * 读取独立 truststore 并返回严格校验用的 socket factory。
     *
     * @param path     绝对路径；为空表示不启用独立信任库
     * @param password 口令，null/空按空口令处理
     * @param type     JKS / PKCS12；空按 JKS
     */
    public static SSLSocketFactory factory(String path, String password, String type) throws Exception {
        String p = path == null ? "" : path.trim();
        if (p.isEmpty()) {
            return null;
        }
        String t = type == null || type.trim().isEmpty() ? "JKS" : type.trim().toUpperCase(java.util.Locale.ROOT);
        String pass = password == null ? "" : password;
        File file = new File(p);
        if (!file.isFile()) {
            throw new java.io.IOException("独立信任库不存在：" + file.getAbsolutePath());
        }
        long modified = file.lastModified();
        long size = file.length();

        Loaded current = loaded;
        if (current != null
                && current.path.equals(file.getAbsolutePath())
                && current.type.equals(t)
                && current.password.equals(pass)
                && current.modified == modified
                && current.size == size) {
            return current.factory;
        }

        synchronized (LOCK) {
            current = loaded;
            if (current != null
                    && current.path.equals(file.getAbsolutePath())
                    && current.type.equals(t)
                    && current.password.equals(pass)
                    && current.modified == modified
                    && current.size == size) {
                return current.factory;
            }
            KeyStore ks = KeyStore.getInstance(t);
            try (InputStream in = new FileInputStream(file)) {
                ks.load(in, pass.toCharArray());
            }
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(
                    TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(ks);
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, tmf.getTrustManagers(), new SecureRandom());
            SSLSocketFactory factory = ctx.getSocketFactory();
            loaded = new Loaded(file.getAbsolutePath(), t, pass, modified, size, factory);
            LOG.info("云机独立信任库已加载：" + file.getAbsolutePath()
                    + "（" + t + "，" + size + " B）");
            return factory;
        }
    }

    /**
     * 确保某台云机的叶证书已经进入独立 truststore。
     *
     * <p>这是“新增云机不再手工 keytool”的服务端落点：设备上报时已经带了
     * {@code tls_cert_pem}，这里按别名 {@code cloud<id>} 幂等写入 JKS。
     * 先比较已有条目的证书实体，相同就直接返回；不同才重写整个 JKS，
     * 并用同目录临时文件 + 原子替换，避免并发探针读到半截文件。</p>
     *
     * @param path      truststore 绝对路径
     * @param password  JKS 口令
     * @param type      JKS / PKCS12
     * @param alias     条目别名（建议 {@code cloud<id>}）
     * @param pem       设备证书 PEM（只含公钥证书）
     * @param expectedSha 设备上报/登记的 DER SHA-256；空则从 PEM 现算，非空不符直接拒绝
     * @return true=写入或替换了条目；false=已在库且证书一致
     */
    public static boolean ensureCertificate(String path, String password, String type, String alias,
                                            String pem, String expectedSha) throws Exception {
        String p = path == null ? "" : path.trim();
        if (p.isEmpty()) {
            throw new IllegalArgumentException("独立信任库路径为空");
        }
        String a = alias == null ? "" : alias.trim();
        if (a.isEmpty()) {
            throw new IllegalArgumentException("truststore 别名不能为空");
        }
        X509Certificate cert = CloudPinnedCert.parse(pem);
        if (cert == null) {
            throw new IllegalArgumentException("设备证书 PEM 无法解析");
        }
        String computed = CloudPinnedCert.sha256(cert);
        if (computed.isEmpty()) {
            throw new IllegalArgumentException("设备证书无法计算 SHA-256");
        }
        String want = CloudPinnedCert.normalizePin(expectedSha);
        if (!want.isEmpty() && !want.equals(computed)) {
            throw new IllegalArgumentException("设备证书指纹不符：登记 " + want + "，实际 " + computed);
        }
        String t = type == null || type.trim().isEmpty() ? "JKS" : type.trim().toUpperCase(java.util.Locale.ROOT);
        String pass = password == null ? "" : password;
        File file = new File(p);
        if (!file.isFile()) {
            throw new java.io.IOException("独立信任库不存在：" + file.getAbsolutePath());
        }
        KeyStore ks = KeyStore.getInstance(t);
        try (InputStream in = new FileInputStream(file)) {
            ks.load(in, pass.toCharArray());
        }
        java.security.cert.Certificate old = ks.getCertificate(a);
        if (old instanceof X509Certificate && ((X509Certificate) old).equals(cert)) {
            return false;
        }

        ks.setCertificateEntry(a, cert);
        File dir = file.getParentFile();
        if (dir == null || !dir.isDirectory()) {
            throw new java.io.IOException("独立信任库目录不存在：" + p);
        }
        File tmp = File.createTempFile(file.getName() + ".", ".tmp", dir);
        boolean moved = false;
        try {
            try (OutputStream out = new FileOutputStream(tmp)) {
                ks.store(out, pass.toCharArray());
            }
            try {
                Files.move(tmp.toPath(), file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
            loaded = null;
            LOG.info("云机证书已写入独立信任库：" + a + "，指纹 " + computed.substring(0, 16)
                    + "…，" + file.getAbsolutePath() + "（" + file.length() + " B）");
            return true;
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(tmp.toPath());
                } catch (Throwable t1) {
                    LOG.log(Level.FINE, "清理临时 truststore 失败: " + tmp, t1);
                }
            }
        }
    }

    private static final class Loaded {
        final String path;
        final String type;
        final String password;
        final long modified;
        final long size;
        final SSLSocketFactory factory;

        Loaded(String path, String type, String password, long modified, long size,
               SSLSocketFactory factory) {
            this.path = path;
            this.type = type;
            this.password = password;
            this.modified = modified;
            this.size = size;
            this.factory = factory;
        }
    }
}
