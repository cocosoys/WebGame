package com.github.cocosoys.mc.webgame.spring.impl;

import com.github.cocosoys.mc.soyshttpovermc.util.AjaxResult;
import com.github.cocosoys.mc.webgame.WebGame;
import com.github.cocosoys.mc.webgame.data.WebGameDataStore;
import com.github.cocosoys.mc.webgame.spring.entity.CloudDisplayProfile;
import com.github.cocosoys.mc.webgame.spring.service.CloudDisplayService;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 显示参数实现：一张表存全局与单机覆盖，读侧全量缓存、写侧立刻刷。
 *
 * <p>为什么缓存整张表而不是按 id 逐条查：这张表最多"1 行全局 + 云机数"，而它在
 * 每次会话启动前都要读一次，也每次 ERP 列表都要读一次。整表缓存让两者都变成内存
 * 查表，代价是写入后必须显式刷新（{@link #reload()} 在所有写路径末尾调用）。</p>
 */
public class CloudDisplayServiceImpl implements CloudDisplayService {

    private static final Logger LOG = Logger.getLogger(CloudDisplayServiceImpl.class.getName());
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final WebGame plugin;
    private final Map<String, CloudDisplayProfile> byScope = new ConcurrentHashMap<>();

    public CloudDisplayServiceImpl(WebGame plugin) {
        this.plugin = plugin;
        reload();
    }

    private WebGameDataStore store() {
        return plugin.getDataStore();
    }

    /** 从库里整表刷一遍。任何异常都降级成"只剩出厂默认"，不让 ERP 列表报 500。 */
    public void reload() {
        byScope.clear();
        try {
            List<CloudDisplayProfile> rows = store().select(CloudDisplayProfile.class);
            if (rows == null) {
                return;
            }
            for (CloudDisplayProfile row : rows) {
                if (row == null) {
                    continue;
                }
                byScope.put(row.getScope(), row);
            }
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "读取云游戏显示参数失败（按出厂默认处理）", t);
        }
    }

    @Override
    public CloudDisplayProfile resolve(String clientId) {
        String scope = clientId == null ? "" : clientId.trim();
        if (!scope.isEmpty()) {
            CloudDisplayProfile own = byScope.get(scope);
            if (own != null) {
                return own.copy();
            }
        }
        CloudDisplayProfile global = byScope.get(CloudDisplayProfile.SCOPE_GLOBAL);
        return global == null ? CloudDisplayProfile.defaults() : global.copy();
    }

    @Override
    public List<CloudDisplayProfile> list() {
        List<CloudDisplayProfile> out = new ArrayList<>();
        CloudDisplayProfile global = byScope.get(CloudDisplayProfile.SCOPE_GLOBAL);
        out.add(global == null ? CloudDisplayProfile.defaults() : global.copy());
        for (Map.Entry<String, CloudDisplayProfile> e : byScope.entrySet()) {
            if (!CloudDisplayProfile.SCOPE_GLOBAL.equals(e.getKey())) {
                out.add(e.getValue().copy());
            }
        }
        return out;
    }

    @Override
    public AjaxResult save(String scope, CloudDisplayProfile body) {
        if (body == null) {
            return AjaxResult.error("缺少显示参数");
        }
        String key = scope == null || scope.trim().isEmpty()
                ? CloudDisplayProfile.SCOPE_GLOBAL : scope.trim();
        try {
            CloudDisplayProfile row = byScope.get(key);
            if (row == null) {
                row = CloudDisplayProfile.defaults();
                row.setScope(key);
            }
            row.setModel(body.getModel());
            row.setWidth(body.getWidth());
            row.setHeight(body.getHeight());
            row.setTaskbar(body.getTaskbar());
            row.setGuiScale(body.getGuiScale());
            row.setMaxFps(body.getMaxFps());
            row.setUpdatedAt(LocalDateTime.now().format(TIME_FMT));
            store().save(row);
            reload();
            // success(String,Object) 才是"带 msg"的那一版；success(Object) 会把这句话当成 data
            return AjaxResult.success(key.equals(CloudDisplayProfile.SCOPE_GLOBAL)
                    ? "已保存全局显示参数（下次会话生效）"
                    : "已保存云机 " + key + " 的显示参数（下次会话生效）", null);
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "保存云游戏显示参数失败", t);
            return AjaxResult.error("保存失败：" + t.getMessage());
        }
    }

    @Override
    public AjaxResult reset(String clientId) {
        String key = clientId == null ? "" : clientId.trim();
        if (key.isEmpty() || CloudDisplayProfile.SCOPE_GLOBAL.equals(key)) {
            return AjaxResult.error("全局默认不能删除，只能修改");
        }
        try {
            CloudDisplayProfile row = byScope.get(key);
            if (row == null) {
                return AjaxResult.success("这台云机本来就没有单独配置", null);
            }
            if (row.getId() != null) {
                store().delete(CloudDisplayProfile.class, row.getId());
            }
            reload();
            return AjaxResult.success("已删除云机 " + key + " 的单独配置，回落到全局默认", null);
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "删除云游戏显示参数失败", t);
            return AjaxResult.error("删除失败：" + t.getMessage());
        }
    }

    @Override
    public String prepareJson(String clientId) {
        CloudDisplayProfile p = resolve(clientId);
        return "\"displayModel\":\"" + p.getModel() + "\""
                + ",\"displayWidth\":" + p.getWidth()
                + ",\"displayHeight\":" + p.getHeight()
                + ",\"displayTaskbar\":\"" + p.getTaskbar() + "\""
                + ",\"displayGuiScale\":" + p.getGuiScale()
                + ",\"displayMaxFps\":" + p.getMaxFps();
    }
}

