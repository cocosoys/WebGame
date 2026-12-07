package com.github.cocosoys.mc.webgame.spring.controller;

import com.github.cocosoys.mc.soyshttpovermc.annotations.ApiName;
import com.github.cocosoys.mc.soyshttpovermc.annotations.ApiPermission;
import com.github.cocosoys.mc.soyshttpovermc.annotations.GetMapping;
import com.github.cocosoys.mc.soyshttpovermc.annotations.PostMapping;
import com.github.cocosoys.mc.soyshttpovermc.annotations.RequestBody;
import com.github.cocosoys.mc.soyshttpovermc.annotations.RequestMapping;
import com.github.cocosoys.mc.soyshttpovermc.annotations.RequestParam;
import com.github.cocosoys.mc.soyshttpovermc.util.AjaxResult;
import com.github.cocosoys.mc.webgame.spring.service.CloudBindingService;

import java.util.Map;

/**
 * ERP 管理面 —— 云机绑定台账。路径：{@code /api/plugins/WebGame/erp/cloud-bindings/*}。
 *
 * <p>云机侧的 {@code /cloud/bind|unbind|profile} 只能让绑定"存在"，看不到"谁绑了谁"，
 * 也没法改下发内容。这一组端点是台账与配置的落点：列表（口令掩码）、保存白名单配置、
 * 强拆。权限沿用云游戏客户端那一组，不新开权限节点 —— 能改设备的人才能改绑定。</p>
 */
@RequestMapping("/erp/cloud-bindings")
public class WebGameCloudBindingAdminController {

    private final CloudBindingService bindingService;

    public WebGameCloudBindingAdminController(CloudBindingService bindingService) {
        this.bindingService = bindingService;
    }

    @ApiName("云机绑定台账")
    @ApiPermission("webgame.erp.cloudclients.list")
    @GetMapping("/list")
    public AjaxResult list() {
        return bindingService.list();
    }

    @ApiName("保存云机下发配置")
    @ApiPermission("webgame.erp.cloudclients.edit")
    @PostMapping("/save")
    public AjaxResult save(@RequestBody Map<String, Object> body) {
        return bindingService.saveProfile(body);
    }

    @ApiName("强拆云机绑定")
    @ApiPermission("webgame.erp.cloudclients.delete")
    @PostMapping("/remove")
    public AjaxResult remove(@RequestParam(name = "id", required = true) String id) {
        return bindingService.remove(id);
    }
}
