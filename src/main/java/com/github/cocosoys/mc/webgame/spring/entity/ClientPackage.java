package com.github.cocosoys.mc.webgame.spring.entity;

import com.dlz.db.annotation.IdType;
import com.dlz.db.annotation.TableField;
import com.dlz.db.annotation.TableId;
import com.dlz.db.annotation.TableName;

/**
 * 统一客户端制品（Eagler 包 / 云游戏包）。
 *
 * <p>包文件统一托管在 {@code plugins/WebGame/packages/}：</p>
 * <ul>
 *   <li>云游戏：{@code packages/clients/<id>/<zip>}，{@code file} 为相对 packages 的路径；</li>
 *   <li>Eagler：{@code packages/eagler/<id>/}，{@code file} 为目录，{@code entryPath} 为入口；</li>
 *   <li>内置 Eagler：同样落在 {@code packages/eagler/<id>/}，首次启动从 jar 释放；</li>
 *   <li>外链 Eagler：不落盘，{@code externalUrl} 即客户端地址；</li>
 *   <li>直链云游戏包：同样不落盘，{@code externalUrl} 是公网可下载的 zip 直链，
 *       由云机自己拉取，{@code feedUrl} 可选指向一个 {@code latest.json} 发布源。</li>
 * </ul>
 */
@TableName("client-packages")
public class ClientPackage {

    public static final String TYPE_EAGLER = "eagler";
    public static final String TYPE_CLOUD = "cloud";
    public static final String TYPE_JAVA = "java";

    public static final String SOURCE_BUILTIN = "builtin";
    public static final String SOURCE_UPLOADED = "uploaded";
    public static final String SOURCE_EXTERNAL = "external";

    /** sha256 的来源：管理员手填 / 上游校验头 / 首次下载后由云机回填 / 空=未校验。 */
    public static final String SHA_MANUAL = "manual";
    public static final String SHA_HEADER = "header";
    public static final String SHA_AUTO = "auto";

    /** SOYS 自增数字主键（YAML 根键 / MySQL id），不再使用 eagler-N / cloud-N 业务编号。 */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    /** eagler / cloud / java（Java 运行时 zip，下发到云机 resources\game\minecraft\java\jdk-<javaMajor>）。 */
    @TableField("package_type")
    private String packageType = TYPE_CLOUD;
    /** Java 运行时制品的主版本号（如 8 / 17 / 21 / 25）；非 java 类型恒为 0。 */
    @TableField("java_major")
    private int javaMajor = 0;
    private String name = "";
    private String version = "";
    /** 相对 packages/ 的文件或目录。 */
    private String file = "";
    /** Eagler 入口文件（相对 file 目录）。 */
    @TableField("entry_path")
    private String entryPath = "";
    /** 云游戏解包目录。 */
    @TableField("target_dir")
    private String targetDir = "";
    /** 外链 Eagler 地址 / 直链云游戏包地址。 */
    @TableField("external_url")
    private String externalUrl = "";
    private String sha256 = "";
    /** sha256 的来源，见 {@code SHA_*}；空表示未校验（直链首次下发的默认状态）。 */
    @TableField("sha256_source")
    private String sha256Source = "";
    /** HEAD 探测到的 Content-Length（0 = 未知）。用于大小展示与"上游是否变了"的判定。 */
    @TableField("content_length")
    private long contentLength;
    /** HEAD 探测到的 Last-Modified（原样字符串，空 = 上游没给）。 */
    @TableField("last_modified")
    private String lastModified = "";
    /** 最近一次探测/回填时间，便于 ERP 判断元数据是否过期。 */
    @TableField("url_probed_at")
    private String urlProbedAt = "";
    /** 可选的发布源：一个返回版本元数据的 latest.json，留空表示只在手动添加时探测。 */
    @TableField("feed_url")
    private String feedUrl = "";
    private long size;
    private int files;
    @TableField("uploaded_at")
    private String uploadedAt = "";
    private boolean enabled = true;
    private String source = SOURCE_UPLOADED;
    private String notes = "";

    public String getId() {
        return id == null || id <= 0 ? "" : String.valueOf(id);
    }

    public void setId(String id) {
        if (id == null || id.trim().isEmpty()) {
            this.id = null;
            return;
        }
        try {
            long parsed = Long.parseLong(id.trim());
            this.id = parsed > 0 ? parsed : null;
        } catch (NumberFormatException e) {
            this.id = null;
        }
    }

    /** 数字主键（未知时 0）。内部排序/落盘用，对外统一暴露字符串 getId()。 */
    public long getIdValue() {
        return id == null ? 0L : id;
    }

    /** 对外 JSON 字段名用 type，数据库列名仍是 package_type。 */
    public String getType() {
        return packageType == null ? "" : packageType;
    }

    public void setType(String type) {
        this.packageType = type == null ? "" : type.trim().toLowerCase();
    }

    public String getPackageType() {
        return getType();
    }

    public void setPackageType(String packageType) {
        setType(packageType);
    }

    public boolean isEagler() {
        return TYPE_EAGLER.equals(getType());
    }

    public boolean isCloud() {
        return TYPE_CLOUD.equals(getType());
    }

    public boolean isJava() {
        return TYPE_JAVA.equals(getType());
    }

    public int getJavaMajor() {
        return javaMajor;
    }

