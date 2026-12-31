package com.github.cocosoys.mc.webgame.spring.impl;

import com.github.cocosoys.mc.soyshttpovermc.util.AjaxResult;
import com.github.cocosoys.mc.webgame.WebGame;
import com.github.cocosoys.mc.webgame.config.WebGameConfig;
import com.github.cocosoys.mc.webgame.data.WebGameDataBootstrap;
import com.github.cocosoys.mc.webgame.data.WebGameDataStore;
import com.github.cocosoys.mc.webgame.spring.entity.ClientPackage;
import com.github.cocosoys.mc.webgame.spring.entity.ClientVersion;
import com.github.cocosoys.mc.webgame.spring.entity.vo.ClientPackageVo;
import com.github.cocosoys.mc.webgame.spring.service.ClientPackageService;

import java.io.File;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

import static com.github.cocosoys.mc.webgame.cloud.Values.str;
import static com.github.cocosoys.mc.webgame.cloud.Values.toBool;
import static com.github.cocosoys.mc.webgame.cloud.Values.toInt;
import static com.github.cocosoys.mc.webgame.cloud.Values.toLong;

/**
 * 统一客户端制品库实现。
 *
 * <p>元数据统一走 {@link WebGameDataStore}，文件仍在 {@code packages/}：
 * 云游戏包统一 {@code packages/clients/<id>/<zip>}；Eagler 包（含内置）{@code packages/eagler/<id>/}。</p>
 */
public class ClientPackageServiceImpl implements ClientPackageService {

    private static final Logger LOG = Logger.getLogger(ClientPackageServiceImpl.class.getName());
    public static final int CHUNK_SIZE = 512 * 1024;
    private static final String DEFAULT_TARGET_DIR = "1.12.2-Forge_14.23.5.2864";
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final WebGame plugin;
    private final WebGameDataStore store;
    private final Map<String, ClientPackage> packages = new ConcurrentHashMap<>();
    private final Map<String, UploadSession> uploads = new ConcurrentHashMap<>();

    public ClientPackageServiceImpl(WebGame plugin) {
        this.plugin = plugin;
        this.store = plugin.getDataStore();
        if (this.store == null) {
            throw new IllegalStateException("WebGameDataStore 未初始化，无法加载客户端制品");
        }
        ensureDir(packagesDir());
        ensureDir(uploadDir());
        load();
    }

    // ===== 查询 =====

    @Override
    public List<ClientPackage> packages() {
        return packages(null);
    }

    @Override
    public List<ClientPackage> packages(String type) {
        String want = normalizeType(type);
        List<ClientPackage> list = new ArrayList<>();
        for (ClientPackage p : packages.values()) {
            if (want.isEmpty() || want.equals(p.getType())) {
                list.add(p);
            }
        }
        list.sort((a, b) -> {
            int t = a.getType().compareTo(b.getType());
            if (t != 0) {
                return t;
            }
            return compareId(a.getId(), b.getId());
        });
        return list;
    }

    @Override
    public ClientPackage find(String id) {
        return id == null ? null : packages.get(id.trim());
    }

    @Override
    public String urlOf(ClientPackage p) {
        if (p == null) {
            return "";
        }
        // 直链云游戏包：制品在公网上，云机按原样地址取，不经过本机 HTTP 栈。
        if (p.isLink()) {
            return p.getExternalUrl();
        }
        if (p.getPublicPath().isEmpty()) {
            return "";
        }
        // Eagler 包直接从 WebGame 托管的 dist 静态目录预览，不依赖云机上报 report_base。
        if (p.isEagler()) {
            return WebGameConfig.WEB_PLUGIN_PREFIX + p.getPublicPath();
        }
        // 本地上传的云游戏客户端包 / Java 运行时不再挂静态资源：只落盘，由服务端经 8090
        // 推送给目标云机。外部直链在上面已经返回；这里不再拼任何公开下载 URL。
        if (p.isCloud() || p.isJava()) {
            return "";
        }
        String base = plugin.getCloudClientService() == null
                ? "" : plugin.getCloudClientService().publicBase();
        if (base == null || base.trim().isEmpty()) {
            return "";
        }
        String b = base.trim();
        while (b.endsWith("/")) {
            b = b.substring(0, b.length() - 1);
        }
        return b + WebGameConfig.WEB_PLUGIN_PREFIX + p.getPublicPath();
    }

    @Override
    public String manifestJson() {
        // 不再存在全局默认包：代理只能收到管理员显式下发的期望包，manifest 不含默认包。
        return "{\"enabled\":false,\"version\":\"\",\"package\":\"\",\"size\":0,\"files\":0,"
                + "\"sha256\":\"\",\"targetDir\":\"\",\"url\":\"\"}";
    }

    @Override
    public AjaxResult list(String type) {
        try {
            List<ClientPackageVo> rows = toVos(type);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("rows", rows);
            data.put("packages", rows);
            return AjaxResult.success(data);
        } catch (Throwable t) {
            return AjaxResult.error("客户端制品查询失败：" + t.getMessage());
        }
    }

    @Override
    public AjaxResult list() {
        return list(ClientPackage.TYPE_CLOUD);
    }

    // ===== 管理 =====

    @Override
    public AjaxResult update(String id, Map<String, Object> body) {
        ClientPackage p = find(id);
        if (p == null) {
            return AjaxResult.error("制品不存在：" + id);
        }
        try {
            if (body != null) {
                String name = str(body.get("name")).trim();
                if (!name.isEmpty()) {
                    p.setName(name);
                }
                if (body.containsKey("version")) {
                    p.setVersion(str(body.get("version")).trim());
                }
                if (body.containsKey("notes")) {
                    p.setNotes(str(body.get("notes")).trim());
                }
                if (p.isCloud() && body.containsKey("targetDir")) {
                    String targetDir = str(body.get("targetDir")).trim();
                    if (targetDir.isEmpty()) {
                        return AjaxResult.error("解包目录为必填项，请按客户端 zip 内 versions/<版本目录>/ 的名称填写");
                    }
                    p.setTargetDir(validateTargetDir(targetDir));
                }
                if (p.isJava()) {
                    if (body.containsKey("javaMajor")) {
                        int jm = toInt(body.get("javaMajor"), 0);
                        if (jm < 5 || jm > 100) {
                            return AjaxResult.error("Java 主版本号需在 5~100 之间（如 8 / 17 / 21 / 25）");
                        }
                        p.setJavaMajor(jm);
                    }
                    if (body.containsKey("sha256")) {
                        String sha = str(body.get("sha256")).trim().toLowerCase();
                        if (!sha.isEmpty() && !isSha256(sha)) {
                            return AjaxResult.error("sha256 需要 64 位十六进制字符");
                        }
                        p.setSha256(sha);
                        p.setSha256Source(sha.isEmpty() ? "" : ClientPackage.SHA_MANUAL);
                    }
                }
                if (p.isEagler() && body.containsKey("entryPath")) {
                    if (p.isBuiltin()) {
                        return AjaxResult.error("内置客户端包的入口固定为 index.html，不可修改");
                    }
                    String entry = str(body.get("entryPath")).trim();
                    if (!entry.isEmpty() && !entry.equals(p.getEntryPath())) {
                        String checked = validateEntryPath(p, entry);
                        if (checked.isEmpty()) {
                            return AjaxResult.error("入口文件必须位于该 Eagler 包内，且指向已存在的 .html/.htm 文件");
                        }
                        p.setEntryPath(checked);
                    }
                }
                if (p.isExternal() && body.containsKey("externalUrl")) {
                    String url = str(body.get("externalUrl")).trim();
                    if (!isHttpUrl(url)) {
                        return AjaxResult.error("地址必须以 http:// 或 https:// 开头");
                    }
                    String hostErr = checkAllowedHost(url);
                    if (!hostErr.isEmpty()) {
                        return AjaxResult.error(hostErr);
                    }
                    boolean changed = !url.equals(p.getExternalUrl());
                    p.setExternalUrl(url);
                    if (changed && (p.isCloud() || p.isJava())) {
                        // 换链接等于换制品：重新探测元数据；java 包版本仍由 javaMajor 决定
                        LinkProbe probe = probeLink(url);
                        p.setContentLength(probe.length);
                        p.setLastModified(probe.lastModified);
                        p.setUrlProbedAt(now());
                        if (!body.containsKey("version") && p.isCloud()) {
                            p.setVersion(deriveVersion(probe));
                        }
                        String src = p.getSha256Source();
                        if (src.isEmpty() || ClientPackage.SHA_AUTO.equals(src) || ClientPackage.SHA_HEADER.equals(src)) {
                            if (!probe.sha.isEmpty()) {
                                p.setSha256(probe.sha);
                                p.setSha256Source(ClientPackage.SHA_HEADER);
                            } else {
                                p.setSha256("");
                                p.setSha256Source("");
                            }
                        }
                    }
                }
                if (p.isLink() && body.containsKey("feedUrl")) {
                    String feed = str(body.get("feedUrl")).trim();
                    if (!feed.isEmpty() && !isHttpUrl(feed)) {
                        return AjaxResult.error("发布源地址必须以 http:// 或 https:// 开头");
                    }
                    p.setFeedUrl(feed);
                }
                if (body.get("enabled") != null) {
                    boolean enabled = toBool(body.get("enabled"), p.isEnabled());
                    if (!enabled) {
                        String reason = disableReason(p);
                        if (!reason.isEmpty()) {
                            return AjaxResult.error(reason);
                        }
                    }
                    p.setEnabled(enabled);
                }
            }
            store.save(p);
            refreshPages();
            return AjaxResult.success("已保存客户端包 " + p.getName(), vo(p));
        } catch (Throwable t) {
            return AjaxResult.error("保存失败：" + t.getMessage());
        }
    }

