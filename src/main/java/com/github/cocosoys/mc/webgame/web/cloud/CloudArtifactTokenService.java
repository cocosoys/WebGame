package com.github.cocosoys.mc.webgame.web.cloud;

import com.github.cocosoys.mc.webgame.WebGame;
import com.github.cocosoys.mc.webgame.spring.entity.CloudClient;
import com.github.cocosoys.mc.webgame.spring.entity.CloudDeployTask;
import com.github.cocosoys.mc.soyshttpovermc.api.WebPageApi;
import com.github.cocosoys.mc.soyshttpovermc.web.StreamHandler;
import com.github.cocosoys.mc.soyshttpovermc.web.StreamRequest;
import com.github.cocosoys.mc.soyshttpovermc.web.StreamResponse;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 方案 B：按需签发临时下载链接（云机仍由 agent 拉取，不把制品注册成静态资源）。
 *
 * <ul>
 *   <li>上传的制品仍只保存在 {@code plugins/WebGame/packages/}，磁盘文件直接分块写出；</li>
 *   <li>每次下发生成随机 token，内存中仅保存 SHA-256 摘要，不保存明文、不写日志；</li>
 *   <li>token 绑定任务 / 云机 / 制品 / 过期时间，有效期内允许 Range 续传重试；</li>
 *   <li>任务完成、失败、超时或服务端重启后立即失效（重启后内存表为空，自然全部失效）；</li>
 *   <li>下载路由同时校验目标云机的 {@code X-Cloud-Key}，并支持 HTTP Range。</li>
 * </ul>
 */
public final class CloudArtifactTokenService implements StreamHandler {

    private static final Logger LOG = Logger.getLogger(CloudArtifactTokenService.class.getName());
    private static final String ROUTE_PATH = "/cloud/artifact/download";
    private static final String ROUTE_TAG = "webgame-cloud-artifact-stream";
    private static final int STREAM_CHUNK = 64 * 1024;

    private final WebGame plugin;
    private final SecureRandom random = new SecureRandom();
    /** token SHA-256 十六进制 → 记录。 */
    private final Map<String, TokenRecord> tokens = new ConcurrentHashMap<>();
    private final ScheduledExecutorService janitor;

