package com.github.cocosoys.mc.webgame.spring.controller;

import com.github.cocosoys.mc.soyshttpovermc.annotations.ApiName;
import com.github.cocosoys.mc.soyshttpovermc.annotations.ApiPermission;
import com.github.cocosoys.mc.soyshttpovermc.annotations.GetMapping;
import com.github.cocosoys.mc.soyshttpovermc.annotations.PostMapping;
import com.github.cocosoys.mc.soyshttpovermc.annotations.RequestBody;
import com.github.cocosoys.mc.soyshttpovermc.annotations.RequestMapping;
import com.github.cocosoys.mc.soyshttpovermc.annotations.RequestParam;
import com.github.cocosoys.mc.soyshttpovermc.util.AjaxResult;
import com.github.cocosoys.mc.webgame.WebGame;
import com.github.cocosoys.mc.webgame.spring.service.CloudClientService;
import com.github.cocosoys.mc.webgame.web.cloud.CloudPlayService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * ERP 管理面 —— 云游戏客户端。路径：/api/plugins/WebGame/erp/cloud-clients/*。
 *
 * <p>授权走 Bukkit 权限镜像（{@code webgame.erp.cloudclients.*}，OP 默认放行）。</p>
 */
@RequestMapping("/erp/cloud-clients")
public class WebGameCloudClientController {

    private final WebGame plugin;
    private final CloudClientService cloudClientService;
    private final CloudPlayService playService;

    public WebGameCloudClientController(WebGame plugin, CloudClientService cloudClientService,
                                        CloudPlayService playService) {
        this.plugin = plugin;
        this.cloudClientService = cloudClientService;
        this.playService = playService;
    }

    /** 本地制品下发方式配置：allowSelectMethod=false 时前端固定用方案 A，不弹选择窗。 */
    @ApiName("云游戏制品下发配置")
    @ApiPermission("webgame.erp.cloudclients.list")
    @GetMapping("/deploy-config")
    public AjaxResult deployConfig() {
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("allowSelectMethod",
                plugin != null && plugin.getWebGameConfig() != null
                        && plugin.getWebGameConfig().isCloudDeployAllowSelectMethod());
        data.put("tempUrlTtlSeconds",
                plugin != null && plugin.getWebGameConfig() != null
                        ? plugin.getWebGameConfig().getCloudDeployTempUrlTtlSeconds() : 900);
        return AjaxResult.success("ok", data);
    }

    @ApiName("云游戏客户端列表")
    @ApiPermission("webgame.erp.cloudclients.list")
    @GetMapping("/list")
    public AjaxResult list(@RequestParam(name = "scope", required = false) String scope) {
        return cloudClientService.list(scope);
    }

    @ApiName("云游戏客户端管理范围")
    @ApiPermission("webgame.erp.cloudclients.list")
    @GetMapping("/scopes")
    public AjaxResult scopes() {
        return cloudClientService.scopes();
    }

    @ApiName("修改云游戏客户端管理范围")
    @ApiPermission("webgame.erp.cloudclients.edit")
    @PostMapping("/scope")
    public AjaxResult scope(@RequestParam(name = "id", required = true) String id,
                            @RequestParam(name = "adminScope", required = false, defaultValue = "") String adminScope) {
        return cloudClientService.setAdminScope(id, adminScope);
    }

    @ApiName("启用/关闭云游戏客户端")
    @ApiPermission("webgame.erp.cloudclients.edit")
    @PostMapping("/enabled")
    public AjaxResult enabled(@RequestParam(name = "id", required = true) String id,
                              @RequestParam(name = "enabled", required = true) boolean enabled) {
        return cloudClientService.setEnabled(id, enabled);
    }

    @ApiName("设置默认云游戏客户端")
    @ApiPermission("webgame.erp.cloudclients.edit")
    @PostMapping("/default")
    public AjaxResult setDefault(@RequestParam(name = "id", required = true) String id) {
        return cloudClientService.setDefault(id);
    }

    @ApiName("删除云游戏客户端")
    @ApiPermission("webgame.erp.cloudclients.delete")
    @PostMapping("/delete")
    public AjaxResult delete(@RequestParam(name = "id", required = true) String id) {
        return cloudClientService.delete(id);
    }

    @ApiName("强制结束云机会话")
    @ApiPermission("webgame.erp.cloudclients.force-end")
    @PostMapping("/session/force-end")
    public AjaxResult forceEnd(@RequestParam(name = "id", required = true) String id,
                               @RequestParam(name = "reason", required = false, defaultValue = "") String reason) {
        if (playService == null) {
            return AjaxResult.error("云游戏会话服务未就绪");
        }
        return playService.forceEnd(id, reason);
    }

    @ApiName("重启云机游戏")
    @ApiPermission("webgame.erp.cloudclients.restart")
    @PostMapping("/game/restart")
    public AjaxResult restart(@RequestParam(name = "id", required = true) String id) {
        if (playService == null) {
            return AjaxResult.error("云游戏会话服务未就绪");
        }
        return playService.restartGame(id);
    }

    @ApiName("保存云游戏客户端排序")
    @ApiPermission("webgame.erp.cloudclients.edit")
    @PostMapping("/order")
    public AjaxResult order(@RequestBody Map<String, Object> body) {
        Object ids = body == null ? null : body.get("ids");
        List<String> list = com.github.cocosoys.mc.webgame.cloud.Values.idList(ids);
        if (list == null) {
            return AjaxResult.error("缺少排序列表");
        }
        return cloudClientService.reorder(list);
    }