    @Override
    public AjaxResult setEnabled(String id, boolean enabled) {
        ClientPackage p = find(id);
        if (p == null) {
            return AjaxResult.error("制品不存在：" + id);
        }
        if (!enabled) {
            String reason = disableReason(p);
            if (!reason.isEmpty()) {
                return AjaxResult.error(reason);
            }
        }
        p.setEnabled(enabled);
        store.save(p);
        refreshPages();
        return AjaxResult.success(enabled ? "已启用" : "已停用");
    }

    @Override
    public AjaxResult delete(String id) {
        ClientPackage p = find(id);
        if (p == null) {
            return AjaxResult.error("制品不存在：" + id);
        }
        if (p.isBuiltin()) {
            return AjaxResult.error("内置客户端包不可删除");
        }
        if (p.isEagler() && countEaglerRefs(p.getId()) > 0) {
            return AjaxResult.error("该 Eagler 客户端包仍被 " + countEaglerRefs(p.getId())
                    + " 个 Eagler 客户端引用，请先删除或改绑这些客户端");
        }
        try {
            if (p.isEagler() && !p.isExternal()) {
                deleteRecursively(new File(plugin.getDataFolder(), "packages/" + p.getFile()));
            } else if ((p.isCloud() || p.isJava()) && !str(p.getFile()).isEmpty()) {
                // 直链制品没有本地文件（file 为空），跳过磁盘清理，避免误删 packages 根目录
                File f = new File(packagesDir(), p.getFile());
                File parent = f.getParentFile();
                boolean nested = parent != null
                        && parent.getAbsolutePath().startsWith(packagesDir().getAbsolutePath() + File.separator);
                if (nested) {
                    deleteRecursively(parent);
                } else {
                    Files.deleteIfExists(f.toPath());
                }
            }
            packages.remove(id);
            store.delete(ClientPackage.class, p.getId());
            if (p.isCloud() && plugin.getCloudClientService() != null) {
                plugin.getCloudClientService().clearPackageReference(id);
            }
            refreshPages();
            return AjaxResult.success("已删除客户端包 " + p.getName());
        } catch (Throwable t) {
            return AjaxResult.error("删除失败：" + t.getMessage());
        }
    }

    // ===== 分块上传 =====

    @Override
    public AjaxResult uploadInit(Map<String, Object> body) {
        try {
            String type = normalizeType(str(body == null ? null : body.get("type")));
            if (type.isEmpty()) {
                return AjaxResult.error("请选择类型（eagler / cloud / java）");
            }
            String fileName = safeFileName(str(body == null ? null : body.get("fileName")));
            if (fileName.isEmpty()) {
                return AjaxResult.error("文件名不合法");
            }
            if (ClientPackage.TYPE_EAGLER.equals(type)
                    && !(fileName.toLowerCase().endsWith(".html")
                    || fileName.toLowerCase().endsWith(".htm")
                    || fileName.toLowerCase().endsWith(".zip"))) {
                return AjaxResult.error("Eagler 客户端仅支持 .html/.htm/.zip");
            }
            if ((ClientPackage.TYPE_CLOUD.equals(type) || ClientPackage.TYPE_JAVA.equals(type))
                    && !fileName.toLowerCase().endsWith(".zip")) {
                return AjaxResult.error(ClientPackage.TYPE_JAVA.equals(type)
                        ? "Java 运行时仅支持 .zip 压缩包" : "云游戏客户端仅支持 .zip");
            }
            String name = str(body == null ? null : body.get("name")).trim();
            if (name.isEmpty()) {
                name = fileName;
            }
            String version = str(body == null ? null : body.get("version")).trim();
            String targetDir = str(body == null ? null : body.get("targetDir")).trim();
            int javaMajor = 0;
            if (ClientPackage.TYPE_CLOUD.equals(type)) {
                if (targetDir.isEmpty()) {
                    return AjaxResult.error("解包目录为必填项，请按客户端 zip 内 versions/<版本目录>/ 的名称填写");
                }
                targetDir = validateTargetDir(targetDir);
                if (version.isEmpty()) {
                    version = targetDir;
                }
            } else if (ClientPackage.TYPE_JAVA.equals(type)) {
                javaMajor = toInt(body == null ? null : body.get("javaMajor"), 0);
                if (javaMajor < 5 || javaMajor > 100) {
                    return AjaxResult.error("Java 运行时需填写有效的主版本号（如 8 / 17 / 21 / 25）");
                }
                if (version.isEmpty()) {
                    version = "JDK " + javaMajor;
                }
                targetDir = "";
            }
            long size = toLong(body == null ? null : body.get("size"), 0L);

            String uploadId = UUID.randomUUID().toString().replace("-", "");
            File part = new File(uploadDir(), uploadId + ".part");
            if (!part.createNewFile()) {
                return AjaxResult.error("无法创建上传临时文件");
            }
            uploads.put(uploadId, new UploadSession(uploadId, part, type, fileName, name,
                    version, targetDir, size, javaMajor));
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("uploadId", uploadId);
            data.put("chunkSize", CHUNK_SIZE);
            return AjaxResult.success(data);
        } catch (Throwable t) {
            return AjaxResult.error("上传初始化失败：" + t.getMessage());
        }
    }

    @Override
    public AjaxResult uploadChunk(String uploadId, Map<String, Object> body) {
        UploadSession session = uploadId == null ? null : uploads.get(uploadId);
        if (session == null) {
            return AjaxResult.error("上传会话不存在或已结束");
        }
        try {
            int index = toInt(body == null ? null : body.get("index"), -1);
            if (index != session.nextIndex) {
                return AjaxResult.error("分块顺序错误，期望 " + session.nextIndex + "，收到 " + index);
            }
            String data = str(body == null ? null : body.get("data")).trim();
            if (data.isEmpty()) {
                return AjaxResult.error("分块内容为空");
            }
            byte[] bytes;
            try {
                bytes = Base64.getDecoder().decode(data);
            } catch (IllegalArgumentException e) {
                return AjaxResult.error("分块 base64 解码失败");
            }
            if (session.size > 0 && (long) index * CHUNK_SIZE + bytes.length > session.size) {
                return AjaxResult.error("分块超出声明大小 " + session.size);
            }
            try (RandomAccessFile raf = new RandomAccessFile(session.part, "rw")) {
                raf.seek((long) index * CHUNK_SIZE);
                raf.write(bytes);
            }
            session.nextIndex = index + 1;
            Map<String, Object> data2 = new LinkedHashMap<>();
            data2.put("received", session.nextIndex);
            return AjaxResult.success(data2);
        } catch (Throwable t) {
            return AjaxResult.error("分块写入失败：" + t.getMessage());
        }
    }

