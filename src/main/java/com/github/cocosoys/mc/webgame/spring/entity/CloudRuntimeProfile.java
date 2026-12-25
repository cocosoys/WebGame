package com.github.cocosoys.mc.webgame.spring.entity;

import com.dlz.db.annotation.IdType;
import com.dlz.db.annotation.TableField;
import com.dlz.db.annotation.TableId;
import com.dlz.db.annotation.TableName;

/**
 * 云游戏「运行参数」配置（服务端权威）：全局默认一份（scope="*"），每台云机可选一份覆盖。
 *
 * <p>与显示参数分离存储：显示参数管窗口形态/任务栏/GUI 缩放，运行参数管
 * Java 主版本、堆内存、JVM 参数、游戏参数、其余 options.txt 项与生命周期参数。
 * 下发给云机 agent 时两组扁平 JSON 片段拼在一起，agent 统一写入实例 JSON 与 options.txt。</p>
 */
@TableName("cloud-runtime")
public class CloudRuntimeProfile {

    public static final String SCOPE_GLOBAL = "*";

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** "*"=全局默认，其余是云机 id。 */
    private String scope = SCOPE_GLOBAL;

    /** Java 主版本（如 8/17/21/25）；0 = 按客户端版本自动推荐。 */
    @TableField("java_major")
    private int javaMajor;

    /** 堆内存上限 MB。 */
    @TableField("heap_mb")
    private int heapMb = 2048;

    /** 额外 JVM 参数，每行一条（如 -Xmx/-XX:...）。 */
    @TableField("jvm_args")
    private String jvmArgs = "";

    /** 游戏启动参数，每行一条；支持 {target}/{host}/{port} 占位符。留空 = 按版本自动预填自动进服参数。 */
    @TableField("game_args")
    private String gameArgs = "";

    @TableField("opt_render_distance")
    private int optRenderDistance = 8;

    @TableField("opt_fancy_graphics")
    private boolean optFancyGraphics = true;

    @TableField("opt_enable_vsync")
    private boolean optEnableVsync;

    @TableField("opt_pause_on_lost_focus")
    private boolean optPauseOnLostFocus;

    @TableField("opt_onboard_accessibility")
    private boolean optOnboardAccessibility;

    /** options.txt 附加键值，每行 "key:value"（或 "key=value"）；version/fullscreen 除外。 */
    @TableField("options_extra")
    private String optionsExtra = "";

    @TableField("stop_timeout_sec")
    private int stopTimeoutSec = 15;

    @TableField("restart_max")
    private int restartMax;

    @TableField("restart_backoff_sec")
    private int restartBackoffSec = 5;

    @TableField("verify_classes")
    private boolean verifyClasses = true;

    @TableField("extract_natives")
    private boolean extractNatives = true;

    /** 可选覆盖实例 main_class（空 = 不改 stream-server 默认/实例配置）。 */
    @TableField("main_class")
    private String mainClass = "";

    /** 可选覆盖实例 tweak_class（Forge 等加载器用；空 = 不下发）。 */
    @TableField("tweak_class")
    private String tweakClass = "";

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

    public int getJavaMajor() {
        return javaMajor;
    }

    public void setJavaMajor(int javaMajor) {
        this.javaMajor = javaMajor < 0 ? 0 : javaMajor;
    }

    public int getHeapMb() {
        return heapMb;
    }

    public void setHeapMb(int heapMb) {
        this.heapMb = heapMb < 256 ? 256 : Math.min(heapMb, 131072);
    }

    public String getJvmArgs() {
        return jvmArgs == null ? "" : jvmArgs;
    }

    public void setJvmArgs(String jvmArgs) {
        this.jvmArgs = jvmArgs == null ? "" : jvmArgs.replace("\r\n", "\n").replace('\r', '\n');
    }

    public String getGameArgs() {
        return gameArgs == null ? "" : gameArgs;
    }

    public void setGameArgs(String gameArgs) {
        this.gameArgs = gameArgs == null ? "" : gameArgs.replace("\r\n", "\n").replace('\r', '\n');
    }

    public int getOptRenderDistance() {
        return optRenderDistance;
    }

