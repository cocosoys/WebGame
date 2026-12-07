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
}