    @Override
    public AjaxResult uploadFinish(String uploadId) {
        UploadSession session = uploadId == null ? null : uploads.remove(uploadId);
        if (session == null) {
            return AjaxResult.error("上传会话不存在或已结束");
        }
        File moved = null;
        File createdDir = null;
        ClientPackage created = null;
        try {
            if (!session.part.isFile() || session.part.length() == 0) {
                deleteQuietly(session.part);
                return AjaxResult.error("上传内容为空");
            }
            if (session.size > 0 && session.part.length() != session.size) {
                deleteQuietly(session.part);
                return AjaxResult.error("上传大小不符：声明 " + session.size + "，实际 " + session.part.length());
            }
            String sha = sha256(session.part);
            long uploadedSize = session.part.length();
            if (ClientPackage.TYPE_CLOUD.equals(session.type)) {
                int files = validateCloudZip(session.part, session.targetDir);
                ClientPackage p = new ClientPackage();
                p.setType(ClientPackage.TYPE_CLOUD);
                p.setName(session.name);
                p.setVersion(session.version);
                p.setTargetDir(session.targetDir);
                p.setSha256(sha);
                p.setSize(uploadedSize);
                p.setFiles(files);
                p.setUploadedAt(now());
                p.setEnabled(true);
                p.setSource(ClientPackage.SOURCE_UPLOADED);
                // 先落元数据拿 AUTO 数字主键，再用主键生成文件目录。
                String id = saveWithAutoId(p);
                created = p;
                File dir = new File(packagesDir(), "clients/" + id);
                ensureDir(dir);
                File target = new File(dir, session.fileName);
                Files.move(session.part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                moved = target;
                p.setFile("clients/" + id + "/" + session.fileName);
                p.setSize(target.length());
                store.save(p);
                packages.put(id, p);
                refreshPages();
                return AjaxResult.success("云游戏客户端包已上传：" + p.getName(), vo(p));
            }
            if (ClientPackage.TYPE_JAVA.equals(session.type)) {
                String relVer = validateJavaZip(session.part, session.javaMajor);
                ClientPackage p = new ClientPackage();
                p.setType(ClientPackage.TYPE_JAVA);
                p.setName(session.name);
                p.setVersion(session.version.isEmpty() ? "JDK " + session.javaMajor : session.version);
                p.setJavaMajor(session.javaMajor);
                p.setTargetDir("");
                p.setSha256(sha);
                p.setSize(uploadedSize);
                p.setFiles(countZipEntries(session.part));
                p.setUploadedAt(now());
                p.setEnabled(true);
                p.setSource(ClientPackage.SOURCE_UPLOADED);
                p.setNotes("release JAVA_VERSION=" + relVer);
                String id = saveWithAutoId(p);
                created = p;
                File dir = new File(packagesDir(), "java/" + id);
                ensureDir(dir);
                File target = new File(dir, session.fileName);
                Files.move(session.part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                moved = target;
                createdDir = dir;
                p.setFile("java/" + id + "/" + session.fileName);
                p.setSize(target.length());
                store.save(p);
                packages.put(id, p);
                refreshPages();
                return AjaxResult.success("Java 运行时包已上传（Java " + session.javaMajor + "）：" + p.getName(), vo(p));
            }

            ClientPackage p = new ClientPackage();
            p.setType(ClientPackage.TYPE_EAGLER);
            p.setName(session.name);
            p.setVersion(session.version);
            p.setSha256(sha);
            p.setSize(uploadedSize);
            p.setUploadedAt(now());
            p.setEnabled(true);
            p.setSource(ClientPackage.SOURCE_UPLOADED);
            String id = saveWithAutoId(p);
            created = p;
            File dir = new File(packagesDir(), "eagler/" + id);
            ensureDir(dir);
            createdDir = dir;
            String entry;
            int files;
            if (isZip(session.fileName)) {
                files = extractZip(session.part, dir);
                entry = findEaglerEntry(dir);
                deleteQuietly(session.part);
                if (entry.isEmpty()) {
                    throw new IllegalStateException("Eagler 压缩包里找不到 index.html 或唯一的 .html 入口");
                }
            } else {
                File target = new File(dir, session.fileName);
                Files.move(session.part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                moved = target;
                entry = session.fileName;
                files = 1;
            }
            p.setFile("eagler/" + id);
            p.setEntryPath(entry);
            p.setFiles(files);
            store.save(p);
            packages.put(id, p);
            refreshPages();
            return AjaxResult.success("Eagler 客户端包已上传：" + p.getName(), vo(p));
        } catch (Throwable t) {
            if (moved != null) {
                deleteQuietly(moved);
            }
            if (createdDir != null) {
                deleteRecursively(createdDir);
            }
            if (created != null && created.getIdValue() > 0) {
                store.delete(ClientPackage.class, created.getId());
            }
            deleteQuietly(session.part);
            return AjaxResult.error("上传完成失败：" + t.getMessage());
        }
    }

    /**
     * 落元数据并拿到 SOYS AUTO 分配的数字主键。
     * 这是制品的唯一 id，不再生成 eagler-N / cloud-N 业务编号。
     */
    private String saveWithAutoId(ClientPackage p) {
        if (!store.save(p) || p.getIdValue() <= 0) {
            throw new IllegalStateException("客户端包元数据写入失败：未生成自增主键");
        }
        return p.getId();
    }

    @Override
    public AjaxResult uploadAbort(String uploadId) {
        UploadSession session = uploadId == null ? null : uploads.remove(uploadId);
        if (session != null) {
            deleteQuietly(session.part);
        }
        return AjaxResult.success("已放弃上传");
    }

    @Override
    public AjaxResult registerExternal(Map<String, Object> body) {
        try {
            String type = str(body == null ? null : body.get("type")).trim().toLowerCase();
            if (type.isEmpty()) {
                type = ClientPackage.TYPE_EAGLER;
            }
            if (!ClientPackage.TYPE_EAGLER.equals(type) && !ClientPackage.TYPE_CLOUD.equals(type)
                    && !ClientPackage.TYPE_JAVA.equals(type)) {
                return AjaxResult.error("类型只能是 eagler、cloud 或 java");
            }
            String url = str(body == null ? null : body.get("externalUrl")).trim();
            if (!isHttpUrl(url)) {
                return AjaxResult.error("地址必须以 http:// 或 https:// 开头");
            }
            String hostErr = checkAllowedHost(url);
            if (!hostErr.isEmpty()) {
                return AjaxResult.error(hostErr);
            }
            String name = str(body == null ? null : body.get("name")).trim();
            if (name.isEmpty()) {
                // 只粘贴一个链接时，用 URL 末段兜底命名，管理员不用再想名字
                name = defaultNameOf(url);
            }
            if (name.isEmpty()) {
                return AjaxResult.error("请填写客户端名称");
            }
            ClientPackage p = new ClientPackage();
            p.setType(type);
            p.setName(name);
            p.setExternalUrl(url);
            p.setNotes(str(body == null ? null : body.get("notes")).trim());
            p.setSource(ClientPackage.SOURCE_EXTERNAL);
            p.setEnabled(body == null || body.get("enabled") == null || toBool(body.get("enabled"), true));
            p.setUploadedAt(now());
            if (ClientPackage.TYPE_CLOUD.equals(type)) {
                String target = str(body == null ? null : body.get("targetDir")).trim();
                if (target.isEmpty()) {
                    return AjaxResult.error("解包目录为必填项，请按制品 zip 内 versions/<版本目录>/ 的名称填写");
                }
                if (!isSafeDirName(target)) {
                    return AjaxResult.error("解包目录只允许字母、数字、点、下划线和横线（1-64 位）");
                }
                p.setTargetDir(target);
                String feed = str(body == null ? null : body.get("feedUrl")).trim();
                if (!feed.isEmpty() && !isHttpUrl(feed)) {
                    return AjaxResult.error("发布源地址必须以 http:// 或 https:// 开头");
                }
                p.setFeedUrl(feed);

                LinkProbe probe = probeLink(url);
                p.setContentLength(probe.length);
                p.setLastModified(probe.lastModified);
                p.setUrlProbedAt(now());

                String givenVersion = str(body == null ? null : body.get("version")).trim();
                p.setVersion(givenVersion.isEmpty() ? deriveVersion(probe) : givenVersion);

                String givenSha = str(body == null ? null : body.get("sha256")).trim().toLowerCase();
                if (!givenSha.isEmpty()) {
                    if (!isSha256(givenSha)) {
                        return AjaxResult.error("sha256 需要 64 位十六进制字符");
                    }
                    p.setSha256(givenSha);
                    p.setSha256Source(ClientPackage.SHA_MANUAL);
                } else if (!probe.sha.isEmpty()) {
                    // 上游自带校验头：直接采用，管理员什么都不用填
                    p.setSha256(probe.sha);
                    p.setSha256Source(probe.shaSource);
                }
                if (p.getVersion().isEmpty()) {
                    return AjaxResult.error("无法从上游派生版本号，请手填版本");
                }
            } else if (ClientPackage.TYPE_JAVA.equals(type)) {
                int jm = toInt(body.get("javaMajor"), 0);
                if (jm < 5 || jm > 100) {
                    return AjaxResult.error("Java 运行时直链需填写有效的主版本号（如 8 / 17 / 21 / 25）");
                }
                p.setJavaMajor(jm);
                p.setTargetDir("");
                String givenVersion = str(body.get("version")).trim();
                p.setVersion(givenVersion.isEmpty() ? "JDK " + jm : givenVersion);
                LinkProbe probe = probeLink(url);
                p.setContentLength(probe.length);
                p.setLastModified(probe.lastModified);
                p.setUrlProbedAt(now());
                String givenSha = str(body.get("sha256")).trim().toLowerCase();
                if (!givenSha.isEmpty()) {
                    if (!isSha256(givenSha)) {
                        return AjaxResult.error("sha256 需要 64 位十六进制字符");
                    }
                    p.setSha256(givenSha);
                    p.setSha256Source(ClientPackage.SHA_MANUAL);
                } else if (!probe.sha.isEmpty()) {
                    p.setSha256(probe.sha);
                    p.setSha256Source(probe.shaSource);
                }
            } else {
                p.setVersion(str(body == null ? null : body.get("version")).trim());
            }
            String id = saveWithAutoId(p);
            packages.put(id, p);
            refreshPages();
            String tip = ClientPackage.TYPE_JAVA.equals(type) ? "已登记 Java 运行时直链："
                    : (ClientPackage.TYPE_CLOUD.equals(type) ? "已登记直链客户端：" : "已登记外链客户端：");
            return AjaxResult.success(tip + name, vo(p));
        } catch (Throwable t) {
            return AjaxResult.error("登记失败：" + t.getMessage());
        }
    }

    /** 直链探测结果：能拿到的元数据尽量都拿，拿不到就留空，不阻塞登记。 */
    private static final class LinkProbe {
        long length;
        String lastModified = "";
        String sha = "";
        String shaSource = "";
    }

    /** 发布源轮询任务；不为空表示已经启动过。 */
    private volatile org.bukkit.scheduler.BukkitTask feedTask;

    @Override
    public void startFeedWatcher() {
        if (feedTask != null) {
            return;
        }
        int minutes = 10;
        try {
            minutes = Math.max(1, plugin.getConfig().getInt("cloud.update.feed-check-minutes", 10));
        } catch (Throwable ignored) {
        }
        long ticks = minutes * 60L * 20L;
        feedTask = plugin.getServer().getScheduler().runTaskTimerAsynchronously(
                plugin, this::checkFeeds, 20L * 30L, ticks);
        LOG.info("直链发布源轮询已启动：每 " + minutes + " 分钟检查一次");
    }

    /** 只检查"直链 + 配了发布源"的制品；发现新版本会更新记录，但不会打断正在跑的会话。 */
    private void checkFeeds() {
        for (ClientPackage p : packages.values()) {
            if (p == null || !p.isLink() || p.getFeedUrl().isEmpty()) {
                continue;
            }
            try {
                refreshFeed(p.getId());
            } catch (Throwable t) {
                LOG.log(Level.FINE, "检查发布源失败 " + p.getId() + ": " + t.getMessage());
            }
        }
    }

    /**
     * HEAD 探直链；不支持 HEAD 的对象存储退回 {@code Range: bytes=0-0} 拿总长。
     *
     * <p>只取响应头，不读 body —— 即使服务器忽略 Range 返回 200，也立刻断连，
     * 不会为了探测把 200MB 拖回本地。</p>
     */
    private LinkProbe probeLink(String url) {
        LinkProbe r = new LinkProbe();
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("HEAD");
            conn.setConnectTimeout(8_000);
            conn.setReadTimeout(8_000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "WebGame-ClientPackage/1.0");
            int code = conn.getResponseCode();
            if (code >= 200 && code < 400) {
                long len = conn.getContentLengthLong();
                if (len > 0) {
                    r.length = len;
                }
                r.lastModified = str(conn.getHeaderField("Last-Modified"));
                String checksum = str(conn.getHeaderField("X-Checksum-Sha256")).trim();
                if (isSha256(checksum)) {
                    r.sha = checksum.toLowerCase();
                    r.shaSource = ClientPackage.SHA_HEADER;
                }
            }
        } catch (Throwable ignored) {
            // 探测失败不影响登记：管理员仍可保存，之后由云机首次下载回填
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        if (r.length > 0) {
            return r;
        }
        HttpURLConnection range = null;
        try {
            range = (HttpURLConnection) new URL(url).openConnection();
            range.setRequestMethod("GET");
            range.setRequestProperty("Range", "bytes=0-0");
            range.setConnectTimeout(8_000);
            range.setReadTimeout(8_000);
            range.setInstanceFollowRedirects(true);
            range.setRequestProperty("User-Agent", "WebGame-ClientPackage/1.0");
            int code = range.getResponseCode();
            String contentRange = str(range.getHeaderField("Content-Range"));
            long total = parseTotal(contentRange);
            if (total <= 0) {
                long len = range.getContentLengthLong();
                if (len > 0) {
                    total = len;
                }
            }
            if (total > 0) {
                r.length = total;
            }
            if (r.lastModified.isEmpty()) {
                r.lastModified = str(range.getHeaderField("Last-Modified"));
            }
            if (r.sha.isEmpty()) {
                String checksum = str(range.getHeaderField("X-Checksum-Sha256")).trim();
                if (isSha256(checksum)) {
                    r.sha = checksum.toLowerCase();
                    r.shaSource = ClientPackage.SHA_HEADER;
                }
            }
            if (code >= 400) {
                LOG.log(Level.FINE, "直链探测返回 " + code + "：" + url);
            }
        } catch (Throwable ignored) {
            // 与 HEAD 同样：探测是尽力而为
        } finally {
            if (range != null) {
                range.disconnect();
            }
        }
        return r;
    }

    /** 解析 {@code Content-Range: bytes 0-0/219268934} 的总长。 */
    private static long parseTotal(String contentRange) {
        if (contentRange == null) {
            return 0;
        }
        int slash = contentRange.lastIndexOf('/');
        if (slash < 0) {
            return 0;
        }
        try {
            return Long.parseLong(contentRange.substring(slash + 1).trim());
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /**
     * 版本号跟着内容走：只用 Last-Modified 与 Content-Length 派生，不取 ETag
     * （部分 CDN 的 ETag 每次请求都变，会把版本号抖成发布事故）。
     */
    private static String deriveVersion(LinkProbe probe) {
        String stamp;
        if (probe.lastModified != null && !probe.lastModified.isEmpty()) {
            try {
                ZonedDateTime z = ZonedDateTime.parse(probe.lastModified, DateTimeFormatter.RFC_1123_DATE_TIME);
                stamp = z.withZoneSameInstant(ZoneOffset.UTC)
                        .format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
            } catch (Throwable ignored) {
                stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"));
            }
        } else {
            stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"));
        }
        return stamp + "-" + (probe.length > 0 ? String.valueOf(probe.length) : "0");
    }

    /** 白名单：空列表 = 允许所有；支持精确 host、{@code *.example.com} 后缀与单个 IP。 */
    private String checkAllowedHost(String url) {
        String host;
        try {
            host = new URL(url).getHost();
        } catch (Throwable t) {
            return "无法解析直链域名：" + url;
        }
        host = host == null ? "" : host.toLowerCase();
        boolean blockPrivate = false;
        try {
            blockPrivate = plugin.getConfig().getBoolean("cloud.update.block-private-hosts", false);
        } catch (Throwable ignored) {
        }
        if (blockPrivate && isPrivateHost(host)) {
            return "直链指向私网/回环地址 " + host + "，但 cloud.update.block-private-hosts 已开启";
        }
        List<String> allowed = new ArrayList<>();
        try {
            allowed = plugin.getConfig().getStringList("cloud.update.allowed-hosts");
        } catch (Throwable ignored) {
        }
        if (allowed == null || allowed.isEmpty()) {
            return "";
        }
        for (String rule : allowed) {
            if (rule == null) {
                continue;
            }
            String r = rule.trim().toLowerCase();
            if (r.isEmpty()) {
                continue;
            }
            if (r.startsWith("*.")) {
                if (host.endsWith(r.substring(1)) || host.equals(r.substring(2))) {
                    return "";
                }
            } else if (host.equals(r)) {
                return "";
            }
        }
        return "直链域名 " + host + " 不在 cloud.update.allowed-hosts 白名单里";
    }

    /** 只做粗判：回环、A/B/C 类私网、链路本地与 IPv6 本地地址。 */
    private static boolean isPrivateHost(String host) {
        if (host.isEmpty() || "localhost".equals(host) || "::1".equals(host) || "[::1]".equals(host)) {
            return true;
        }
        if (host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe80")) {
            return true;
        }
        String[] parts = host.split("\\.");
        if (parts.length != 4) {
            return false;
        }
        int a;
        int b;
        try {
            a = Integer.parseInt(parts[0]);
            b = Integer.parseInt(parts[1]);
        } catch (Throwable ignored) {
            return false;
        }
        if (a == 127 || a == 10 || a == 0) {
            return true;
        }
        if (a == 192 && b == 168) {
            return true;
        }
        if (a == 172 && b >= 16 && b <= 31) {
            return true;
        }
        return a == 169 && b == 254;
    }

    private static String defaultNameOf(String url) {
        try {
            String path = new URL(url).getPath();
            if (path == null || path.isEmpty()) {
                return "";
            }
            int slash = path.lastIndexOf('/');
            String leaf = slash >= 0 ? path.substring(slash + 1) : path;
            if (leaf.toLowerCase().endsWith(".zip")) {
                leaf = leaf.substring(0, leaf.length() - 4);
            }
            return leaf;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean isSafeDirName(String name) {
        return name != null && name.matches("[A-Za-z0-9._-]{1,64}");
    }

    private static boolean isSha256(String s) {
        return s != null && s.trim().matches("[A-Fa-f0-9]{64}");
    }

    // ===== 直链元数据：探测 / 发布源 / sha 回填 =====

    @Override
    public AjaxResult probe(String id) {
        ClientPackage p = find(id);
        if (p == null) {
            return AjaxResult.error("制品不存在：" + id);
        }
        if (!p.isLink()) {
            return AjaxResult.error("只有直链云游戏包支持探测，本机制品不在公网");
        }
        String hostErr = checkAllowedHost(p.getExternalUrl());
        if (!hostErr.isEmpty()) {
            return AjaxResult.error(hostErr);
        }
        LinkProbe probe = probeLink(p.getExternalUrl());
        long oldLength = p.getContentLength();
        String oldModified = p.getLastModified();
        boolean changed = (probe.length > 0 && oldLength > 0 && probe.length != oldLength)
                || (!probe.lastModified.isEmpty() && !oldModified.isEmpty()
                && !probe.lastModified.equals(oldModified));

        p.setContentLength(probe.length);
        p.setLastModified(probe.lastModified);
        p.setUrlProbedAt(now());
        if (!probe.sha.isEmpty() && !ClientPackage.SHA_MANUAL.equals(p.getSha256Source())) {
            p.setSha256(probe.sha);
            p.setSha256Source(ClientPackage.SHA_HEADER);
        }
        if (changed) {
            // 上游内容变了：版本号跟着走，旧的回填值不再可信
            p.setVersion(deriveVersion(probe));
            if (ClientPackage.SHA_AUTO.equals(p.getSha256Source())) {
                p.setSha256("");
                p.setSha256Source("");
            }
        }
        store.save(p);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("size", p.getContentLength());
        data.put("lastModified", p.getLastModified());
        data.put("version", p.getVersion());
        data.put("sha256Source", p.getSha256Source());
        data.put("changed", changed);
        return AjaxResult.success("已探测直链元数据", data);
    }

    @Override
    public AjaxResult refreshFeed(String id) {
        ClientPackage p = find(id);
        if (p == null) {
            return AjaxResult.error("制品不存在：" + id);
        }
        if (!p.isLink() || p.getFeedUrl().isEmpty()) {
            return AjaxResult.error("该制品没有配置发布源地址");
        }
        String hostErr = checkAllowedHost(p.getFeedUrl());
        if (!hostErr.isEmpty()) {
            return AjaxResult.error(hostErr);
        }
        String raw;
        try {
            raw = httpGet(p.getFeedUrl(), 8_000);
        } catch (Throwable t) {
            return AjaxResult.error("读取发布源失败：" + t.getMessage());
        }
        String version = jsonField(raw, "version");
        String url = jsonField(raw, "url");
        String sha = jsonField(raw, "sha256").toLowerCase();
        if (version.isEmpty()) {
            return AjaxResult.error("发布源内容缺少 version 字段");
        }
        if (!url.isEmpty() && !isHttpUrl(url)) {
            return AjaxResult.error("发布源给出的 url 不是 http(s) 地址");
        }
        if (!sha.isEmpty() && !isSha256(sha)) {
            return AjaxResult.error("发布源给出的 sha256 不合法");
        }
        if (version.equals(p.getVersion())) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("upToDate", true);
            data.put("version", version);
            return AjaxResult.success("已是最新版本 " + version, data);
        }
        if (!url.isEmpty()) {
            p.setExternalUrl(url);
        }
        p.setVersion(version);
        if (!sha.isEmpty()) {
            p.setSha256(sha);
            p.setSha256Source(ClientPackage.SHA_MANUAL);
        } else {
            p.setSha256("");
            p.setSha256Source("");
        }
        LinkProbe probe = probeLink(p.getExternalUrl());
        p.setContentLength(probe.length);
        p.setLastModified(probe.lastModified);
        p.setUrlProbedAt(now());
        if (!probe.sha.isEmpty() && p.getSha256().isEmpty()) {
            p.setSha256(probe.sha);
            p.setSha256Source(ClientPackage.SHA_HEADER);
        }
        store.save(p);
        refreshPages();
        LOG.info("直链制品 " + p.getId() + " 发布源发现新版本 " + version + "：" + p.getExternalUrl());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("upToDate", false);
        data.put("version", version);
        data.put("url", p.getExternalUrl());
        data.put("size", p.getContentLength());
        data.put("sha256Source", p.getSha256Source());
        return AjaxResult.success("发布源有新版本 " + version + "，已更新制品记录，等待下发", data);
    }

    @Override
    public AjaxResult backfillSha(String id, String sha256, long size) {
        ClientPackage p = find(id);
        if (p == null) {
            return AjaxResult.error("制品不存在：" + id);
        }
        String s = sha256 == null ? "" : sha256.trim().toLowerCase();
        if (!isSha256(s)) {
            return AjaxResult.error("回填的 sha256 不合法");
        }
        // 管理员手填的值有更高优先级，不被云机覆盖
        if (ClientPackage.SHA_MANUAL.equals(p.getSha256Source()) && !p.getSha256().isEmpty()) {
            return AjaxResult.success("该制品已有手填 sha256，保留原值", vo(p));
        }
        p.setSha256(s);
        p.setSha256Source(ClientPackage.SHA_AUTO);
        if (size > 0) {
            p.setContentLength(size);
        }
        p.setUrlProbedAt(now());
        store.save(p);
        LOG.info("直链制品 " + p.getId() + " 已按首次下载结果回填 sha256：" + s);
        return AjaxResult.success("已回填 sha256", vo(p));
    }

    private static String jsonField(String json, String name) {
        if (json == null || json.isEmpty()) {
            return "";
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"" + java.util.regex.Pattern.quote(name) + "\"\\s*:\\s*\"([^\"]*)\"")
                .matcher(json);
        return m.find() ? m.group(1) : "";
    }

    /** 只读发布源/探测这类小响应；最多读 64KB，避免被一个超大响应拖住。 */
    private static String httpGet(String url, int timeoutMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "WebGame-ClientPackage/1.0");
        try {
            InputStream in = conn.getInputStream();
            byte[] buf = new byte[65536];
            int n = 0;
            int r;
            while (n < buf.length && (r = in.read(buf, n, buf.length - n)) > 0) {
                n += r;
            }
            in.close();
            return new String(buf, 0, n, "UTF-8");
        } finally {
            conn.disconnect();
        }
    }

    // ===== 持久化 =====

    private void load() {
        Map<String, ClientPackage> loaded = new TreeMap<>();
        try {
            for (ClientPackage p : store.select(ClientPackage.class)) {
                if (p == null || p.getId().isEmpty()) {
                    continue;
                }
                normalize(p);
                normalizeCloudStorage(p);
                loaded.put(p.getId(), p);
            }
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "读取客户端制品失败: " + t);
        }
        packages.putAll(loaded);

        ensureBuiltinPackage();
        if (packages(ClientPackage.TYPE_CLOUD).isEmpty()) {
            seedLegacyZip();
        }
        refreshPages();
    }

    /**
     * 云游戏压缩包统一迁到 {@code packages/clients/<id>/}。
     *
     * <p>兼容两类旧位置：{@code packages/cloud/<id>/<zip>} 与根目录
     * {@code packages/cloud-client.zip}。只在启动加载时执行，失败则保留原路径。</p>
     */
    private void normalizeCloudStorage(ClientPackage p) {
        if (p == null || !p.isCloud() || p.isExternal()) {
            return;
        }
        String file = p.getFile();
        if (file.isEmpty() || file.startsWith("clients/")) {
            return;
        }
        File source = new File(packagesDir(), file);
        if (!source.isFile()) {
            return;
        }
        try {
            String fileName = source.getName();
            File dir = new File(packagesDir(), "clients/" + p.getId());
            ensureDir(dir);
            File target = new File(dir, fileName);
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            p.setFile("clients/" + p.getId() + "/" + fileName);
            p.setSize(target.length());
            store.save(p);

            File parent = source.getParentFile();
            if (parent != null && !parent.equals(packagesDir())
                    && parent.getAbsolutePath().startsWith(packagesDir().getAbsolutePath() + File.separator)) {
                File[] left = parent.listFiles();
                if (left != null && left.length == 0) {
                    deleteRecursively(parent);
                }
            }
            LOG.info("云游戏包 " + p.getId() + " 已迁入 packages/clients/" + p.getId() + "/");
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "迁移云游戏包目录失败 " + p.getId() + ": " + t);
        }
    }

    /** 保证内置 Eagler 制品存在；文件统一释放到 packages/eagler/&lt;数字 id&gt;/。 */
    private void ensureBuiltinPackage() {
        ClientPackage exist = null;
        for (ClientPackage p : packages.values()) {
            if (p.isBuiltin() && p.isEagler()) {
                exist = p;
                break;
            }
        }
        if (exist == null) {
            ClientPackage builtin = WebGameDataBootstrap.builtinPackage();
            String id = saveWithAutoId(builtin);
            String expected = "eagler/" + id;
            if (!expected.equals(builtin.getFile())) {
                builtin.setFile(expected);
                store.save(builtin);
            }
            packages.put(id, builtin);
            ensureBuiltinFiles(id);
            updateBuiltinMeta(builtin);
            return;
        }
        String id = exist.getId();
        String file = exist.getFile();
        if (file.startsWith("eagler-clients/") || file.isEmpty()) {
            exist.setFile("eagler/" + id);
            exist.setEntryPath("index.html");
            store.save(exist);
        }
        ensureBuiltinFiles(id);
        updateBuiltinMeta(exist);
    }

    /** 内置制品首次释放后补齐大小、文件数与入口 SHA-256，避免表里长期是 0。 */
    private void updateBuiltinMeta(ClientPackage p) {
        File index = new File(packagesDir(), "eagler/" + p.getId() + "/index.html");
        if (!index.isFile()) {
            return;
        }
        try {
            String sha = sha256(index);
            int files = 1;
            File sidecar = new File(index.getParentFile(), "eagler-bootstrap.js");
            if (sidecar.isFile()) {
                files++;
            }
            if (p.getSize() == index.length() && p.getFiles() == files && sha.equals(p.getSha256())) {
                return;
            }
            p.setSize(index.length());
            p.setFiles(files);
            p.setSha256(sha);
            store.save(p);
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "计算内置 Eagler 制品元数据失败: " + t);
        }
    }

    @Override
    public String builtinPackageId() {
        for (ClientPackage p : packages.values()) {
            if (p.isBuiltin() && p.isEagler()) {
                return p.getId();
            }
        }
        return "";
    }

    /**
     * 内置 Eagler 的两份文件随 jar 发布。
     *
     * <p>index.html（31 MB 第三方客户端）只在缺失时释放，绝不覆盖；而
     * {@code eagler-bootstrap.js} 是我们自己维护的引导脚本——它承载"连接阶段提示、
     * 失败原因、重试"这些排障逻辑，如果也沿用"存在就不覆盖"，插件升级后现场会永远
     * 停在旧版本（今天就是这样：jar 里改了、磁盘上还是旧脚本）。所以这里按
     * <b>内容标记</b>判断：文件里带我们自己的 bootstrap 头注释就视为可升级的自家产物，
     * 与 jar 内容不一致时先备份再覆盖；管理员自己换过的脚本不带该标记，原样保留。</p>
     */
    private void ensureBuiltinFiles(String id) {
        File dir = new File(packagesDir(), "eagler/" + id);
        for (String name : new String[]{"index.html", "eagler-bootstrap.js"}) {
            File target = new File(dir, name);
            boolean ours = "eagler-bootstrap.js".equals(name);
            byte[] packaged = null;
            if (!target.isFile() || ours) {
                packaged = readResource("packages/eagler/1/" + name);
            }
            if (target.isFile()) {
                if (packaged == null) {
                    continue;
                }
                if (!isOurBootstrap(target)) {
                    LOG.info("检测到管理员替换的 " + target.getName() + "，保留现场不覆盖");
                    continue;
                }
                if (sameContent(target, packaged)) {
                    continue;
                }
                try {
                    File bak = new File(dir, name + ".bak-" + new java.text.SimpleDateFormat(
                            "yyyyMMdd-HHmmss").format(new java.util.Date()));
                    Files.copy(target.toPath(), bak.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    Files.write(target.toPath(), packaged);
                    LOG.info("已升级内置引导脚本 " + target.getPath() + "（旧文件备份为 "
                            + bak.getName() + "）");
                } catch (Throwable t) {
                    LOG.log(Level.WARNING, "升级引导脚本失败 " + name + ": " + t);
                }
                continue;
            }
            if (packaged == null) {
                LOG.log(Level.WARNING, "jar 内缺少内置 Eagler 资源 packages/eagler/1/" + name);
                continue;
            }
            try {
                ensureDir(dir);
                Files.write(target.toPath(), packaged);
                LOG.info("已释放内置 Eagler 资源 " + target.getPath());
            } catch (Throwable t) {
                LOG.log(Level.WARNING, "释放内置 Eagler 资源失败 " + name + ": " + t);
            }
        }
    }

    /** 读 jar 内资源为字节；缺失返回 null。 */
    private byte[] readResource(String path) {
        try (InputStream in = plugin.getResource(path)) {
            if (in == null) {
                return null;
            }
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "读取 jar 资源失败 " + path + ": " + t);
            return null;
        }
    }

    /** 磁盘上的 bootstrap 是否是我们自己发布的版本（靠头注释标记判定）。 */
    private boolean isOurBootstrap(File f) {
        try {
            String head = new String(Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.UTF_8);
            return head.indexOf("WebGame auto-join bootstrap") >= 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean sameContent(File f, byte[] packaged) {
        try {
            return java.util.Arrays.equals(Files.readAllBytes(f.toPath()), packaged);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 没有云游戏包但存在 packages/cloud-client.zip 时，登记并迁入 packages/clients/&lt;id&gt;/。 */
    private void seedLegacyZip() {
        File legacy = new File(packagesDir(), "cloud-client.zip");
        if (!legacy.isFile()) {
            return;
        }
        try {
            ClientPackage p = new ClientPackage();
            p.setType(ClientPackage.TYPE_CLOUD);
            p.setName("旧 cloud-client.zip");
            p.setVersion(DEFAULT_TARGET_DIR);
            p.setTargetDir(DEFAULT_TARGET_DIR);
            p.setSha256(sha256(legacy));
            p.setSize(legacy.length());
            p.setFiles(countZipEntries(legacy));
            p.setUploadedAt(now());
            p.setEnabled(true);
            p.setSource(ClientPackage.SOURCE_UPLOADED);
            String id = saveWithAutoId(p);
            File dir = new File(packagesDir(), "clients/" + id);
            ensureDir(dir);
            File target = new File(dir, "cloud-client.zip");
            Files.move(legacy.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            p.setFile("clients/" + id + "/cloud-client.zip");
            p.setSize(target.length());
            store.save(p);
            packages.put(id, p);
            plugin.getLogger().info("已把既有 cloud-client.zip 迁入 packages/clients/" + id + "/");
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "登记既有 cloud-client.zip 失败: " + t);
        }
    }

    private void refreshPages() {
        if (plugin.getCloudClientPages() != null) {
            plugin.getCloudClientPages().refreshClientPackages();
        }
    }

    // ===== 展示 =====

    private ClientPackageVo vo(ClientPackage p) {
        if (p == null) {
            return null;
        }
        ClientPackageVo vo = new ClientPackageVo(p);
        vo.setUrl(urlOf(p));
        if (p.isEagler()) {
            vo.setReferenceCount(countEaglerRefs(p.getId()));
        }
        return vo;
    }

    private List<ClientPackageVo> toVos(String type) {
        List<ClientPackageVo> rows = new ArrayList<>();
        for (ClientPackage p : packages(type)) {
            ensureFingerprint(p);
            rows.add(vo(p));
        }
        return rows;
    }

    private int countEaglerRefs(String packageId) {
        int count = 0;
        try {
            for (ClientVersion v : store.select(ClientVersion.class)) {
                if (v != null && packageId.equals(v.getPackageId())) {
                    count++;
                }
            }
        } catch (Throwable ignored) {
        }
        return count;
    }

    private String disableReason(ClientPackage p) {
        if (p.isBuiltin()) {
            return "内置客户端包不可停用";
        }
        if (p.isEagler() && countEaglerRefs(p.getId()) > 0) {
            return "该 Eagler 客户端包仍被 " + countEaglerRefs(p.getId())
                    + " 个 Eagler 客户端引用，不能停用";
        }
        return "";
    }

    private void normalize(ClientPackage p) {
        if (p.getType().isEmpty()) {
            p.setType(ClientPackage.TYPE_CLOUD);
        }
        if (p.getSource().isEmpty()) {
            p.setSource(p.isBuiltin() ? ClientPackage.SOURCE_BUILTIN : ClientPackage.SOURCE_UPLOADED);
        }
        if (p.getName().isEmpty()) {
            p.setName(p.getId());
        }
        if (p.isExternal() && p.getFile().isEmpty()) {
            p.setEnabled(p.isEnabled());
        }
    }

    private void ensureFingerprint(ClientPackage p) {
        if (p == null || p.isExternal() || p.isBuiltin()
                || (p.getSha256() != null && !p.getSha256().isEmpty())) {
            return;
        }
        File f = new File(packagesDir(), p.getFile());
        if (!f.isFile()) {
            return;
        }
        try {
            p.setSha256(sha256(f));
            p.setSize(f.length());
            if (p.isCloud()) {
                p.setFiles(countZipEntries(f));
            }
        } catch (Throwable ignored) {
        }
    }

    // ===== 工具 =====

    private File packagesDir() {
        return new File(plugin.getDataFolder(), "packages");
    }

    private File uploadDir() {
        return new File(packagesDir(), ".upload");
    }

    private static String normalizeType(String raw) {
        String type = raw == null ? "" : raw.trim().toLowerCase();
        if (type.isEmpty() || "all".equals(type)) {
            return "";
        }
        if (ClientPackage.TYPE_EAGLER.equals(type) || ClientPackage.TYPE_CLOUD.equals(type)
                || ClientPackage.TYPE_JAVA.equals(type)) {
            return type;
        }
        return "";
    }

    private static String safeFileName(String raw) {
        String name = raw == null ? "" : raw.trim().replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        if (!name.matches("[A-Za-z0-9._-]{1,128}")) {
            return "";
        }
        return name;
    }

    private static String validateTargetDir(String raw) {
        String v = raw == null ? "" : raw.trim();
        if (!v.matches("[A-Za-z0-9._-]{1,64}")) {
            throw new IllegalArgumentException("解包目录只能包含字母、数字、下划线、点、短横线（1-64 位）");
        }
        return v;
    }

    private String validateEntryPath(ClientPackage p, String raw) {
        String entry = raw == null ? "" : raw.trim().replace('\\', '/');
        if (entry.isEmpty() || entry.contains("..") || entry.startsWith("/")) {
            return "";
        }
        String lower = entry.toLowerCase();
        if (!lower.endsWith(".html") && !lower.endsWith(".htm")) {
            return "";
        }
        File root = new File(new File(packagesDir(), p.getFile()), entry);
        return root.isFile() ? entry : "";
    }

    private static String findEaglerEntry(File dir) {
        List<String> html = new ArrayList<>();
        collectHtml(dir, "", html);
        if (html.isEmpty()) {
            return "";
        }
        for (String path : html) {
            if ("index.html".equalsIgnoreCase(path) || "index.htm".equalsIgnoreCase(path)) {
                return path;
            }
        }
        String best = "";
        int bestDepth = Integer.MAX_VALUE;
        for (String path : html) {
            String fileName = path.substring(path.lastIndexOf('/') + 1);
            if ("index.html".equalsIgnoreCase(fileName) || "index.htm".equalsIgnoreCase(fileName)) {
                int depth = path.split("/").length;
                if (depth < bestDepth) {
                    bestDepth = depth;
                    best = path;
                }
            }
        }
        if (!best.isEmpty()) {
            return best;
        }
        return html.size() == 1 ? html.get(0) : "";
    }

    private static void collectHtml(File dir, String prefix, List<String> out) {
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        for (File f : files) {
            String rel = prefix.isEmpty() ? f.getName() : prefix + "/" + f.getName();
            if (f.isDirectory()) {
                collectHtml(f, rel, out);
            } else {
                String lower = f.getName().toLowerCase();
                if (lower.endsWith(".html") || lower.endsWith(".htm")) {
                    out.add(rel);
                }
            }
        }
    }

    /**
     * 云游戏 zip：根目录或唯一一层子目录里必须有 mods/versions，
     * 且必须包含与申报解包目录一致的 versions/&lt;targetDir&gt;/&lt;targetDir&gt;.json，
     * 否则云机启动时会找不到版本 JSON（表现为 stream-server 409）。
     */
    private static int validateCloudZip(File zip, String targetDir) throws Exception {
        try (ZipFile zf = new ZipFile(zip)) {
            boolean mods = false;
            boolean versions = false;
            int count = 0;
            java.util.Set<String> versionDirs = new java.util.TreeSet<>();
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) {
                    continue;
                }
                count++;
                String n = e.getName().replace('\\', '/');
                if (n.startsWith("mods/") || n.contains("/mods/")) {
                    mods = true;
                }
                if (n.startsWith("versions/") || n.contains("/versions/")) {
                    versions = true;
                }
                String[] parts = n.split("/");
                String dirVersion = "";
                String fileName = "";
                if (parts.length == 3 && "versions".equals(parts[0])) {
                    dirVersion = parts[1];
                    fileName = parts[2];
                } else if (parts.length == 4 && "versions".equals(parts[1])) {
                    dirVersion = parts[2];
                    fileName = parts[3];
                }
                if (!dirVersion.isEmpty() && fileName.equals(dirVersion + ".json")
                        && dirVersion.matches("[A-Za-z0-9._-]{1,64}")) {
                    versionDirs.add(dirVersion);
                }
            }
            if (!mods && !versions) {
                throw new IllegalArgumentException("zip 里找不到 mods/ 或 versions/，不像 Minecraft 客户端目录");
            }
            if (versionDirs.isEmpty()) {
                throw new IllegalArgumentException("zip 内未找到 versions/<版本目录>/<版本目录>.json，"
                        + "不是可启动的 Minecraft 客户端目录，请检查压缩包是否缺少 versions 目录或打包层级过深");
            }
            if (targetDir == null || targetDir.trim().isEmpty() || !versionDirs.contains(targetDir.trim())) {
                throw new IllegalArgumentException("解包目录与压缩包内容不匹配：zip 内 versions/ 下发现 "
                        + String.join("、", versionDirs) + "，没有「" + (targetDir == null ? "" : targetDir.trim())
                        + "」。请从发现的版本中选择，或重新打包正确的客户端");
            }
            return count;
        }
    }

    /**
     * Java 运行时 zip 校验：必须有 bin/javaw.exe（或 bin/java）与 release，
     * 且 release 的 JAVA_VERSION 解析出的主版本必须与申报的 javaMajor 一致。
     * 返回实际读到的 JAVA_VERSION 字符串。
     */
    private static String validateJavaZip(File zip, int expectedMajor) throws Exception {
        try (ZipFile zf = new ZipFile(zip)) {
            ZipEntry releaseEntry = null;
            boolean javaBin = false;
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) {
                    continue;
                }
                String n = e.getName().replace('\\', '/');
                if (n.equals("release") || n.endsWith("/release")) {
                    if (releaseEntry == null) {
                        releaseEntry = e;
                    }
                }
                if (n.endsWith("/bin/javaw.exe") || n.equals("bin/javaw.exe")
                        || n.endsWith("/bin/java.exe") || n.equals("bin/java.exe")
                        || n.endsWith("/bin/java") || n.equals("bin/java")) {
                    javaBin = true;
                }
            }
            if (!javaBin) {
                throw new IllegalArgumentException("Java 运行时 zip 内未找到 bin/javaw.exe（或 bin/java），不是完整的 JDK 目录包");
            }
            if (releaseEntry == null) {
                throw new IllegalArgumentException("Java 运行时 zip 内未找到 release 文件，无法核对 JDK 主版本");
            }
            StringBuilder sb = new StringBuilder();
            try (java.io.InputStream in = zf.getInputStream(releaseEntry)) {
                byte[] buf = new byte[2048];
                int r;
                while ((r = in.read(buf)) > 0 && sb.length() < 65536) {
                    sb.append(new String(buf, 0, r, java.nio.charset.StandardCharsets.UTF_8));
                }
            }
            String javaVersion = "";
            for (String line : sb.toString().split("\\n")) {
                String t = line.trim();
                if (t.startsWith("JAVA_VERSION=")) {
                    javaVersion = t.substring("JAVA_VERSION=".length()).trim();
                    if (javaVersion.startsWith("\"") && javaVersion.endsWith("\"") && javaVersion.length() >= 2) {
                        javaVersion = javaVersion.substring(1, javaVersion.length() - 1);
                    }
                    break;
                }
            }
            int major = parseJavaMajor(javaVersion);
            if (major <= 0) {
                throw new IllegalArgumentException("无法从 release 文件的 JAVA_VERSION 解析主版本号");
            }
            if (major != expectedMajor) {
                throw new IllegalArgumentException("zip 内实际 JDK 为 " + javaVersion + "（主版本 " + major
                        + "），与填写的 Java 主版本 " + expectedMajor + " 不一致，请核对后再上传");
            }
            return javaVersion;
        }
    }

    /** 解析 JAVA_VERSION：1.8.0_xx → 8，17.0.2 → 17，21 → 21；失败返回 0。 */
    public static int parseJavaMajor(String javaVersion) {
        if (javaVersion == null) {
            return 0;
        }
        String v = javaVersion.trim();
        if (v.startsWith("1.")) {
            v = v.substring(2);
        }
        int dot = 0;
        while (dot < v.length() && Character.isDigit(v.charAt(dot))) {
            dot++;
        }
        if (dot == 0) {
            return 0;
        }
        try {
            return Integer.parseInt(v.substring(0, dot));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static int extractZip(File zip, File dir) throws Exception {
        int count = 0;
        String base = dir.getCanonicalPath() + File.separator;
        java.io.InputStream raw = new java.io.BufferedInputStream(new java.io.FileInputStream(zip));
        try (ZipInputStream zin = new ZipInputStream(raw)) {
            ZipEntry entry;
            while ((entry = zin.getNextEntry()) != null) {
                String name = entry.getName();
                if (name == null || name.trim().isEmpty()) {
                    continue;
                }
                File out = new File(dir, name);
                if (!out.getCanonicalPath().startsWith(base)) {
                    throw new java.io.IOException("压缩包包含非法路径: " + name);
                }
                if (entry.isDirectory()) {
                    ensureDir(out);
                } else {
                    ensureDir(out.getParentFile());
                    try (java.io.FileOutputStream fos = new java.io.FileOutputStream(out)) {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = zin.read(buf)) > 0) {
                            fos.write(buf, 0, n);
                        }
                    }
                    count++;
                }
                zin.closeEntry();
            }
        }
        return count;
    }

    private static int countZipEntries(File zip) throws Exception {
        int count = 0;
        try (ZipFile zf = new ZipFile(zip)) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                if (!en.nextElement().isDirectory()) {
                    count++;
                }
            }
        }
        return count;
    }

