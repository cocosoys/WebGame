package com.github.cocosoys.mc.webgame.spring.controller;

import com.github.cocosoys.mc.soyshttpovermc.annotations.ApiName;
import com.github.cocosoys.mc.soyshttpovermc.annotations.ApiPermission;
import com.github.cocosoys.mc.soyshttpovermc.annotations.GetMapping;
import com.github.cocosoys.mc.soyshttpovermc.annotations.PostMapping;
import com.github.cocosoys.mc.soyshttpovermc.annotations.RequestBody;
import com.github.cocosoys.mc.soyshttpovermc.annotations.RequestMapping;
import com.github.cocosoys.mc.soyshttpovermc.annotations.RequestParam;
import com.github.cocosoys.mc.soyshttpovermc.util.AjaxResult;
import com.github.cocosoys.mc.webgame.spring.entity.CloudDisplayProfile;
import com.github.cocosoys.mc.webgame.spring.service.CloudDisplayService;

import java.util.HashMap;
import java.util.Map;

/**
 * ERP 管理面 —— 云游戏显示参数。路径：/api/plugins/WebGame/erp/cloud-display/*。
 *
 * <p>授权沿用云客户端那一档权限（{@code webgame.erp.cloudclients.*}），因为它本来就是
 * 同一批"云机怎么显示"的操作，分成两套权限只会让运维多点一次授权。</p>
 */
@RequestMapping("/erp/cloud-display")
public class WebGameCloudDisplayController {

    private final CloudDisplayService displayService;

    public WebGameCloudDisplayController(CloudDisplayService displayService) {
        this.displayService = displayService;
    }

    /** 全局默认 + 所有单机覆盖一次返回，前端只需一次请求就能画出整页。 */
    @ApiName("云游戏显示参数列表")
    @ApiPermission("webgame.erp.cloudclients.list")
    @GetMapping("/list")
    public AjaxResult list() {
        Map<String, Object> data = new HashMap<>();
        data.put("rows", displayService.list());
        data.put("defaults", CloudDisplayProfile.defaults());
        return AjaxResult.success(data);
    }

    /** 解析某台云机最终生效的值（单机覆盖优先，回落全局），用于编辑框预填。 */
    @ApiName("解析云机显示参数")
    @ApiPermission("webgame.erp.cloudclients.list")
    @GetMapping("/resolve")
    public AjaxResult resolve(@RequestParam(name = "clientId", required = false, defaultValue = "") String clientId) {
        Map<String, Object> data = new HashMap<>();
        data.put("profile", displayService.resolve(clientId));
        return AjaxResult.success(data);
    }

    @ApiName("保存云游戏显示参数")
    @ApiPermission("webgame.erp.cloudclients.edit")
    @PostMapping("/save")
    public AjaxResult save(@RequestParam(name = "clientId", required = false, defaultValue = "") String clientId,
                           @RequestBody Map<String, Object> body) {
        CloudDisplayProfile p = new CloudDisplayProfile();
        if (body != null) {
            Object model = body.get("model");
            if (model != null) {
                p.setModel(String.valueOf(model));
            }
            Object width = body.get("width");
            if (width != null) {
                p.setWidth(toInt(width, 0));
            }
            Object height = body.get("height");
            if (height != null) {
                p.setHeight(toInt(height, 0));
            }
            Object taskbar = body.get("taskbar");
            if (taskbar != null) {
                p.setTaskbar(String.valueOf(taskbar));
            }
            Object guiScale = body.get("guiScale");
            if (guiScale != null) {
                p.setGuiScale(toInt(guiScale, 0));
            }
            Object maxFps = body.get("maxFps");
            if (maxFps != null) {
                p.setMaxFps(toInt(maxFps, 120));
            }
        }
        return displayService.save(clientId, p);
    }

    @ApiName("删除云机单独显示参数")
    @ApiPermission("webgame.erp.cloudclients.edit")
    @PostMapping("/reset")
    public AjaxResult reset(@RequestParam(name = "clientId", required = true) String clientId) {
        return displayService.reset(clientId);
    }

    private static int toInt(Object raw, int fallback) {
        if (raw == null) {
            return fallback;
        }
        if (raw instanceof Number) {
            return ((Number) raw).intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