    public CloudArtifactTokenService(WebGame plugin) {
        this.plugin = plugin;
        this.janitor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "WebGame-TempUrl-Janitor");
            t.setDaemon(true);
            return t;
        });
        this.janitor.scheduleWithFixedDelay(this::purgeExpired, 2, 2, TimeUnit.SECONDS);
    }

    /** 注册到 SOYS 的流式下载路由（根路径，不经过插件前缀）。重复调用会覆盖旧处理器。 */
    public void attach(WebPageApi pages) {
        if (pages == null) return;
        pages.registerStreamPage(plugin, ROUTE_PATH, "GET", true, this, ROUTE_TAG);
    }

    public void shutdown() {
        try {
            janitor.shutdownNow();
        } catch (Throwable ignored) {
        }
        tokens.clear();
    }

    /** 签发结果（只应交给内部下发链路，不写入任务、不落日志）。 */
    public static final class Grant {
        public final String url;
        public final long expiresAt;
        public final int ttlSeconds;
        public final String fileName;

        Grant(String url, long expiresAt, int ttlSeconds, String fileName) {
            this.url = url;
            this.expiresAt = expiresAt;
            this.ttlSeconds = ttlSeconds;
            this.fileName = fileName;
        }
    }

    /** 内存态 token 记录（不含明文 token）。 */
    public static final class TokenRecord {
        public final String hash;
        public final String taskId;
        public final String clientId;
        public final String kind;
        public final String filePath;
        public final String sha256;
        public final String fileName;
        public final long total;
        public final long issuedAt;
        public final long expiresAt;

        TokenRecord(String hash, String taskId, String clientId, String kind, String filePath,
                    String sha256, String fileName, long total, long issuedAt, long expiresAt) {
            this.hash = hash;
            this.taskId = taskId;
            this.clientId = clientId;
            this.kind = kind;
            this.filePath = filePath;
            this.sha256 = sha256 == null ? "" : sha256;
            this.fileName = fileName == null ? "artifact.zip" : fileName;
            this.total = total;
            this.issuedAt = issuedAt;
            this.expiresAt = expiresAt;
        }
    }

    /**
     * 为一条下发任务签发临时下载 URL。TTL 取配置 cloud.deploy.temp-url-ttl-seconds（默认 900 秒）。
     */
    public Grant issue(String taskId, String clientId, String kind, File file, String sha256, String fileName) {
        if (taskId == null || taskId.trim().isEmpty() || clientId == null || clientId.trim().isEmpty()) {
            throw new IllegalArgumentException("签发临时下载链接缺少任务或云机");
        }
        if (file == null || !file.isFile() || file.length() <= 0) {
            throw new IllegalArgumentException("制品文件不存在或为空");
        }
        int ttl = plugin.getWebGameConfig().getCloudDeployTempUrlTtlSeconds();
        long now = System.currentTimeMillis();
        long expiresAt = now + ttl * 1000L;
        String rawToken = newToken();
        String hash = sha256Hex(rawToken);
        String name = fileName == null || fileName.trim().isEmpty() ? file.getName() : fileName.trim();
        TokenRecord rec = new TokenRecord(hash, taskId.trim(), clientId.trim(),
                kind == null ? "" : kind.trim(), file.getAbsolutePath(), sha256,
                name, file.length(), now, expiresAt);
        tokens.put(hash, rec);
        CloudDeployTaskService tasks = plugin.getCloudDeployTaskService();
        if (tasks != null) {
            tasks.setLinkExpiresAt(rec.taskId, expiresAt);
        }
        String origin = plugin.getWebGameConfig().getPublicOrigin(plugin.getServer().getPort());
        // token 为 Base64URL（仅 A-Za-z0-9_-），可直接拼进 query
        String url = origin + ROUTE_PATH + "?token=" + rawToken;
        return new Grant(url, expiresAt, ttl, name);
    }

    /** 按明文 token 查有效记录；过期或未知返回 null。 */
    public TokenRecord lookup(String rawToken) {
        if (rawToken == null || rawToken.trim().isEmpty()) return null;
        String hash = sha256Hex(rawToken.trim());
        TokenRecord rec = tokens.get(hash);
        if (rec == null) return null;
        if (rec.expiresAt <= System.currentTimeMillis()) {
            tokens.remove(hash);
            expireRecord(rec);
            return null;
        }
        return rec;
    }

    /** 撤销指定任务关联的所有临时链接（任务进入终态时调用）。 */
    public void revokeTask(String taskId) {
        if (taskId == null) return;
        tokens.entrySet().removeIf(e -> taskId.trim().equals(e.getValue().taskId));
    }

    private void purgeExpired() {
        try {
            long now = System.currentTimeMillis();
            List<TokenRecord> expired = new ArrayList<>();
            for (TokenRecord rec : tokens.values()) {
                if (rec.expiresAt <= now && tokens.remove(rec.hash, rec)) {
                    expired.add(rec);
                }
            }
            for (TokenRecord rec : expired) {
                expireRecord(rec);
            }
        } catch (Throwable t) {
            LOG.log(Level.FINE, "清理过期临时下载链接失败：" + t.getMessage());
        }
    }

    private void expireRecord(TokenRecord rec) {
        try {
            CloudDeployTaskService tasks = plugin.getCloudDeployTaskService();
            if (tasks == null) return;
            CloudDeployTask t = tasks.find(rec.taskId);
            if (t != null && !t.isTerminal()
                    && CloudDeployTask.MODE_TEMP_URL.equals(t.getMode())) {
                long ttl = Math.max(1, (rec.expiresAt - rec.issuedAt) / 1000L);
                tasks.markFailed(rec.taskId, "临时下载链接已过期（有效期 " + ttl + " 秒），请重新下发");
            }
        } catch (Throwable ignored) {
        }
    }

    // ==================== SOYS 流式下载路由 ====================

    @Override
    public void handle(StreamRequest req, StreamResponse resp) throws Exception {
        String method = req.getMethod();
        if (!"GET".equals(method) && !"HEAD".equals(method)) {
            resp.setHeader("Allow", "GET, HEAD");
            writeJsonError(resp, 405, "仅支持 GET/HEAD");
            return;
        }
        TokenRecord rec = lookup(req.queryParam("token"));
        if (rec == null) {
            writeJsonError(resp, 403, "下载链接无效或已过期");
            return;
        }
        if (!cloudKeyMatches(rec.clientId, req.getHeader("X-Cloud-Key"))) {
            writeJsonError(resp, 403, "无权下载该制品");
            return;
        }
        CloudDeployTaskService tasks = plugin.getCloudDeployTaskService();
        CloudDeployTask task = tasks == null ? null : tasks.find(rec.taskId);
        if (task == null || task.isTerminal()) {
            revokeTask(rec.taskId);
            writeJsonError(resp, 410, "下发任务已结束，下载链接已失效");
            return;
        }
        if (!rec.kind.equals(task.getKind()) || !rec.clientId.equals(task.getClientId())) {
            revokeTask(rec.taskId);
            writeJsonError(resp, 403, "下载链接与任务不匹配");
            return;
        }
        File file = new File(rec.filePath);
        if (!file.isFile() || file.length() <= 0) {
            if (tasks != null) {
                tasks.markFailed(rec.taskId, "制品文件不存在或已被移除");
            }
            writeJsonError(resp, 404, "制品文件不存在");
            return;
        }
        long len = file.length();
        long start = 0;
        long end = len - 1;
        boolean partial = false;
        String range = req.getHeader("Range");
        if (range != null && !range.trim().isEmpty()) {
            long[] parsed = parseRange(range, len);
            if (parsed == null) {
                resp.setHeader("Content-Range", "bytes */" + len);
                writeJsonError(resp, 416, "Range 不合法或越界");
                return;
            }
            start = parsed[0];
            end = parsed[1];
            partial = true;
        }
        long contentLength = end - start + 1;
        resp.setStatus(partial ? 206 : 200);
        resp.setHeader("Content-Type", "application/zip");
        resp.setHeader("Accept-Ranges", "bytes");
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("Content-Disposition", "attachment; filename=\""
                + safeFileName(rec.fileName) + "\"");
        if (partial) {
            resp.setHeader("Content-Range", "bytes " + start + "-" + end + "/" + len);
        }
        resp.setContentLength(contentLength);
        resp.commit();
        if ("HEAD".equals(method)) {
            return;
        }

        // 下载阶段由路由直接推进任务进度；后续校验/安装由 agent 主动回报校正。
        if (tasks != null) {
            tasks.tempDownloadProgress(rec.taskId, start, len, 0);
        }
        byte[] buf = new byte[STREAM_CHUNK];
        long pos = start;
        long lastTick = System.nanoTime();
        long lastPos = start;
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            if (pos > 0) raf.seek(pos);
            while (pos <= end) {
                if (System.currentTimeMillis() > rec.expiresAt) {
                    tokens.remove(rec.hash, rec);
                    expireRecord(rec);
                    throw new IOException("临时下载链接已过期");
                }
                if (!resp.isClientConnected()) {
                    throw new IOException("客户端在下载过程中断开");
                }
                int want = (int) Math.min(buf.length, end - pos + 1);
                int n = raf.read(buf, 0, want);
                if (n <= 0) {
                    throw new IOException("读取制品文件提前结束");
                }
                resp.write(buf, 0, n);
                pos += n;
                long now = System.nanoTime();
                long dt = now - lastTick;
                if (dt >= 500_000_000L) {
                    long speed = (long) ((pos - lastPos) * 1_000_000_000.0 / Math.max(1L, dt));
                    if (tasks != null) {
                        tasks.tempDownloadProgress(rec.taskId, pos, len, speed);
                    }
                    lastTick = now;
                    lastPos = pos;
                }
            }
            long dt = Math.max(1L, System.nanoTime() - lastTick);
            long speed = (long) ((pos - lastPos) * 1_000_000_000.0 / dt);
            if (tasks != null) {
                tasks.tempDownloadProgress(rec.taskId, pos, len, speed);
            }
        } catch (IOException ex) {
            // 连接断开或读盘失败：保留 token 至 TTL/任务失败，让云机端断点续传重试
            LOG.log(Level.FINE, "临时下载流中断（task=" + rec.taskId + "）：" + ex.getMessage());
            throw ex;
        }
    }

    private boolean cloudKeyMatches(String clientId, String suppliedKey) {
        if (suppliedKey == null || suppliedKey.trim().isEmpty()) return false;
        com.github.cocosoys.mc.webgame.spring.service.CloudClientService svc =
                plugin.getCloudClientService();
        if (svc == null) return false;
        CloudClient c = svc.find(clientId);
        if (c == null) return false;
        String expected = c.getCloudKey();
        if (expected == null || expected.isEmpty()) return false;
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                suppliedKey.trim().getBytes(StandardCharsets.UTF_8));
    }

    /** 解析单段 Range；返回 [start,end] 闭区间，非法返回 null（多段视为非法，让云机退回整包重试）。 */
    static long[] parseRange(String header, long length) {
        if (header == null || length <= 0) return null;
        String h = header.trim();
        if (!h.toLowerCase().startsWith("bytes=")) return null;
        String spec = h.substring(6).trim();
        if (spec.isEmpty() || spec.indexOf(',') >= 0) return null;
        int dash = spec.indexOf('-');
        if (dash < 0) return null;
        String a = spec.substring(0, dash).trim();
        String b = spec.substring(dash + 1).trim();
        try {
            long start;
            long end;
            if (a.isEmpty()) {
                // bytes=-N：最后 N 字节
                if (b.isEmpty()) return null;
                long suffix = Long.parseLong(b);
                if (suffix <= 0) return null;
                start = Math.max(0, length - suffix);
                end = length - 1;
            } else {
                start = Long.parseLong(a);
                if (start < 0 || start >= length) return null;
                if (b.isEmpty()) {
                    end = length - 1;
                } else {
                    end = Long.parseLong(b);
                    if (end < start) return null;
                    end = Math.min(end, length - 1);
                }
            }
            return new long[]{start, end};
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String safeFileName(String name) {
        if (name == null) return "artifact.zip";
        String s = name.replace("\\", "_").replace("/", "_").replace("\"", "_")
                .replace("\r", "").replace("\n", "");
        return s.isEmpty() ? "artifact.zip" : s;
    }

    private static void writeJsonError(StreamResponse resp, int status, String message) throws IOException {
        String json = "{\"ok\":false,\"error\":\"" + jsonEscape(message) + "\"}";
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        resp.setStatus(status);
        resp.setHeader("Content-Type", "application/json; charset=utf-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.setContentLength(body.length);
        resp.write(body, 0, body.length);
    }

    private static String jsonEscape(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\r", "\\r").replace("\n", "\\n");
    }

    private String newToken() {
        byte[] b = new byte[32];
        random.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    public static String sha256Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest((s == null ? "" : s).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte x : d) {
                sb.append(Character.forDigit((x >> 4) & 0xF, 16));
                sb.append(Character.forDigit(x & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}