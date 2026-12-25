package com.github.cocosoys.mc.webgame.spring.controller;

import com.github.cocosoys.mc.soyshttpovermc.annotations.ApiName;
import com.github.cocosoys.mc.soyshttpovermc.annotations.ApiPermission;
import com.github.cocosoys.mc.soyshttpovermc.annotations.GetMapping;
import com.github.cocosoys.mc.soyshttpovermc.annotations.PostMapping;
import com.github.cocosoys.mc.soyshttpovermc.annotations.RequestBody;
import com.github.cocosoys.mc.soyshttpovermc.annotations.RequestMapping;
import com.github.cocosoys.mc.soyshttpovermc.annotations.RequestParam;
import com.github.cocosoys.mc.soyshttpovermc.util.AjaxResult;
import com.github.cocosoys.mc.webgame.spring.entity.CloudRuntimeProfile;
import com.github.cocosoys.mc.webgame.spring.service.CloudRuntimeService;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ERP 管理面 —— 云游戏运行参数（服务端权威 Java/堆内存/启动参数）与 Java 运行时下发。
 * 路径：/api/plugins/WebGame/erp/cloud-runtime/*。
 */
@RequestMapping("/erp/cloud-runtime")
public class WebGameCloudRuntimeController {

    private final CloudRuntimeService runtimeService;

    public WebGameCloudRuntimeController(CloudRuntimeService runtimeService) {
        this.runtimeService = runtimeService;
    }

    @ApiName("云游戏运行参数列表")
    @ApiPermission("webgame.erp.cloudclients.list")
    @GetMapping("/list")
    public AjaxResult list() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("rows", runtimeService.list());
        data.put("defaults", CloudRuntimeProfile.defaults());
        return AjaxResult.success(data);
    }

    @ApiName("解析云机运行参数")
    @ApiPermission("webgame.erp.cloudclients.list")
    @GetMapping("/resolve")
    public AjaxResult resolve(@RequestParam(name = "clientId", required = false, defaultValue = "") String clientId) {
        return AjaxResult.success(runtimeService.resolveView(clientId));
    }

    @ApiName("保存云机运行参数")
    @ApiPermission("webgame.erp.cloudclients.edit")
    @PostMapping("/save")
    public AjaxResult save(@RequestParam(name = "clientId", required = false, defaultValue = "") String clientId,
                           @RequestParam(name = "restart", required = false, defaultValue = "false") String restart,
                           @RequestBody Map<String, Object> body) {
        String cid = clientId != null && !clientId.trim().isEmpty() ? clientId.trim()
                : (body != null && body.get("clientId") != null ? String.valueOf(body.get("clientId")).trim() : "");
        boolean doRestart = Boolean.parseBoolean(restart)
                || (body != null && toBool(body.get("restart"), false));
        return runtimeService.save(cid, body, doRestart);
    }

    @ApiName("删除云机单独运行参数")
    @ApiPermission("webgame.erp.cloudclients.edit")
    @PostMapping("/reset")
    public AjaxResult reset(@RequestParam(name = "clientId", required = false, defaultValue = "") String clientId,
                            @RequestBody Map<String, Object> body) {
        String cid = clientId != null && !clientId.trim().isEmpty() ? clientId.trim()
                : (body != null && body.get("clientId") != null ? String.valueOf(body.get("clientId")).trim() : "");
        return runtimeService.reset(cid);
    }

    @ApiName("查询云机已安装 Java 运行时")
    @ApiPermission("webgame.erp.cloudclients.list")
    @GetMapping("/java")
    public AjaxResult javaInfo(@RequestParam(name = "clientId", required = true) String clientId) {
        return runtimeService.queryAgentJava(clientId);
    }

    @ApiName("下发安装 Java 运行时到云机")
    @ApiPermission("webgame.erp.cloudclients.edit")
    @PostMapping("/java/deploy")
    public AjaxResult javaDeploy(@RequestBody Map<String, Object> body) {
        String clientId = body == null || body.get("clientId") == null ? "" : String.valueOf(body.get("clientId")).trim();
        String packageId = body == null || body.get("packageId") == null ? "" : String.valueOf(body.get("packageId")).trim();
        boolean force = body != null && toBool(body.get("force"), false);
        if (clientId.isEmpty() || packageId.isEmpty()) {
            return AjaxResult.error("缺少 clientId 或 packageId");
        }
        return runtimeService.deployJava(clientId, packageId, force);
    }

    @ApiName("查询 Java 运行时下发进度")
    @ApiPermission("webgame.erp.cloudclients.list")
    @GetMapping("/java/status")
    public AjaxResult javaStatus(@RequestParam(name = "clientId", required = true) String clientId) {
        return runtimeService.javaRedeployStatus(clientId);
    }

    private static boolean toBool(Object o, boolean fallback) {
        if (o instanceof Boolean) {
            return (Boolean) o;
        }
        if (o != null) {
            String s = String.valueOf(o).trim();
            if ("true".equalsIgnoreCase(s)) {
                return true;
            }
            if ("false".equalsIgnoreCase(s)) {
                return false;
            }
        }
        return fallback;
    }
}