    public void setOptRenderDistance(int optRenderDistance) {
        this.optRenderDistance = optRenderDistance < 2 ? 2 : Math.min(optRenderDistance, 64);
    }

    public boolean isOptFancyGraphics() {
        return optFancyGraphics;
    }

    public void setOptFancyGraphics(boolean optFancyGraphics) {
        this.optFancyGraphics = optFancyGraphics;
    }

    public boolean isOptEnableVsync() {
        return optEnableVsync;
    }

    public void setOptEnableVsync(boolean optEnableVsync) {
        this.optEnableVsync = optEnableVsync;
    }

    public boolean isOptPauseOnLostFocus() {
        return optPauseOnLostFocus;
    }

    public void setOptPauseOnLostFocus(boolean optPauseOnLostFocus) {
        this.optPauseOnLostFocus = optPauseOnLostFocus;
    }

    public boolean isOptOnboardAccessibility() {
        return optOnboardAccessibility;
    }

    public void setOptOnboardAccessibility(boolean optOnboardAccessibility) {
        this.optOnboardAccessibility = optOnboardAccessibility;
    }

    public String getOptionsExtra() {
        return optionsExtra == null ? "" : optionsExtra;
    }

    public void setOptionsExtra(String optionsExtra) {
        this.optionsExtra = optionsExtra == null ? "" : optionsExtra.replace("\r\n", "\n").replace('\r', '\n');
    }

    public int getStopTimeoutSec() {
        return stopTimeoutSec;
    }

    public void setStopTimeoutSec(int stopTimeoutSec) {
        this.stopTimeoutSec = stopTimeoutSec < 1 ? 1 : Math.min(stopTimeoutSec, 120);
    }

    public int getRestartMax() {
        return restartMax;
    }

    public void setRestartMax(int restartMax) {
        this.restartMax = restartMax < 0 ? 0 : Math.min(restartMax, 10);
    }

    public int getRestartBackoffSec() {
        return restartBackoffSec;
    }

    public void setRestartBackoffSec(int restartBackoffSec) {
        this.restartBackoffSec = restartBackoffSec < 1 ? 1 : Math.min(restartBackoffSec, 120);
    }

    public boolean isVerifyClasses() {
        return verifyClasses;
    }

    public void setVerifyClasses(boolean verifyClasses) {
        this.verifyClasses = verifyClasses;
    }

    public boolean isExtractNatives() {
        return extractNatives;
    }

    public void setExtractNatives(boolean extractNatives) {
        this.extractNatives = extractNatives;
    }

    public String getMainClass() {
        return mainClass == null ? "" : mainClass.trim();
    }

    public void setMainClass(String mainClass) {
        this.mainClass = mainClass == null ? "" : mainClass.trim();
    }

    public String getTweakClass() {
        return tweakClass == null ? "" : tweakClass.trim();
    }

    public void setTweakClass(String tweakClass) {
        this.tweakClass = tweakClass == null ? "" : tweakClass.trim();
    }

    public String getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(String updatedAt) {
        this.updatedAt = updatedAt == null ? "" : updatedAt;
    }

    public CloudRuntimeProfile copy() {
        CloudRuntimeProfile p = new CloudRuntimeProfile();
        p.id = id;
        p.scope = scope;
        p.javaMajor = javaMajor;
        p.heapMb = heapMb;
        p.jvmArgs = jvmArgs;
        p.gameArgs = gameArgs;
        p.optRenderDistance = optRenderDistance;
        p.optFancyGraphics = optFancyGraphics;
        p.optEnableVsync = optEnableVsync;
        p.optPauseOnLostFocus = optPauseOnLostFocus;
        p.optOnboardAccessibility = optOnboardAccessibility;
        p.optionsExtra = optionsExtra;
        p.stopTimeoutSec = stopTimeoutSec;
        p.restartMax = restartMax;
        p.restartBackoffSec = restartBackoffSec;
        p.verifyClasses = verifyClasses;
        p.extractNatives = extractNatives;
        p.mainClass = mainClass;
        p.tweakClass = tweakClass;
        p.updatedAt = updatedAt;
        return p;
    }

    public static CloudRuntimeProfile defaults() {
        return new CloudRuntimeProfile();
    }
}
