package com.github.cocosoys.mc.webgame.spring.service;

import com.github.cocosoys.mc.soyshttpovermc.util.AjaxResult;

import java.util.Map;

/**
 * 云机绑定关系（地址即主键）。
 *
 * <p>与 {@code cloud-stream} 的 {@code binding.rs} 严格对称：三个端点的请求体、
 * 回包形状、冲突语义都在那边写死过，这里只负责"记账 + 鉴权 + 下发"，
 * 不重新解释任何一条规则。</p>
 */
public interface CloudBindingService {

    /**
     * {@code POST /cloud/bind}：云机声称"我绑在你这里"。
     *
     * <p>幂等：同一地址、同一机器再来一次只更新口令与备注，不产生第二条记录；
     * 地址已被另一台机器占据则 409 拒绝（"A 绑着时 B 来绑，直接拒绝"）。</p>
     */
    AjaxResult bind(Map<String, Object> body);

    /** {@code POST /cloud/unbind}：云机解约通知。机器名对不上时拒绝，避免误删别人的记录。 */
    AjaxResult unbind(Map<String, Object> body);

    /** {@code GET /cloud/profile?address=}：下发整份配置。{@code X-Cloud-Key} 必须与该地址记录一致。 */
    AjaxResult profile(String address, String cloudKey);

    // ===== ERP 管理面 =====

    /** 绑定台账（口令掩码）。 */
    AjaxResult list();

    /** 保存某条记录的 {@code config} 白名单；版本号 +1。 */
    AjaxResult saveProfile(Map<String, Object> body);

    /** 管理员强拆（云机不会收到通知，下次心跳/解约时自然失效）。 */
    AjaxResult remove(String id);

    /**
     * ERP 发起绑定：把"我是哪台服务器"推给云机（{@code POST /api/v1/control/binding/request}）。
     *
     * <p>这是"未绑定即可完成绑定"的另一半：ERP 里填的是云机地址，云机据此连回本服
     * 并生成口令。台账**不在这里写** —— 只有云机的回调能写，否则一条从未送达的
     * 请求会留下一条看起来已绑定的记录。</p>
     */
    AjaxResult requestBind(String address);

    /**
     * ERP 解约：先推 {@code binding/unbind} 给云机，成功后才删台账。
     *
     * <p>顺序不能反。先删台账再推，一旦推送失败，云机还认为"我归属于某服"，
     * 而服务端已经不认识它 —— 下次它来 bind 就会被当成一台陌生机器。
     * 推失败时台账留着，运维可以重试。</p>
     */
    AjaxResult release(String id);
}
