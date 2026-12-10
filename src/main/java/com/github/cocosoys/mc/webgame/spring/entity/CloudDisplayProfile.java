package com.github.cocosoys.mc.webgame.spring.entity;

import com.dlz.db.annotation.IdType;
import com.dlz.db.annotation.TableField;
import com.dlz.db.annotation.TableId;
import com.dlz.db.annotation.TableName;

/**
 * 云游戏「显示参数」配置：全局默认一份，每台云机可选一份覆盖。
 *
 * <p>为什么要这张表，而不是继续写在云机的 {@code stream-config.toml} 里：显示参数
 * 是<b>业务侧</b>决定的东西（这组玩家用不用真全屏、任务栏藏不藏、GUI 缩放多大），
 * 换一台云机、换一个游戏服都不该重新登录那台机器改配置。放在这里，ERP 里点一下就能改，
 * 数据跟 {@code cloud-clients.yml} 在一起，随时能整体迁到 MySQL。</p>
 *
 * <p>层级：{@code scope="*"} 是全局默认；{@code scope="<云机 id>"} 是单机覆盖。
 * 解析时先找单机、没有再回落全局。会话启动前一次性下发到云机，因此是
 * "下次会话生效"，不会在游戏跑到一半改窗口形态（MC 只在启动时读 options.txt，
 * 中途改会被退出时的内存状态整份盖回去）。</p>
 */
@TableName("cloud-display")
public class CloudDisplayProfile {

    /** 全局默认行的 scope 值。 */
    public static final String SCOPE_GLOBAL = "*";

    /** 真全屏：options.txt 写 fullscreen:true，窗口是 WS_POPUP 的整屏。 */
    public static final String MODEL_EXCLUSIVE = "exclusive";
    /** 窗口化：调试/多窗口用，会在桌面上留标题栏与边框。 */
    public static final String MODEL_WINDOWED = "windowed";

    /** 交给 kiosk 决定（kiosk 开=藏）。 */
    public static final String TASKBAR_AUTO = "auto";
    /** 永远藏：不管 kiosk，串流期间任务栏一定不出现。 */
    public static final String TASKBAR_ALWAYS = "always";
    /** 永远不藏：纯桌面串流用，别动别人的任务栏。 */
    public static final String TASKBAR_NEVER = "never";

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** {@code "*"}=全局默认，其余是云机 id。 */
    private String scope = SCOPE_GLOBAL;

    /** {@link #MODEL_EXCLUSIVE} / {@link #MODEL_WINDOWED}。 */
    private String model = MODEL_EXCLUSIVE;

    /** 目标窗口宽；0 = 跟随串流分辨率（推荐，避免 1920×1080 再加上边框就越界）。 */
    private int width;

    /** 目标窗口高；0 = 跟随串流分辨率。 */
    private int height;

    /** {@link #TASKBAR_AUTO} / {@link #TASKBAR_ALWAYS} / {@link #TASKBAR_NEVER}。 */
    private String taskbar = TASKBAR_ALWAYS;

    /**
     * GUI 缩放：1–4 显式写入 options.txt。
     *
     * 默认 2 而不是 0：云机侧对 `guiScale <= 0` 的处理是**落成 2**（不能让 GUI 缩放为 0），
     * 所以把 0 当"出厂默认"只是纸面语义 —— ERP 表单最小也只能选 1，管理员的输入永远
     * 落不到 0。字段默认值取 2，读出来的值和真正生效的值才是同一个数。
     */
    @TableField("gui_scale")
    private int guiScale = 2;

    /** 帧率上限：0 = 不改，其余写入 options.txt 的 maxFps。 */
    @TableField("max_fps")
    private int maxFps = 120;

    /** 最后修改时间（字符串，ERP 展示用）。 */
    @TableField("updated_at")
    private String updatedAt = "";

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getScope() {
        return scope;
    }

    public void setScope(String scope) {
        this.scope = scope == null || scope.trim().isEmpty() ? SCOPE_GLOBAL : scope.trim();
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = normalizeModel(model);
    }

    public int getWidth() {
        return width;
    }

    public void setWidth(int width) {
        this.width = width < 0 ? 0 : width;
    }

    public int getHeight() {
        return height;
    }

    public void setHeight(int height) {
        this.height = height < 0 ? 0 : height;
    }

    public String getTaskbar() {
        return taskbar;
    }

    public void setTaskbar(String taskbar) {
        this.taskbar = normalizeTaskbar(taskbar);
    }

    public int getGuiScale() {
        return guiScale;
    }

    public void setGuiScale(int guiScale) {
        this.guiScale = guiScale < 0 ? 0 : Math.min(guiScale, 4);
    }

    public int getMaxFps() {
        return maxFps;
    }

    public void setMaxFps(int maxFps) {
        this.maxFps = maxFps < 0 ? 0 : Math.min(maxFps, 260);
    }

    public String getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(String updatedAt) {
        this.updatedAt = updatedAt == null ? "" : updatedAt;
    }

    /** 不合法的值一律退回真全屏：窗口化只是调试选项，不该是默认结果。 */
    public static String normalizeModel(String raw) {
        String v = raw == null ? "" : raw.trim().toLowerCase();
        return MODEL_WINDOWED.equals(v) ? MODEL_WINDOWED : MODEL_EXCLUSIVE;
    }

    public static String normalizeTaskbar(String raw) {
        String v = raw == null ? "" : raw.trim().toLowerCase();
        if (TASKBAR_AUTO.equals(v)) {
            return TASKBAR_AUTO;
        }
        if (TASKBAR_NEVER.equals(v)) {
            return TASKBAR_NEVER;
        }
        return TASKBAR_ALWAYS;
    }

    /** 复制一份，避免调用方改到缓存里的对象。 */
    public CloudDisplayProfile copy() {
        CloudDisplayProfile p = new CloudDisplayProfile();
        p.id = id;
        p.scope = scope;
        p.model = model;
        p.width = width;
        p.height = height;
        p.taskbar = taskbar;
        p.guiScale = guiScale;
        p.maxFps = maxFps;
        p.updatedAt = updatedAt;
        return p;
    }

    /** 出厂默认：真全屏、跟随分辨率、藏任务栏、GUI 2、120 帧。 */
    public static CloudDisplayProfile defaults() {
        return new CloudDisplayProfile();
    }
}