    @ApiName("允许玩家自选云游戏客户端")
    @ApiPermission("webgame.erp.cloudclients.edit")
    @PostMapping("/allow-player-select")
    public AjaxResult allowPlayerSelect(@RequestParam(name = "allow", required = true) boolean allow) {
        return cloudClientService.setAllowPlayerSelect(allow);
    }

    @ApiName("新增云游戏客户端")
    @ApiPermission("webgame.erp.cloudclients.edit")
    @PostMapping("/create")
    public AjaxResult create(@RequestBody Map<String, Object> body) {
        return cloudClientService.create(body);
    }

    @ApiName("修改云游戏客户端")
    @ApiPermission("webgame.erp.cloudclients.edit")
    @PostMapping("/update")
    public AjaxResult update(@RequestParam(name = "id", required = true) String id,
                             @RequestBody Map<String, Object> body) {
        return cloudClientService.update(id, body);
    }

    @ApiName("刷新云游戏客户端状态")
    @ApiPermission("webgame.erp.cloudclients.refresh")
    @PostMapping("/refresh")
    public AjaxResult refresh(@RequestParam(name = "id", required = true) String id) {
        return cloudClientService.refresh(id);
    }

    @ApiName("刷新全部云游戏客户端状态")
    @ApiPermission("webgame.erp.cloudclients.refresh")
    @PostMapping("/refresh-all")
    public AjaxResult refreshAll(@RequestParam(name = "scope", required = false) String scope) {
        return cloudClientService.refreshAll(scope);
    }

    @ApiName("更新云游戏客户端共享密钥")
    @ApiPermission("webgame.erp.cloudclients.refresh")
    @PostMapping("/key")
    public AjaxResult key(@RequestParam(name = "id", required = true) String id,
                          @RequestParam(name = "key", required = true) String key) {
        return cloudClientService.applyKey(id, key);
    }

    /**
     * 下发客户端包更新：把“云游戏客户端包”里的默认/指定制品推给指定机器
     * （后台下载/解包，立刻返回）。
     * <p>与玩家点击触发的更新是同一条链路，只是发起者从玩家换成了管理员。</p>
     */
    @ApiName("下发云游戏客户端更新")
    @ApiPermission("webgame.erp.cloudclients.edit")
    @PostMapping("/push-update")
    public AjaxResult pushUpdate(@RequestParam(name = "id", required = true) String id,
                                 @RequestParam(name = "packageId", required = false, defaultValue = "") String packageId,
                                 @RequestParam(name = "mode", required = false, defaultValue = "push") String mode) {
        if (playService == null) {
            return AjaxResult.error("云游戏会话服务未就绪");
        }
        return playService.pushUpdate(id, packageId, mode);
    }

    @ApiName("主动刷新云机下载进度")
    @ApiPermission("webgame.erp.cloudclients.edit")
    @PostMapping("/progress-refresh")
    public AjaxResult progressRefresh(@RequestParam(name = "id", required = true) String id) {
        if (playService == null) {
            return AjaxResult.error("云游戏会话服务未就绪");
        }
        return playService.pullProgress(id);
    }

    /**
     * 读某台云机 cloud-stream 的生效配置（{@code stream-config.toml} 的 24 个键）。
     *
     * <p>这一条把"改云机参数要 ssh 上去编辑 toml"这件事从运维流程里摘掉。
     * 正文是云机原样的 JSON（前端直接 parse 画表），所以不再包一层 map。</p>
     */
    @ApiName("读取云机运行参数")
    @ApiPermission("webgame.erp.cloudclients.list")
    @GetMapping("/config")
    public AjaxResult config(@RequestParam(name = "id", required = true) String id) {
        if (playService == null) {
            return AjaxResult.error("云游戏会话服务未就绪");
        }
        return playService.machineConfig(id);
    }

    /** 改某台云机的一个参数；能否改、改完是否要重启，由云机自己判定后回话。 */
    @ApiName("保存云机运行参数")
    @ApiPermission("webgame.erp.cloudclients.edit")
    @PostMapping("/config/set")
    public AjaxResult configSet(@RequestParam(name = "id", required = true) String id,
                                @RequestParam(name = "key", required = true) String key,
                                @RequestParam(name = "value", required = false, defaultValue = "") String value) {
        if (playService == null) {
            return AjaxResult.error("云游戏会话服务未就绪");
        }
        return playService.setMachineConfig(id, key, value);
    }

    // ===== #10 云机维护中心：代理 agent 维护 API / 带令牌跳转 =====

    @ApiName("获取云机维护页地址")
    @ApiPermission("webgame.erp.cloudclients.list")
    @GetMapping("/maintenance/link")
    public AjaxResult maintenanceLink(@RequestParam(name = "id", required = true) String id) {
        if (playService == null) {
            return AjaxResult.error("云游戏会话服务未就绪");
        }
        return playService.maintenanceLink(id);
    }

    @ApiName("云机维护操作（代理 agent）")
    @ApiPermission("webgame.erp.cloudclients.edit")
    @PostMapping("/maintenance/proxy")
    public AjaxResult maintenanceProxy(@RequestParam(name = "id", required = true) String id,
                                       @RequestParam(name = "api", required = true) String api,
                                       @RequestParam(name = "name", required = false, defaultValue = "") String name,
                                       @RequestParam(name = "value", required = false, defaultValue = "") String value,
                                       @RequestParam(name = "lines", required = false, defaultValue = "0") int lines) {
        if (playService == null) {
            return AjaxResult.error("云游戏会话服务未就绪");
        }
        return playService.maintenanceProxy(id, api, name, value, lines);
    }
}