    private static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (java.io.InputStream in = Files.newInputStream(f.toPath())) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
        }
        StringBuilder sb = new StringBuilder(64);
        for (byte b : md.digest()) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private static String now() {
        return LocalDateTime.now().format(TIME_FMT);
    }

    private static void ensureDir(File d) {
        if (d != null && !d.isDirectory() && !d.mkdirs() && !d.isDirectory()) {
            throw new IllegalStateException("无法创建目录: " + d);
        }
    }

    private static void deleteQuietly(File f) {
        try {
            if (f != null && f.exists()) {
                Files.delete(f.toPath());
            }
        } catch (Throwable ignored) {
        }
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) {
            return;
        }
        File[] children = f.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        if (!f.delete()) {
            f.deleteOnExit();
        }
    }

    private static boolean isZip(String fileName) {
        return fileName != null && fileName.toLowerCase().endsWith(".zip");
    }

    private static boolean isHttpUrl(String url) {
        if (url == null) {
            return false;
        }
        String u = url.trim().toLowerCase();
        return u.startsWith("http://") || u.startsWith("https://");
    }

    private static int suffix(String id) {
        String raw = id == null ? "" : id;
        int dash = raw.lastIndexOf('-');
        if (dash >= 0) {
            raw = raw.substring(dash + 1);
        }
        return toInt(raw, 0);
    }

    private static String sanitizeLegacyId(String id) {
        String raw = id == null ? "" : id.trim();
        return raw.matches("[A-Za-z0-9_.-]{1,32}") ? raw : "legacy";
    }

    private static int compareId(String a, String b) {
        int x = suffix(a);
        int y = suffix(b);
        return x != y ? Integer.compare(x, y) : String.valueOf(a).compareTo(String.valueOf(b));
    }

    private static final class UploadSession {
        final String uploadId;
        final File part;
        final String type;
        final String fileName;
        final String name;
        final String version;
        final String targetDir;
        final long size;
        final int javaMajor;
        int nextIndex;

        UploadSession(String uploadId, File part, String type, String fileName, String name,
                      String version, String targetDir, long size) {
            this(uploadId, part, type, fileName, name, version, targetDir, size, 0);
        }

        UploadSession(String uploadId, File part, String type, String fileName, String name,
                      String version, String targetDir, long size, int javaMajor) {
            this.uploadId = uploadId;
            this.part = part;
            this.type = type;
            this.fileName = fileName;
            this.name = name;
            this.version = version;
            this.targetDir = targetDir;
            this.size = size;
            this.javaMajor = javaMajor;
        }
    }
}
