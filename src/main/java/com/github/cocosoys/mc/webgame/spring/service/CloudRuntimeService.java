package com.github.cocosoys.mc.webgame.spring.service;

import com.github.cocosoys.mc.soyshttpovermc.util.AjaxResult;
import com.github.cocosoys.mc.webgame.spring.entity.CloudRuntimeProfile;

import java.util.List;
import java.util.Map;

/**
 * 云游戏运行参数（Java 主版本、堆内存、JVM/游戏参数、options.txt、生命周期）：
 * 服务端权威配置，下发到云机 agent 后由 agent 强制校验与落盘。
 */
public interface CloudRuntimeService {

    /** 全局行（第一行）+ 各单机覆盖行。 */
    List<CloudRuntimeProfile> list();

    /** 解析某台云机生效的运行参数（单机覆盖行优先，缺省回落全局行）。 */
    CloudRuntimeProfile resolve(String clientId);

    /** ERP 弹窗视图：生效配置 + 全局配置 + 是否覆盖 + 版本推荐值 + 推荐自动进服参数。 */
    Map<String, Object> resolveView(String clientId);

    /** 保存全局（clientId 为空）或单机配置；restart=true 时对运行中的会话立即重配并重启。 */
    AjaxResult save(String clientId, Map<String, Object> body, boolean restart);

    /** 删除单机覆盖行，回落全局默认。 */
    AjaxResult reset(String clientId);

    /**
     * prepare / reconfigure 用的扁平 JSON 片段（不带前导逗号，键名与 agent BuildRuntimePlan 对齐）。
     *
     * @param clientId    云机 id
     * @param mcVersion   客户端/MC 版本（如 1.16.5、1.21.11、26.4；优先用 clientTargetDir）
     * @param gameTarget  自动进服目标 host:port
     */
    String prepareJson(String clientId, String mcVersion, String gameTarget);

    /** 版本推荐 Java 主版本（与 agent RequiredJavaMajor 规则一致）。 */
    int recommendJavaMajor(String mcVersion);

    /** 查询云机 resources/game/minecraft/java 目录下已安装的 JDK 与下发进度。 */
    AjaxResult queryAgentJava(String clientId);

    /**
     * 把 ERP 中 type=java 的运行时制品下发安装到云机 resources/game/minecraft/java/jdk-&lt;major&gt;。
     *
     * @param mode 本地制品下发方式：{@code push}（方案 A，服务端经 8090 推送）或
     *             {@code temp-url}（方案 B，签发临时下载链接由云机拉取）；缺省 push
     */
    AjaxResult deployJava(String clientId, String packageId, boolean force, String mode);

    /** 兼容旧调用：固定使用方案 A（服务端推送）。 */
    default AjaxResult deployJava(String clientId, String packageId, boolean force) {
        return deployJava(clientId, packageId, force, "push");
    }

    /** 云机 agent 主动回报 Java 运行时下发进度（方案 B 拉取 / 安装阶段）。 */
    AjaxResult onRuntimeProgress(String clientId, String cloudKey, Map<String, Object> body);

    /** 查询云机 Java 运行时下发进度。 */
    AjaxResult javaRedeployStatus(String clientId);
}