    public void setJavaMajor(int javaMajor) {
        this.javaMajor = javaMajor;
    }

    public String getName() {
        return name == null ? "" : name;
    }

    public void setName(String name) {
        this.name = name == null ? "" : name.trim();
    }

    public String getVersion() {
        return version == null ? "" : version;
    }

    public void setVersion(String version) {
        this.version = version == null ? "" : version.trim();
    }

    public String getFile() {
        return file == null ? "" : file.replace('\\', '/');
    }

    public void setFile(String file) {
        this.file = file == null ? "" : file.trim().replace('\\', '/');
    }

    public String getEntryPath() {
        return entryPath == null ? "" : entryPath.replace('\\', '/');
    }

    public void setEntryPath(String entryPath) {
        this.entryPath = entryPath == null ? "" : entryPath.trim().replace('\\', '/');
    }

    public String getTargetDir() {
        return targetDir == null ? "" : targetDir;
    }

    public void setTargetDir(String targetDir) {
        this.targetDir = targetDir == null ? "" : targetDir.trim();
    }

    public String getExternalUrl() {
        return externalUrl == null ? "" : externalUrl;
    }

    public void setExternalUrl(String externalUrl) {
        this.externalUrl = externalUrl == null ? "" : externalUrl.trim();
    }

    public String getSha256() {
        return sha256 == null ? "" : sha256;
    }

    public void setSha256(String sha256) {
        this.sha256 = sha256 == null ? "" : sha256;
    }

    public String getSha256Source() {
        return sha256Source == null ? "" : sha256Source;
    }

    public void setSha256Source(String sha256Source) {
        this.sha256Source = sha256Source == null ? "" : sha256Source.trim();
    }

    public long getContentLength() {
        return contentLength;
    }

    public void setContentLength(long contentLength) {
        this.contentLength = contentLength < 0 ? 0 : contentLength;
    }

    public String getLastModified() {
        return lastModified == null ? "" : lastModified;
    }

    public void setLastModified(String lastModified) {
        this.lastModified = lastModified == null ? "" : lastModified.trim();
    }

    public String getUrlProbedAt() {
        return urlProbedAt == null ? "" : urlProbedAt;
    }

    public void setUrlProbedAt(String urlProbedAt) {
        this.urlProbedAt = urlProbedAt == null ? "" : urlProbedAt.trim();
    }

    public String getFeedUrl() {
        return feedUrl == null ? "" : feedUrl;
    }

    public void setFeedUrl(String feedUrl) {
        this.feedUrl = feedUrl == null ? "" : feedUrl.trim();
    }

    public long getSize() {
        return size;
    }

    public void setSize(long size) {
        this.size = size;
    }

    public int getFiles() {
        return files;
    }

    public void setFiles(int files) {
        this.files = files;
    }

    public String getUploadedAt() {
        return uploadedAt == null ? "" : uploadedAt;
    }

    public void setUploadedAt(String uploadedAt) {
        this.uploadedAt = uploadedAt == null ? "" : uploadedAt;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getSource() {
        return source == null ? SOURCE_UPLOADED : source;
    }

    public void setSource(String source) {
        this.source = source == null ? SOURCE_UPLOADED : source;
    }

    public boolean isBuiltin() {
        return SOURCE_BUILTIN.equals(getSource());
    }

    public boolean isExternal() {
        return SOURCE_EXTERNAL.equals(getSource());
    }

    /** 直链制品（云游戏包或 Java 运行时）：制品不在本机，由云机按 {@code externalUrl} 自行下载。 */
    public boolean isLink() {
        return (isCloud() || isJava()) && isExternal() && !getExternalUrl().isEmpty();
    }

    /** 是否需要 sha256 才能安全下发（直链首次未回填时是 false）。 */
    public boolean hasSha() {
        return !getSha256().trim().isEmpty();
    }

    public String getNotes() {
        return notes == null ? "" : notes;
    }

    public void setNotes(String notes) {
        this.notes = notes == null ? "" : notes;
    }

    /**
     * ClientVersion.path 使用的入口：外链返回 URL；内置/上传 Eagler 返回 packages/...。
     */
    public String getStoragePath() {
        if (isExternal()) {
            return getExternalUrl();
        }
        if (isEagler()) {
            String base = getFile();
            if (base.isEmpty()) {
                return "";
            }
            String entry = getEntryPath();
            return entry.isEmpty() ? "packages/" + base : "packages/" + base + "/" + entry;
        }
        if (getFile().isEmpty()) {
            return "";
        }
        return "packages/" + getFile();
    }

    /** Web 托管路径（云游戏包/Java 运行时可直接下载；Eagler 包可用于预览）。 */
    public String getPublicPath() {
        if (isExternal() || getFile().isEmpty()) {
            return "";
        }
        if (isCloud() || isJava()) {
            return "/cloud/client/" + getFile();
        }
        String entry = getEntryPath();
        return "/cloud/client/" + getFile() + (entry.isEmpty() ? "" : "/" + entry);
    }

    /** 列表展示的入口/解包目录。 */
    public String getDisplayPath() {
        if (isExternal()) {
            return getExternalUrl();
        }
        if (isEagler()) {
            return getStoragePath();
        }
        if (isJava()) {
            return "resources/game/minecraft/java/jdk-" + getJavaMajor();
        }
        return getTargetDir();
    }
}
